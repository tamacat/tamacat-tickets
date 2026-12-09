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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.mail.MailMessage;
import org.tamacat.tickets.mail.MailQueue;
import org.tamacat.tickets.mail.Notifier;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;
import org.tamacat.tickets.wiki.WikiEditService;

/**
 * T-303 against Redmine 7.0.3 (COMPATIBILITY.md C-10): the notification mails of issue creation,
 * issue updates (notes, status, assignee to a group, private notes, a custom field only some roles
 * see, a description with new mentions, relations), high priority issues and wiki pages. For each
 * mail: the recipients, the subject (for the wiki, the "[project]" part: the wording is our own),
 * the From name and address, the Message-ID / References tokens and the header fields mail
 * filters use. The users cover every {@code mail_notification} option, a locked user, watchers
 * (a group, the wiki, a page), mentions, extra addresses with and without {@code notify}, and
 * {@code no_self_notified}.
 */
class MailCompatTest {

	static final String SETUP = """
			# the security notifications of new addresses run as async jobs and race on user_preferences: run them inline, undelivered
			ActionMailer::MailDeliveryJob.queue_adapter = ActiveJob::QueueAdapters::InlineAdapter.new
			ActionMailer::Base.perform_deliveries = false
			User.current = User.find(1)
			admin = User.find(1)
			admin.update_column(:mail_notification, "only_my_events")
			Setting.host_name = "tickets.example.com"
			Setting.protocol = "https"
			Setting.app_title = "Tickets"
			Setting.issue_group_assignment = "1"
			Setting.notified_events = %w[issue_added issue_updated wiki_content_added wiki_content_updated]
			Setting.default_users_no_self_notified = "1"
			manager, developer, reporter = Role.where(builtin: 0).order(:id).first(3)
			own = Role.find_by(name: "Own")
			all_modules = Redmine::AccessControl.available_project_modules.map(&:to_s)
			mailp = Project.new(name: "Mail project", identifier: "mailp", is_public: false, enabled_module_names: all_modules, tracker_ids: Tracker.pluck(:id))
			mailp.save!
			mk = lambda do |l, mn|
			  u = User.new(firstname: l, lastname: "Mail", mail: "#{l}@example.com"); u.login = l; u.password = "Password123!"
			  u.mail_notification = mn; u.save!; u
			end
			eve = mk.call("eve", "all"); frank = mk.call("frank", "none"); grace = mk.call("grace", "only_assigned")
			heidi = mk.call("heidi", "only_owner"); ivan = mk.call("ivan", "only_my_watches"); judy = mk.call("judy", "selected")
			ken = mk.call("ken", "only_my_events"); locked = mk.call("locked", "all"); nomail = mk.call("nomail", "all")
			locked.lock!
			EmailAddress.where(user_id: nomail.id).delete_all
			carol = User.find_by_login("carol"); dave = User.find_by_login("dave"); bob = User.find_by_login("bob"); g = Group.find_by(lastname: "G1")
			dave.update_column(:mail_notification, "all")
			dave.pref.no_self_notified = false; dave.pref.save!
			ken.pref.notify_about_high_priority_issues = true; ken.pref.save!
			EmailAddress.create!(user: carol, address: "carol2@example.com", notify: true)
			EmailAddress.create!(user: carol, address: "carol3@example.com", notify: false)
			manager.add_permission!(:view_private_notes, :set_notes_private)
			developer.remove_permission!(:view_private_notes)
			[[carol, manager], [dave, developer], [eve, developer], [frank, developer], [grace, developer], [heidi, developer],
			 [ivan, developer], [judy, developer], [ken, developer], [locked, developer], [nomail, developer], [g, developer], [bob, own]].each do |u, r|
			  Member.create!(project: mailp, principal: u, role_ids: [r.id])
			end
			Member.find_by(project: mailp, user_id: judy.id).update_column(:mail_notification, true)
			secret = IssueCustomField.create!(name: "Secret", field_format: "string", is_for_all: true, visible: false, role_ids: [manager.id], tracker_ids: Tracker.pluck(:id))
			prios = IssuePriority.active.to_a
			IssuePriority.update_all(is_default: false); prios[1].update_column(:is_default, true)
			puts "OUT:ok #{secret.id} #{g.id} #{prios.last.id} #{IssueStatus.order(:id).second.id}"
			""";

