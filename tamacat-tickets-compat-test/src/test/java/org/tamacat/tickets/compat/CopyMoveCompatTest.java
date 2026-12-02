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

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-209 moving and copying issues against Redmine 7.0.3: a move with its subtasks, time entries,
 * relations, category, version and parent; a copy with or without the link, attachments, subtasks
 * and watchers, into the same or another project, and the permissions.
 */
class CopyMoveCompatTest {

	static final String SETUP = """
			User.current = User.find(1)
			Setting.notified_events = []
			pub = Project.find_by_identifier("pub"); priv = Project.find_by_identifier("priv")
			carol = User.find_by_login("carol"); dave = User.find_by_login("dave")
			bug = Tracker.order(:id).first
			cf = IssueCustomField.create!(name: "cc", field_format: "string", is_for_all: true, tracker_ids: Tracker.pluck(:id))
			IssueCategory.create!(project: pub, name: "cat"); IssueCategory.create!(project: priv, name: "cat")
			v = Version.create!(project: pub, name: "pv")
			prio = IssuePriority.default || IssuePriority.first
			a = Issue.create!(project: pub, tracker: bug, subject: "parent A", author: carol, priority: prio, category: pub.issue_categories.first,
			  fixed_version: v, assigned_to: carol, start_date: Date.new(2026, 12, 1), due_date: Date.new(2026, 12, 5), estimated_hours: 3,
			  custom_field_values: {cf.id => "val"})
			b = Issue.create!(project: pub, tracker: bug, subject: "child B", author: carol, priority: prio, parent_issue_id: a.id)
			c = Issue.create!(project: pub, tracker: bug, subject: "child C", author: carol, priority: prio, parent_issue_id: a.id)
			d = Issue.create!(project: pub, tracker: bug, subject: "other D", author: carol, priority: prio)
			e = Issue.create!(project: pub, tracker: bug, subject: "copy me", author: carol, priority: prio, assigned_to: carol,
			  custom_field_values: {cf.id => "copied"}, description: "text")
			f = Issue.create!(project: pub, tracker: bug, subject: "sub of copy me", author: carol, priority: prio, parent_issue_id: e.id)
			IssueRelation.create!(issue_from: a, issue_to: d, relation_type: "relates")
			TimeEntry.create!(project: pub, issue: a, user: carol, author: carol, hours: 1, activity: TimeEntryActivity.where(project_id: nil).first,
			  spent_on: Date.new(2026, 12, 1))
			Attachment.create!(file: "abc", filename: "a.txt", author: carol, container: e, content_type: "text/plain")
			Watcher.create!(watchable: e, user: dave)
			Issue.where(project_id: pub.id).update_all(lock_version: 3)
			puts "OUT:ok #{a.id} #{b.id} #{c.id} #{d.id} #{e.id} #{f.id} #{cf.id}"
			""";

	static final String HELPERS = """
			require "active_support/testing/time_helpers"
			include ActiveSupport::Testing::TimeHelpers
			def tt_user(login) = (User.current = login ? User.find_by_login(login) : User.anonymous)
			def tt_errors(o) = "errors " + o.errors.attribute_names.map(&:to_s).uniq.sort.join(",")
			def tt_update(login, id, attrs)
			  u = tt_user(login); i = Issue.find(id)
			  return "forbidden" unless i.visible?(u) && i.editable?(u)
			  i.init_journal(u)
			  i.safe_attributes = attrs
			  Issue.transaction { i.save or raise ActiveRecord::Rollback } ? "saved #{i.id}" : tt_errors(i)
			end
			def tt_copy(login, from_id, project, attrs, opts)
			  u = tt_user(login); p = Project.find_by_identifier(project)
			  return "forbidden" unless u.allowed_to?(:add_issues, p)
			  i = Issue.new
			  i.init_journal(u)
			  src = Issue.visible(u).find_by(id: from_id)
			  return "notfound" unless src
			  return "forbidden" unless u.allowed_to?(:copy_issues, src.project)
			  link = case Setting.link_copied_issue when "yes" then true when "no" then false else opts["link_copy"] == "1" end
			  att = case Setting.copy_attachments_on_issue_copy when "yes" then true when "no" then false else opts["copy_attachments"] == "1" end
			  i.copy_from(src, attachments: att, subtasks: opts["copy_subtasks"].present?, watchers: u.allowed_to?(:add_issue_watchers, p), link: link)
			  i.parent_issue_id = src.parent_id
			  i.project = p
			  i.author ||= u
			  i.start_date ||= u.today if Setting.default_issue_start_date_to_creation_date?
			  off = Setting.default_issue_due_date_offset_in_days
			  i.due_date ||= u.today + off if off
			  attrs = attrs.dup
			  attrs["assigned_to_id"] = u.id.to_s if attrs["assigned_to_id"] == "me"
			  i.safe_attributes = attrs
			  i.save ? "saved #{i.id}" : tt_errors(i)
			end
			""";

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();
	private String cfId;

