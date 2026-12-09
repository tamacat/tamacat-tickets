/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.admin.SettingAdmin;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.mail.MailQueue;
import org.tamacat.tickets.mail.Notifier;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.TwofaService;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-305 against Redmine 7.0.3: setting up two-factor authentication ({@code TwofaController}
 * {@code activate_init} / {@code activate}), the backup codes ({@code TwofaBackupCodesController}),
 * turning it off by the user ({@code deactivate}) and by an administrator
 * ({@code admin_deactivate}), turning the setting off ({@code Redmine::Twofa.unpair_all!}) and a
 * backup code used to sign in. Each step compares the result, the database changes (keys and
 * codes are random) and the security notifications (recipients, sender, link).
 */
class TwofaSetupCompatTest {

	static final String HELPERS = AccountRecoveryCompatTest.HELPERS + """
			def tt_as(login, ip)
			  u = User.find_by_login(login); u.remote_ip = ip; User.current = u; u
			end
			def tt_code(login) = ROTP::TOTP.new(User.find_by_login(login).twofa_totp_key).now
			def tt_first_backup_code(login) = Token.where(user_id: User.find_by_login(login).id, action: "twofa_backup_code").order(:id).first&.value.to_s
			def tt_init(login)
			  u = tt_as(login, "10.0.0.1")
			  return "already" if u.twofa_scheme.present?
			  Redmine::Twofa::Totp.new(u).init_pairing!
			  "ok"
			end
			def tt_activate(login, code)
			  u = tt_as(login, "10.0.0.1")
			  return "already" if u.twofa_scheme.present?
			  Redmine::Twofa::Totp.new(u).confirm_pairing!(code.to_s) ? "activated" : "invalid"
			end
			def tt_deactivate(login, code)
			  u = tt_as(login, "10.0.0.1")
			  t = Redmine::Twofa.for_user(u)
			  return "none" unless t
			  t.destroy_pairing!(code.to_s) ? "deactivated" : "invalid"
			end
			def tt_backup(login, code)
			  u = tt_as(login, "10.0.0.1")
			  t = Redmine::Twofa.for_user(u)
			  return "none" unless t
			  return "invalid" unless t.verify!(code.to_s)
			  time = t.backup_codes.map(&:created_on).max
			  tokens = t.init_backup_codes!
			  "codes #{tokens.size} #{tokens.all? { |x| x.value =~ /\\A[0-9a-f]{12}\\z/ }} #{time ? 'replaced' : 'new'}"
			end
			def tt_admin_deactivate(admin, login)
			  a = tt_as(admin, "10.0.0.2")
			  u = User.find_by_login(login)
			  return "forbidden" if u == a
			  t = Redmine::Twofa.for_user(u)
			  return "none" unless t
			  t.destroy_pairing_without_verify!
			  "deactivated"
			end
			def tt_login_code(login, code)
			  User.current = nil
			  u = User.find_by_login(login); u.remote_ip = "10.0.0.3"
			  Redmine::Twofa.for_user(u).verify!(code.to_s).to_s
			end
			def tt_setting_off(admin)
			  tt_as(admin, "10.0.0.2")
			  e = Setting.set_all_from_params({"twofa" => "0"})
			  e.blank? ? "ok" : "errors"
			end
			""";

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private interface Op {
		String run(RedmineDatabase db, TwofaService twofa);
	}