	static final String HELPERS = """
			def tt_mail(m)
			  hs = %w[X-Redmine-Project X-Redmine-Issue-Tracker X-Redmine-Issue-Id X-Redmine-Issue-Author X-Redmine-Issue-Assignee
			          X-Redmine-Issue-Priority X-Redmine-Wiki-Page-Id X-Redmine-Host X-Redmine-Site X-Redmine-Sender List-Id
			          Auto-Submitted X-Auto-Response-Suppress].map { |h| m[h] ? "#{h}=#{m[h].value}" : nil }.compact
			  subject = m.subject.to_s
			  subject = subject.sub(/\\] .*/, "] (wiki)") if m["X-Redmine-Wiki-Page-Id"]
			  refs = Array(m.references).join(" ")
			  "to=#{m.to.sort.join(',')} subject=#{subject} from=#{m[:from].display_names.first}|#{m.from.first} mid=#{m.message_id} refs=#{refs} #{hs.join(' ')}".gsub(/\\.\\d{14}\\./, ".T.")
			end
			def tt_mails
			  ActionMailer::Base.delivery_method = :test
			  ActionMailer::Base.perform_deliveries = true
			  ActionMailer::Base.deliveries.clear
			  Mailer.with_synched_deliveries { yield }
			  ActionMailer::Base.deliveries.map { |m| tt_mail(m) }.sort.each { |l| puts "OUT:MAIL " + l }
			end
			def tt_wiki(login, title, text)
			  u = User.find_by_login(login); User.current = u
			  page = Project.find_by_identifier("mailp").wiki.find_or_new_page(title)
			  content = page.content || WikiContent.new(page: page)
			  content.text = text; content.author = u; content.comments = "c"
			  page.save_with_content(content) ? "saved" : "failed"
			end
			""";

	private static final Pattern FROM = Pattern.compile("\\A\\s*(.*?)\\s*<([^<>]+)>\\s*\\z", Pattern.DOTALL);

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private interface Op {
		void run(RedmineDatabase db, UserAccount user);
	}

	/** Runs the change on both sides and compares the mails. */
	private void step(String name, String login, String ruby, Op ours) {
		Compat.Run r = compat.redmineWithOutput(pair, IssueEditCompatTest.HELPERS + RelationWatcherCompatTest.HELPERS + HELPERS
				+ "tt_mails { " + ruby + " }\n");
		List<String> redmine = r.out().stream().filter(l -> l.startsWith("MAIL ")).map(l -> l.substring(5)).toList();
		List<String> tickets = new ArrayList<>();
		compat.tickets(pair, db -> {
			UserAccount u = new UserRepository(db.database()).findByLogin(login).orElseThrow();
			Notifier n = new Notifier(db.database(), new SettingsRepository(db.database()), (lang, key) -> key, new MailQueue.Memory(),
					Clock.systemUTC());
			MailEvents.begin();
			try {
				ours.run(db, u);
			} finally {
				for (MailEvents.Event e : MailEvents.end()) {
					n.build(e).forEach(m -> tickets.add(line(m)));
				}
			}
		});
		List<String> sorted = tickets.stream().sorted().toList();
		if (System.getenv("TTKT_COMPAT_DEBUG") != null) {
			System.out.println("==== " + name);
			sorted.forEach(l -> System.out.println("  " + l));
		}
		if (!redmine.equals(sorted)) {
			differences.add(name + "\n    redmine: " + String.join("\n             ", redmine) + "\n    tickets: "
					+ String.join("\n             ", sorted));
		}
	}

	private static final List<String> HEADERS = List.of("X-Redmine-Project", "X-Redmine-Issue-Tracker", "X-Redmine-Issue-Id",
			"X-Redmine-Issue-Author", "X-Redmine-Issue-Assignee", "X-Redmine-Issue-Priority", "X-Redmine-Wiki-Page-Id", "X-Redmine-Host",
			"X-Redmine-Site", "X-Redmine-Sender", "List-Id", "Auto-Submitted", "X-Auto-Response-Suppress");

	/** The same line as {@code tt_mail}. */
	private static String line(MailMessage m) {
		List<String> hs = new ArrayList<>();
		for (String h : HEADERS) {
			if (m.header(h) != null) {
				hs.add(h + "=" + m.header(h));
			}
		}
		String subject = m.subject();
		if (m.header("X-Redmine-Wiki-Page-Id") != null) {
			subject = subject.replaceFirst("\\] .*", "] (wiki)");
		}
		Matcher f = FROM.matcher(m.from());
		String name = "";
		String addr = m.from();
		if (f.matches()) {
			name = f.group(1);
			if (name.length() >= 2 && name.startsWith("\"") && name.endsWith("\"")) {
				name = name.substring(1, name.length() - 1);
			}
			addr = f.group(2);
		}
		String mid = m.header("Message-ID") == null ? "" : m.header("Message-ID").replaceAll("[<>]", "");
		String refs = m.header("References") == null ? "" : m.header("References").replaceAll("[<>]", "");
		return ("to=" + String.join(",", m.to().stream().sorted().toList()) + " subject=" + subject + " from=" + name + "|" + addr + " mid="
				+ mid + " refs=" + refs + " " + String.join(" ", hs)).replaceAll("\\.\\d{14}\\.", ".T.");
	}

	private static IssueEditService edit(RedmineDatabase db) {
		return new IssueEditService(db.database(), new SettingsRepository(db.database()), Clock.systemUTC());
	}

