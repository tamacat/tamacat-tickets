/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.admin.UserAdmin;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.mail.MailMessage;
import org.tamacat.tickets.mail.MailQueue;
import org.tamacat.tickets.mail.Notifier;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.PasswordRecoveryService;
import org.tamacat.tickets.user.PasswordService;
import org.tamacat.tickets.user.RegistrationService;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-304 against Redmine 7.0.3: password recovery ({@code AccountController#lost_password}),
 * self-registration in its three modes ({@code #register}), activation by the mailed link
 * ({@code #activate}), a new activation mail ({@code #activation_email}) and the activation of
 * a registered user by an administrator. Each step compares the result, the database changes
 * (token values and password hashes are random) and the mails: recipients, From, the header
 * fields and the link (the token masked). The wording of the mails is our own.
 */
class AccountRecoveryCompatTest {

	static final String SETUP = """
			# the security notifications (new addresses) run inline and are not delivered
			ActionMailer::MailDeliveryJob.queue_adapter = ActiveJob::QueueAdapters::InlineAdapter.new
			ActionMailer::Base.perform_deliveries = false
			User.current = User.find(1)
			Setting.host_name = "tickets.example.com"
			Setting.protocol = "https"
			Setting.app_title = "Tickets"
			carol = User.find_by_login("carol")
			EmailAddress.create!(user: carol, address: "carol2@example.com", notify: false)
			EmailAddress.create!(user: carol, address: "carol3@example.com", notify: true)
			mk = lambda do |l, st|
			  u = User.new(firstname: l, lastname: "Acc", mail: "#{l}@example.com"); u.login = l; u.password = "Password123!"; u.status = st; u.save!
			end
			mk.call("eve", User::STATUS_REGISTERED); mk.call("frank", User::STATUS_LOCKED)
			User.find_by_login("dave").update_column(:admin, true)
			puts "OUT:ok"
			""";

	static final String HELPERS = """
			def tt_amail(m)
			  hs = %w[X-Redmine-Sender X-Redmine-Url X-Redmine-Host X-Redmine-Site List-Id Auto-Submitted X-Auto-Response-Suppress]
			    .map { |h| m[h] ? "#{h}=#{m[h].value}" : nil }.compact
			  text = (m.text_part || m).body.decoded
			  url = text[%r{https?://[^\\s<>"]+}].to_s.gsub(/token=[0-9a-f]{40}/, "token=T")
			  "to=#{m.to.sort.join(',')} from=#{m[:from].display_names.first}|#{m.from.first} url=#{url} #{hs.join(' ')}"
			end
			def tt_amails
			  ActionMailer::Base.delivery_method = :test
			  ActionMailer::Base.perform_deliveries = true
			  ActionMailer::Base.deliveries.clear
			  r = Mailer.with_synched_deliveries { yield }
			  puts "OUT:RESULT " + r.to_s
			  ActionMailer::Base.deliveries.map { |m| tt_amail(m) }.sort.each { |l| puts "OUT:MAIL " + l }
			end
			def tt_errors(u) = "errors " + u.errors.attribute_names.map(&:to_s).sort.join(",")
			def tt_token(login, action) = Token.where(user_id: User.find_by_login(login).id, action: action).order(:id).last&.value.to_s
			def tt_lost(mail)
			  return "forbidden" unless Setting.lost_password?
			  email = mail.to_s.strip
			  user = User.find_by_mail(email)
			  return "sent" unless user
			  return(user.registered? ? "pending #{user.login}" : "locked") unless user.active?
			  return "errors mail" unless user.change_password_allowed?
			  token = Token.new(user: user, action: "recovery")
			  token.save!
			  recipient = user.mails.detect {|e| email.casecmp(e) == 0} || user.mail
			  Mailer.deliver_lost_password(user, token, recipient)
			  "sent"
			end
			def tt_check(login)
			  return "forbidden" unless Setting.lost_password?
			  t = Token.find_token("recovery", tt_token(login, "recovery"))
			  return "invalid" unless t
			  return "expired" if t.expired?
			  t.user&.active? ? "valid #{t.user.login}" : "invalid"
			end
			def tt_reset(login, pw, conf)
			  t = Token.find_token("recovery", tt_token(login, "recovery"))
			  return "invalid" unless t && !t.expired? && t.user&.active?
			  u = t.user
			  return "different" if u.must_change_password? && u.check_password?(pw)
			  u.password, u.password_confirmation = pw, conf
			  u.must_change_passwd = false
			  return tt_errors(u) unless u.save
			  t.destroy
			  u.remote_ip = "10.0.0.1"
			  Mailer.deliver_password_updated(u, u)
			  "ok"
			end
			def tt_register(params, pref)
			  return "forbidden" unless Setting.self_registration?
			  u = User.new
			  u.safe_attributes = params
			  u.pref.safe_attributes = pref
			  u.admin = false
			  u.register
			  unless params["password"].blank? && params["password_confirmation"].blank?
			    u.password, u.password_confirmation = params["password"], params["password_confirmation"]
			  end
			  case Setting.self_registration
			  when "1"
			    token = Token.new(user: u, action: "register")
			    (u.save and token.save) ? (Mailer.deliver_register(u, token); "registered EMAIL") : tt_errors(u)
			  when "3"
			    u.activate
			    u.last_login_on = Time.now
			    u.save ? "registered AUTOMATIC" : tt_errors(u)
			  else
			    u.save ? (Mailer.deliver_account_activation_request(u); "registered MANUAL") : tt_errors(u)
			  end
			end
			def tt_activate(login)
			  return "home" unless Setting.self_registration?
			  t = Token.find_token("register", tt_token(login, "register"))
			  return "home" unless t and !t.expired?
			  u = t.user
			  return "home" unless u.registered?
			  u.activate
			  u.save ? (t.destroy; "activated") : "failed"
			end
			def tt_resend(login)
			  u = User.find_by_login(login)
			  return "home" unless Setting.self_registration == "1" && u&.registered?
			  token = Token.new(user: u, action: "register")
			  (u.save and token.save) ? (Mailer.deliver_register(u, token); "sent") : "failed"
			end
			def tt_admin_activate(login)
			  User.current = User.find(1)
			  u = User.find_by_login(login)
			  u.safe_attributes = {"status" => "1"}
			  was = (u.status_change == [User::STATUS_REGISTERED, User::STATUS_ACTIVE])
			  u.save!
			  Mailer.deliver_account_activated(u) if was
			  "ok"
			end
			""";

	private static final Pattern URL = Pattern.compile("https?://[^\\s<>\"]+");

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private record Ours(RedmineDatabase db, PasswordRecoveryService recovery, RegistrationService registration, UserRepository users) {
	}

	private interface Op {
		String run(Ours o);
	}

	private void step(String name, String ruby, Op ours) {
		Compat.Run r = compat.redmineWithOutput(pair, HELPERS + "tt_amails { " + ruby + " }\n");
		List<String> redmineMails = r.out().stream().filter(l -> l.startsWith("MAIL ")).map(l -> l.substring(5)).toList();
		String redmineResult = r.out().stream().filter(l -> l.startsWith("RESULT ")).map(l -> l.substring(7)).findFirst().orElse("(nothing)");
		List<String> mails = new ArrayList<>();
		String[] result = new String[1];
		List<String> diff = compat.tickets(pair, db -> {
			SettingsRepository settings = new SettingsRepository(db.database());
			UserRepository users = new UserRepository(db.database());
			Ours o = new Ours(db, new PasswordRecoveryService(db.database(), users, new PasswordService(db, users, settings, Clock.systemUTC()),
					settings, Clock.systemUTC()), new RegistrationService(db.database(), settings, Clock.systemUTC()), users);
			Notifier n = new Notifier(db.database(), settings, (lang, key) -> key, new MailQueue.Memory(), Clock.systemUTC());
			MailEvents.begin();
			try {
				result[0] = ours.run(o);
			} catch (ValidationException e) {
				TreeSet<String> names = new TreeSet<>();
				for (String k : e.fieldErrors().keySet()) {
					if (k.startsWith("custom_field_values.")) {
						names.add(db.database().queryOne(PreparedSql.of("select name from custom_fields where id = ?", Long.parseLong(k.substring(20))),
								x -> x.getString(1)).orElse(k));
					} else if (e.fieldErrors().get(k).equals("error.password.mustBeDifferent")) {
						names.add("(different)");
					} else {
						names.add(k.equals("newPassword") || k.equals("newPasswordConfirmation") ? "password" : k); // Redmine: both on password
					}
				}
				result[0] = names.equals(new TreeSet<>(List.of("(different)"))) ? "different" : "errors " + String.join(",", names);
			} catch (ForbiddenException e) {
				result[0] = "forbidden";
			} finally {
				for (MailEvents.Event e : MailEvents.end()) {
					n.build(e).forEach(m -> mails.add(line(m)));
				}
			}
		});
		List<String> sorted = mails.stream().sorted().toList();
		if (!redmineResult.equals(result[0])) {
			differences.add(name + " result\n    redmine: " + redmineResult + "\n    tickets: " + result[0]);
		}
		if (!r.diff().equals(diff)) {
			differences.add(name + " changes\n    redmine: " + String.join("\n             ", r.diff()) + "\n    tickets: "
					+ String.join("\n             ", diff));
		}
		if (!redmineMails.equals(sorted)) {
			differences.add(name + " mails\n    redmine: " + String.join("\n             ", redmineMails) + "\n    tickets: "
					+ String.join("\n             ", sorted));
		}
	}

	private static final List<String> HEADERS = List.of("X-Redmine-Sender", "X-Redmine-Url", "X-Redmine-Host", "X-Redmine-Site", "List-Id",
			"Auto-Submitted", "X-Auto-Response-Suppress");
	private static final Pattern FROM = Pattern.compile("\\A\\s*(.*?)\\s*<([^<>]+)>\\s*\\z", Pattern.DOTALL);

	/** The same line as {@code tt_amail}. */
	private static String line(MailMessage m) {
		List<String> hs = new ArrayList<>();
		for (String h : HEADERS) {
			if (m.header(h) != null) {
				hs.add(h + "=" + m.header(h));
			}
		}
		Matcher f = FROM.matcher(m.from());
		String name = "";
		String addr = m.from();
		if (f.matches()) {
			name = f.group(1).replaceAll("\\A\"(.*)\"\\z", "$1");
			addr = f.group(2);
		}
		Matcher u = URL.matcher(m.text());
		String url = u.find() ? u.group().replaceAll("token=[0-9a-f]{40}", "token=T") : "";
		return "to=" + String.join(",", m.to().stream().sorted().toList()) + " from=" + name + "|" + addr + " url=" + url + " "
				+ String.join(" ", hs);
	}

	private static String rb(Object v) {
		return v == null ? "nil" : IssueEditCompatTest.ruby(v);
	}

	private static Map<String, Object> m(Object... kv) {
		Map<String, Object> x = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			x.put((String) kv[i], kv[i + 1]);
		}
		return x;
	}

	private static String token(Ours o, String login, String action) {
		return o.db().database().queryOne(PreparedSql.of("select t.`value` from tokens t join users u on u.id = t.user_id where u.login = ?"
				+ " and t.action = ? order by t.id desc", login, action), r -> r.getString(1)).orElse("");
	}

	private static long userId(Ours o, String login) {
		return o.users().findByLogin(login).orElseThrow().id();
	}

	private void lost(String name, String mail) {
		step(name, "tt_lost(" + rb(mail) + ")", o -> switch (o.recovery().request(mail)) {
			case PasswordRecoveryService.Request.Sent s -> "sent";
			case PasswordRecoveryService.Request.Pending p -> "pending " + o.users().findById(p.userId()).orElseThrow().login();
			case PasswordRecoveryService.Request.Locked l -> "locked";
		});
	}

	private void check(String name, String login) {
		step(name, "tt_check(" + rb(login) + ")", o -> switch (o.recovery().check(token(o, login, "recovery"))) {
			case PasswordRecoveryService.Recovery.Valid v -> "valid " + v.user().login();
			case PasswordRecoveryService.Recovery.Expired e -> "expired";
			case PasswordRecoveryService.Recovery.Invalid i -> "invalid";
		});
	}

	private void reset(String name, String login, String pw, String confirmation) {
		step(name, "tt_reset(" + rb(login) + ", " + rb(pw) + ", " + rb(confirmation) + ")",
				o -> o.recovery().reset(token(o, login, "recovery"), pw, confirmation, "10.0.0.1").map(u -> "ok").orElse("invalid"));
	}

	private void register(String name, Map<String, Object> user, Map<String, Object> pref) {
		step(name, "tt_register(" + rb(user) + ", " + rb(pref) + ")", o -> "registered " + o.registration().register(user, pref).mode());
	}

	private void activate(String name, String login) {
		step(name, "tt_activate(" + rb(login) + ")", o -> o.registration().activate(token(o, login, "register")) ? "activated" : "home");
	}

	private void resend(String name, String login) {
		step(name, "tt_resend(" + rb(login) + ")", o -> o.registration().resendActivation(userId(o, login)).map(x -> "sent").orElse("home"));
	}

	private void adminActivate(String name, String login) {
		step(name, "tt_admin_activate(" + rb(login) + ")", o -> {
			new UserAdmin(o.db().database(), new SettingsRepository(o.db().database()), Clock.systemUTC()).update(userId(o, login), m("status", "1"),
					null);
			return "ok";
		});
	}

	private void onBoth(String ruby) {
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			compat.runner.run(db, ruby + "\nputs 'OUT:ok'");
		}
	}

	@Test
	void sameRecoveryAndRegistrationAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("recovery");
		String out = null;
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			out = compat.runner.run(db, SETUP).get(0);
		}
		assertEquals("ok", out);

		// password recovery
		lost("an unknown address", "nobody@example.com");
		lost("another address of the user, in capitals", "CAROL2@example.com");
		lost("a registered user", "eve@example.com");
		lost("a locked user", "frank@example.com");
		check("the token", "carol");
		compat.sqlOnBoth(pair, "update tokens set created_on = date_sub(created_on, interval 2 day) where action = 'recovery'");
		check("an expired token", "carol");
		reset("with an expired token", "carol", "Newpassword123", "Newpassword123");
		lost("again", " carol@example.com ");
		reset("too short", "carol", "short", "short");
		reset("not confirmed", "carol", "Newpassword123", "Other123456");
		reset("the login as password", "carol", "carol", "carol");
		reset("a new password", "carol", "Newpassword123", "Newpassword123");
		reset("the token again", "carol", "Another123456", "Another123456");
		check("a used token", "carol");
		compat.sqlOnBoth(pair, "update users set must_change_passwd = 1 where login = 'bob'");
		lost("a user who must change the password", "bob@example.com");
		reset("the same password", "bob", "Password123!", "Password123!");
		reset("another one", "bob", "Changed123456", "Changed123456");
		onBoth("Setting.lost_password = '0'");
		lost("recovery off", "carol@example.com");

		// registration
		onBoth("""
				UserCustomField.create!(name: "Team", field_format: "list", possible_values: ["red", "blue"], is_required: true, editable: true, visible: true)
				UserCustomField.create!(name: "Note", field_format: "string", default_value: "n/a", editable: false, visible: true)
				Setting.self_registration = '0'""");
		String team = query("select id from custom_fields where name = 'Team'");
		String note = query("select id from custom_fields where name = 'Note'");
		Map<String, Object> gina = m("login", "gina", "firstname", "Gina", "lastname", "Reg", "mail", "gina@example.com", "language", "ja",
				"password", "Password123!", "password_confirmation", "Password123!", "custom_field_values", m(team, "red", note, "mine"),
				"admin", "1", "status", "1");
		register("registration off", gina, m());
		onBoth("Setting.self_registration = '1'");
		register("invalid", m("login", "carol", "firstname", "", "lastname", "x", "mail", "bad", "password", "x", "password_confirmation", "y",
				"custom_field_values", m(team, "green")), m());
		register("by mail", gina, m("hide_mail", "0", "time_zone", "Tokyo"));
		resend("a new activation mail", "gina");
		resend("not registered", "carol");
		activate("the link", "gina");
		activate("the link again", "gina");
		onBoth("Setting.self_registration = '2'");
		register("by an administrator, no password", m("login", "hank", "firstname", "Hank", "lastname", "Reg", "mail", "hank@example.com",
				"mail_notification", "all", "custom_field_values", m(team, "blue")), m());
		resend("not by mail", "hank");
		adminActivate("activated by an administrator", "hank");
		onBoth("Setting.self_registration = '3'");
		register("automatic", m("login", "ivan", "firstname", "Ivan", "lastname", "Reg", "mail", "ivan@example.com", "password", "Password123!",
				"password_confirmation", "Password123!", "custom_field_values", m(team, "red")), m());

		assertEquals(List.of(), differences, differences.size() + " differences");
	}

	private String query(String sql) {
		String[] out = new String[1];
		compat.tickets(pair, db -> out[0] = db.database().queryList(PreparedSql.of(sql), r -> r.getString(1)).stream().findFirst().orElse("0"));
		return out[0];
	}
}