	private void step(String name, String ruby, Op ours) {
		Compat.Run r = compat.redmineWithOutput(pair, HELPERS + "tt_amails { " + ruby + " }\n");
		List<String> redmineMails = r.out().stream().filter(l -> l.startsWith("MAIL ")).map(l -> l.substring(5)).toList();
		String redmineResult = r.out().stream().filter(l -> l.startsWith("RESULT ")).map(l -> l.substring(7)).findFirst().orElse("(nothing)");
		List<String> mails = new ArrayList<>();
		String[] result = new String[1];
		List<String> diff = compat.tickets(pair, db -> {
			SettingsRepository settings = new SettingsRepository(db.database());
			Notifier n = new Notifier(db.database(), settings, (lang, key) -> key, new MailQueue.Memory(), Clock.systemUTC());
			MailEvents.begin();
			try {
				result[0] = ours.run(db, new TwofaService(db.database(), settings, Clock.systemUTC(), null));
			} catch (ForbiddenException e) {
				result[0] = "forbidden";
			} finally {
				for (MailEvents.Event e : MailEvents.end()) {
					n.build(e).forEach(m -> mails.add(AccountRecoveryCompatTest.line(m)));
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

	private static long id(RedmineDatabase db, String login) {
		return new UserRepository(db.database()).findByLogin(login).orElseThrow().id();
	}

	private static String str(RedmineDatabase db, String sql, Object... args) {
		return db.database().queryOne(PreparedSql.of(sql, args), r -> r.getString(1)).orElse("");
	}

	/** The current code of the user's key (stored as is: no cipher key in the test). */
	private static String code(RedmineDatabase db, String login) {
		return TwofaService.totp(str(db, "select twofa_totp_key from users where login = ?", login), System.currentTimeMillis() / 1000);
	}

	private static String firstBackupCode(RedmineDatabase db, String login) {
		return str(db, "select t.`value` from tokens t join users u on u.id = t.user_id where u.login = ? and t.action = 'twofa_backup_code'"
				+ " order by t.id limit 1", login);
	}

	private static String backup(TwofaService t, long userId, String code) {
		return t.generateBackupCodes(userId, code, "10.0.0.1").map(b -> "codes " + b.codes().size() + " "
				+ b.codes().stream().allMatch(c -> c.matches("[0-9a-f]{12}")) + " " + (b.previous() != null ? "replaced" : "new")).orElse("invalid");
	}

	/** The TOTP code of the period just used may be given again after this (both databases). */
	private void forgetLastUse(String login) {
		compat.sqlOnBoth(pair, "update users set twofa_totp_last_used_at = twofa_totp_last_used_at - 60 where login = '"
				+ login + "'");
	}

	@Test
	void sameSetupAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("twofasetup");
		String out = null;
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			out = compat.runner.run(db, AccountRecoveryCompatTest.SETUP).get(0);
		}
		assertEquals("ok", out);

		// the provisioning URI (the QR code): issuer Setting.host_name, the login as the account
		List<String> uri = compat.runner.run(pair.redmineDb(), """
				u = User.find_by_login("carol"); u.twofa_totp_key = "%s"
				puts "OUT:" + Redmine::Twofa::Totp.new(u).provisioning_uri
				""".formatted(TwofaCompatTest.KEY));
		compat.tickets(pair, db -> {
			String ours = new TwofaService(db.database(), new SettingsRepository(db.database()), Clock.systemUTC(), null)
					.provisioningUri(TwofaCompatTest.KEY, "carol");
			if (!uri.equals(List.of(ours))) {
				differences.add("provisioning uri\n    redmine: " + uri + "\n    tickets: " + ours);
			}
		});

		// carol sets it up (with notification addresses)
		step("pairing", "tt_init('carol')", (db, t) -> t.initPairing(id(db, "carol")).map(p -> "ok").orElse("already"));
		step("a wrong code", "tt_activate('carol', '000000')", (db, t) -> t.confirmPairing(id(db, "carol"), "000000", "10.0.0.1") ? "activated" : "invalid");
		step("the code", "tt_activate('carol', tt_code('carol'))",
				(db, t) -> t.confirmPairing(id(db, "carol"), code(db, "carol"), "10.0.0.1") ? "activated" : "invalid");
		step("pairing again", "tt_init('carol')", (db, t) -> t.initPairing(id(db, "carol")).map(p -> "ok").orElse("already"));
		step("backup codes with the code used", "tt_backup('carol', tt_code('carol'))",
				(db, t) -> backup(t, id(db, "carol"), code(db, "carol")));
		forgetLastUse("carol");
		step("backup codes", "tt_backup('carol', tt_code('carol'))", (db, t) -> backup(t, id(db, "carol"), code(db, "carol")));
		step("new backup codes with a backup code", "tt_backup('carol', tt_first_backup_code('carol'))",
				(db, t) -> backup(t, id(db, "carol"), firstBackupCode(db, "carol")));
		step("a backup code to sign in", "tt_login_code('carol', tt_first_backup_code('carol'))",
				(db, t) -> String.valueOf(t.verify(id(db, "carol"), firstBackupCode(db, "carol"), null, null)));
		compat.sqlOnBoth(pair, "update users set twofa_scheme = 'totp', twofa_totp_key = '" + TwofaCompatTest.KEY + "' where login = 'alice'");
		step("another user's backup code", "tt_login_code('alice', tt_first_backup_code('carol'))",
				(db, t) -> String.valueOf(t.verify(id(db, "alice"), firstBackupCode(db, "carol"), null, null)));
		step("turning off with a wrong code", "tt_deactivate('carol', '000000')",
				(db, t) -> t.deactivate(id(db, "carol"), "000000", "10.0.0.1") ? "deactivated" : "invalid");
		step("turning off with a backup code", "tt_deactivate('carol', tt_first_backup_code('carol'))",
				(db, t) -> t.deactivate(id(db, "carol"), firstBackupCode(db, "carol"), "10.0.0.1") ? "deactivated" : "invalid");
		step("turning off again", "tt_deactivate('carol', '000000')",
				(db, t) -> t.deactivate(id(db, "carol"), "000000", "10.0.0.1") ? "deactivated" : "none");

		// bob sets it up and turns it off with a TOTP code
		step("bob pairing", "tt_init('bob')", (db, t) -> t.initPairing(id(db, "bob")).map(p -> "ok").orElse("already"));
		step("bob's code", "tt_activate('bob', tt_code('bob'))",
				(db, t) -> t.confirmPairing(id(db, "bob"), code(db, "bob"), "10.0.0.1") ? "activated" : "invalid");
		forgetLastUse("bob");
		step("bob turns it off", "tt_deactivate('bob', tt_code('bob'))",
				(db, t) -> t.deactivate(id(db, "bob"), code(db, "bob"), "10.0.0.1") ? "deactivated" : "invalid");

		// an administrator
		compat.sqlOnBoth(pair, "update users set twofa_scheme = 'totp', twofa_totp_key = '" + TwofaCompatTest.KEY
				+ "' where login in ('alice', 'taro', 'dave')");
		step("by an administrator", "tt_admin_deactivate('dave', 'alice')", (db, t) -> t.adminDeactivate(id(db, "dave"), id(db, "alice"), "10.0.0.2")
				? "deactivated" : "none");
		step("an administrator's own", "tt_admin_deactivate('dave', 'dave')",
				(db, t) -> t.adminDeactivate(id(db, "dave"), id(db, "dave"), "10.0.0.2") ? "deactivated" : "none");
		step("the setting turned off", "tt_setting_off('dave')", (db, t) -> {
			new SettingAdmin(db.database(), Clock.systemUTC()).save(Map.of("twofa", "0"), id(db, "dave"), "10.0.0.2");
			return "ok";
		});

		assertEquals(List.of(), differences, differences.size() + " differences");
	}
}