	private interface Op {
		String run(IssueEditService s, UserAccount user);
	}

	private void step(String name, String login, String ruby, Op ours) {
		Compat.Run byRedmine = compat.redmineWithOutput(pair, HELPERS + "travel_to(Time.now.change(usec: 0)) { puts \"OUT:\" + (" + ruby
				+ ").to_s }\n");
		String redmineOut = byRedmine.out().isEmpty() ? "(nothing)" : byRedmine.out().get(byRedmine.out().size() - 1);
		String[] result = new String[1];
		List<String> byTickets = compat.tickets(pair, db -> {
			UserAccount u = new UserRepository(db.database()).findByLogin(login).orElseThrow();
			IssueEditService s = new IssueEditService(db.database(), new SettingsRepository(db.database()), Clock.systemUTC());
			try {
				result[0] = ours.run(s, u);
			} catch (ValidationException e) {
				TreeSet<String> names = new TreeSet<>();
				for (String k : e.fieldErrors().keySet()) {
					names.add(k.startsWith("custom_field_values.") ? db.database().queryOne(PreparedSql.of("select name from custom_fields where id = ?",
							Long.parseLong(k.substring(20))), r -> r.getString(1)).orElse(k) : k);
				}
				result[0] = "errors " + String.join(",", names);
			} catch (ForbiddenException e) {
				result[0] = "forbidden";
			} catch (NotFoundException e) {
				result[0] = "notfound";
			} catch (ConflictException e) {
				result[0] = "conflict";
			}
		});
		if (!redmineOut.equals(result[0])) {
			differences.add(name + " result\n    redmine: " + redmineOut + "\n    tickets: " + result[0]);
		}
		if (!byRedmine.diff().equals(byTickets)) {
			differences.add(name + " changes\n    redmine: " + String.join("\n             ", byRedmine.diff())
					+ "\n    tickets: " + String.join("\n             ", byTickets));
		}
	}

	private static Map<String, Object> attrs(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	private static String rb(Object v) {
		return v == null ? "nil" : IssueEditCompatTest.ruby(v);
	}

	private void move(String name, String login, String id, Map<String, Object> attrs) {
		step(name, login, "tt_update(" + rb(login) + ", " + id + ", " + rb(attrs) + ")", (s, u) -> "saved "
				+ s.update(Long.parseLong(id), u, new LinkedHashMap<>(attrs)).issueId());
	}

	private void copy(String name, String login, String from, String project, Map<String, Object> attrs, Map<String, String> opts) {
		step(name, login, "tt_copy(" + rb(login) + ", " + from + ", " + rb(project) + ", " + rb(attrs) + ", " + rb(opts) + ")", (s, u) -> {
			Map<String, Object> params = new LinkedHashMap<>();
			params.put("project_id", project);
			params.putAll(attrs);
			return "saved " + s.copy(u, Long.parseLong(from), params, opts).issueId();
		});
	}

	private String query(String sql, Object... args) {
		String[] out = new String[1];
		compat.tickets(pair, db -> out[0] = db.database().queryList(PreparedSql.of(sql, args), r -> r.getString(1)).stream().findFirst()
				.orElse("0"));
		return out[0];
	}

	@Test
	void sameCopiesAndMovesAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("copymove");
		String out = null;
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			out = compat.runner.run(db, SETUP).get(0);
		}
		assertTrue(out.startsWith("ok"), out);
		String[] ids = out.split(" ");
		String a = ids[1], b = ids[2], d = ids[4], e = ids[5];
		cfId = ids[7];
		String priv = query("select id from projects where identifier = 'priv'");
		String pub = query("select id from projects where identifier = 'pub'");
		String privatePub = query("select id from issues where subject = 'pub-2'");

		// copies
		copy("copy with link, attachments, subtasks", "carol", e, "pub", attrs("subject", "the copy"), Map.of("link_copy", "1",
				"copy_attachments", "1", "copy_subtasks", "1"));
		copy("copy without options", "carol", e, "pub", attrs(), Map.of());
		copy("copy with a changed custom field", "carol", a, "pub", attrs("custom_field_values", attrs(cfId, "changed")), Map.of("link_copy", "1"));
		copy("copy into another project", "admin", a, "priv", attrs(), Map.of("link_copy", "1", "copy_attachments", "1"));
		copy("without copy_issues", "dave", e, "pub", attrs(), Map.of());
		copy("a copy of an issue not visible", "bob", privatePub, "pub", attrs(), Map.of());

		// moves
		move("move not allowed (stays)", "carol", a, attrs("project_id", priv));
		move("move with subtasks, time, relations", "admin", a, attrs("project_id", priv));
		move("move a subtask back (the parent is cleared)", "admin", b, attrs("project_id", pub));
		move("move by identifier", "admin", d, attrs("project_id", "priv", "notes", "moved"));

		assertEquals(List.of(), differences, differences.size() + " differences");
	}
}