	private void create(String name, String login, Map<String, Object> attrs) {
		step(name, login, "tt_create(" + rb(login) + ", \"mailp\", " + rb(attrs) + ")", (db, u) -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("project_id", "mailp");
			m.putAll(attrs);
			edit(db).create(u, m);
		});
	}

	private void update(String name, String login, long id, Map<String, Object> attrs) {
		step(name, login, "tt_update(" + rb(login) + ", " + id + ", " + rb(attrs) + ")", (db, u) -> edit(db).update(id, u,
				new LinkedHashMap<>(attrs)));
	}

	private void wiki(String name, String login, String title, String text) {
		step(name, login, "tt_wiki(" + rb(login) + ", " + rb(title) + ", " + rb(text) + ")", (db, u) -> {
			Map<String, Object> params = new LinkedHashMap<>();
			params.put("text", text);
			params.put("comments", "c");
			SettingsRepository settings = new SettingsRepository(db.database());
			org.tamacat.tickets.attachment.AttachmentService attachments = new org.tamacat.tickets.attachment.AttachmentService(db.database(),
					settings, new org.tamacat.tickets.storage.LocalAttachmentStorage(java.nio.file.Path.of("target", "mail-files")),
					Clock.systemUTC());
			new WikiEditService(db.database(), settings, Clock.systemUTC(), attachments).save("mailp", title, u, params);
		});
	}

	private void onBoth(String ruby) {
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			compat.runner.run(db, ruby + "\nputs 'OUT:ok'");
		}
	}

	private static String rb(Object v) {
		return v == null ? "nil" : IssueEditCompatTest.ruby(v);
	}

	private static Map<String, Object> attrs(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	private long lastIssue() {
		long[] id = new long[1];
		compat.tickets(pair, db -> id[0] = db.database().queryOne(PreparedSql.of("select max(id) from issues"), r -> r.getLong(1)).orElseThrow());
		return id[0];
	}

	private String userId(String login) {
		String[] id = new String[1];
		compat.tickets(pair, db -> id[0] = String.valueOf(new UserRepository(db.database()).findByLogin(login).orElseThrow().id()));
		return id[0];
	}

	@Test
	void sameMailsAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("mail");
		String[] out = null;
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			out = compat.runner.run(db, SETUP).get(0).split(" ");
		}
		assertEquals("ok", out[0], String.join(" ", out));
		String secret = out[1];
		String group = out[2];
		String high = out[3];
		String status2 = out[4];

		create("a new issue: assignee, watcher, mentions", "carol", attrs("subject", "first", "assigned_to_id", userId("grace"),
				"description", "Hi @bob and @frank, also @nobody and @locked.", "watcher_user_ids", List.of(userId("ivan"), "")));
		long first = lastIssue();
		update("notes with a mention and a status", "dave", first, attrs("notes", "ping @heidi", "status_id", status2));
		update("to a group (the previous assignee too)", "carol", first, attrs("assigned_to_id", group));
		update("private notes", "carol", first, attrs("notes", "secret", "private_notes", "1"));
		update("a field only managers see", "carol", first, attrs("custom_field_values", attrs(secret, "x")));
		update("new mentions in the description", "carol", first, attrs("description", "Hi @bob and @frank, now @judy and @ken."));
		create("high priority", "admin", attrs("subject", "urgent", "priority_id", high));
		long urgent = lastIssue();
		create("by a user who does not want own mails", "ken", attrs("subject", "ken's"));
		step("a relation (a journal on each issue)", "carol", "tt_relate(\"carol\", " + first + ", {\"relation_type\" => \"relates\", \"issue_to_id\" => \""
				+ urgent + "\"})", (db, u) -> edit(db).addRelations(first, u, "relates", String.valueOf(urgent), null));
		onBoth("Watcher.create!(watchable: Project.find_by_identifier('mailp').wiki, user: User.find_by_login('ivan'))");
		wiki("a new wiki page", "carol", "Mail_page", "hello @eve");
		onBoth("Watcher.create!(watchable: Project.find_by_identifier('mailp').wiki.find_page('Mail_page'), user: User.find_by_login('heidi'))");
		wiki("a wiki page updated", "dave", "Mail_page", "hello @eve and @grace");
		onBoth("Setting.notified_events = %w[issue_note_added issue_status_updated]");
		update("an event not notified", "carol", first, attrs("subject", "first renamed"));
		update("notes only", "carol", first, attrs("notes", "only notes"));
		onBoth("Setting.mail_from = 'Ticket system <tickets@example.net>'\nSetting.show_status_changes_in_mail_subject = '0'");
		update("mail_from with a name, no status in the subject", "dave", first, attrs("notes", "n", "status_id", "1"));

		assertEquals(List.of(), differences, differences.size() + " differences");
	}
}
