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
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-106 creating and updating issues against Redmine 7.0.3 (golden master): the same edits on two
 * copies, by Redmine's model ({@code safe_attributes=} and {@code save}, as the controller calls
 * them) and by IssueEditService, change the same rows. Covers defaults, custom values, journals
 * (private notes split), subtasks (nested set, derived parents, "subtask" journals), tracker
 * change, the workflow's read-only / required fields, closing duplicates, rescheduling following
 * issues, conflicts and permissions.
 * <p>
 * Redmine runs with the time frozen for each edit: a parent saved twice within the same second is
 * written once (Rails sees no change of {@code updated_on}), and tamacat-tickets uses one time per edit.
 */
class IssueEditCompatTest {

	static final String SETUP = """
			User.current = User.find(1)
			Setting.notified_events = []
			developer = Role.where(builtin: 0).order(:id).to_a[1]
			bug, feature = Tracker.order(:id).first(2)
			IssueCustomField.create!(name: "cs", field_format: "string", is_for_all: true, tracker_ids: [bug.id, feature.id], max_length: 10)
			IssueCustomField.create!(name: "cl", field_format: "list", possible_values: %w[x y z], multiple: true, is_for_all: true,
			  tracker_ids: [bug.id, feature.id], default_value: "x")
			IssueCustomField.create!(name: "ci", field_format: "int", is_for_all: true, tracker_ids: [bug.id])
			IssueCustomField.create!(name: "creq", field_format: "string", is_for_all: true, tracker_ids: [feature.id], is_required: true,
			  default_value: "dflt")
			first = IssueStatus.order(:id).first
			WorkflowPermission.create!(tracker_id: bug.id, old_status_id: first.id, role_id: developer.id, field_name: "due_date", rule: "readonly")
			WorkflowPermission.create!(tracker_id: bug.id, old_status_id: first.id, role_id: developer.id, field_name: "start_date", rule: "required")
			pr = User.find_by_login("dave").pref; pr.auto_watch_on = []; pr.save!
			puts "OUT:ok #{WorkflowTransition.count} #{IssueCustomField.order(:id).pluck(:id).join(",")}"
			""";

	/** The controller's steps on the model, for one create or update. */
	static final String HELPERS = """
			require "active_support/testing/time_helpers"
			include ActiveSupport::Testing::TimeHelpers
			def tt_create(login, project, attrs)
			  u = User.find_by_login(login); User.current = u
			  i = Issue.new
			  i.project = Project.find_by_identifier(project)
			  i.author ||= u
			  i.start_date ||= u.today if Setting.default_issue_start_date_to_creation_date?
			  off = Setting.default_issue_due_date_offset_in_days
			  i.due_date ||= u.today + off if off
			  attrs = attrs.dup
			  attrs["assigned_to_id"] = u.id.to_s if attrs["assigned_to_id"] == "me"
			  i.safe_attributes = attrs
			  i.tracker ||= i.allowed_target_trackers.first
			  unless u.allowed_to?(:add_issues, i.project)
			    puts "OUT:forbidden"; return
			  end
			  if i.save
			    puts "OUT:saved #{i.id}"
			  else
			    puts "OUT:errors " + i.errors.attribute_names.map(&:to_s).sort.join(",")
			  end
			end
			def tt_update(login, id, attrs)
			  u = User.find_by_login(login); User.current = u
			  i = Issue.find(id)
			  unless i.visible?(u) && i.editable?(u)
			    puts "OUT:forbidden"; return
			  end
			  i.init_journal(u)
			  attrs = attrs.dup
			  attrs["assigned_to_id"] = u.id.to_s if attrs["assigned_to_id"] == "me"
			  i.safe_attributes = attrs
			  begin
			    saved = Issue.transaction { i.save or raise ActiveRecord::Rollback }
			  rescue ActiveRecord::StaleObjectError
			    puts "OUT:conflict"; return
			  end
			  if saved
			    puts "OUT:saved #{i.id}"
			  else
			    puts "OUT:errors " + i.errors.attribute_names.map(&:to_s).sort.join(",")
			  end
			end
			""";

	/** A Ruby literal of a String / List / Map value. */
	static String ruby(Object v) {
		if (v instanceof Map<?, ?> m) {
			List<String> parts = new ArrayList<>();
			m.forEach((k, x) -> parts.add(ruby(String.valueOf(k)) + " => " + ruby(x)));
			return "{" + String.join(", ", parts) + "}";
		}
		if (v instanceof List<?> l) {
			return "[" + String.join(", ", l.stream().map(IssueEditCompatTest::ruby).toList()) + "]";
		}
		String s = String.valueOf(v);
		StringBuilder b = new StringBuilder("\"");
		for (char c : s.toCharArray()) {
			switch (c) {
			case '"' -> b.append("\\\"");
			case '\\' -> b.append("\\\\");
			case '\n' -> b.append("\\n");
			case '#' -> b.append("\\#");
			default -> b.append(c);
			}
		}
		return b.append('"').toString();
	}

	@SafeVarargs
	static Map<String, Object> attrs(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	/** One edit on both sides; returns the issue id Redmine saved (or null). */
	private Long step(String name, String login, String project, Long issueId, Map<String, Object> attrs) {
		String call = "travel_to(Time.now.change(usec: 0)) { " + (issueId == null ? "tt_create(" + ruby(login) + ", " + ruby(project) + ", "
				+ ruby(attrs) + ")" : "tt_update(" + ruby(login) + ", " + issueId + ", " + ruby(attrs) + ")") + " }";
		Compat.Run byRedmine = compat.redmineWithOutput(pair, HELPERS + call + "\n");
		String redmineOut = byRedmine.out().isEmpty() ? "(nothing)" : byRedmine.out().get(byRedmine.out().size() - 1);
		String[] ticketsOut = new String[1];
		List<String> byTickets = compat.tickets(pair, db -> {
			UserAccount user = new UserRepository(db.database()).findByLogin(login).orElseThrow();
			IssueEditService service = new IssueEditService(db.database(), new SettingsRepository(db.database()), Clock.systemUTC());
			try {
				IssueEditService.Saved saved = issueId == null ? service.create(user, withProject(attrs, project))
						: service.update(issueId, user, attrs);
				ticketsOut[0] = "saved " + saved.issueId();
			} catch (ValidationException e) {
				TreeSet<String> names = new TreeSet<>();
				for (String k : e.fieldErrors().keySet()) {
					if (k.startsWith("custom_field_values.")) {
						names.add(db.database().queryOne(PreparedSql.of("select name from custom_fields where id = ?",
								Long.parseLong(k.substring(20))), r -> r.getString(1)).orElse(k));
					} else {
						names.add(k);
					}
				}
				ticketsOut[0] = "errors " + String.join(",", names);
			} catch (ConflictException e) {
				ticketsOut[0] = "conflict";
			} catch (ForbiddenException e) {
				ticketsOut[0] = "forbidden";
			}
		});
		if (!redmineOut.equals(ticketsOut[0])) {
			differences.add(name + " result\n    redmine: " + redmineOut + "\n    tickets: " + ticketsOut[0]);
		}
		if (!byRedmine.diff().equals(byTickets)) {
			differences.add(name + " changes\n    redmine: " + String.join("\n             ", byRedmine.diff())
					+ "\n    tickets: " + String.join("\n             ", byTickets));
		}
		return redmineOut.startsWith("saved ") ? Long.valueOf(redmineOut.substring(6)) : null;
	}

	private static Map<String, Object> withProject(Map<String, Object> attrs, String project) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("project_id", project);
		m.putAll(attrs);
		return m;
	}

	private void onBoth(String ruby) {
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			compat.runner.run(db, ruby);
		}
	}

	@Test
	void sameChangesAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("edit");
		String setupOut = null;
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			assertTrue(compat.runner.run(db, IssueQueryCompatTest.ATTRIBUTES).get(0).startsWith("ok"));
			setupOut = compat.runner.run(db, SETUP).get(0);
		}
		String[] cfIds = setupOut.split(" ")[2].split(",");
		String cs = cfIds[cfIds.length - 4], cl = cfIds[cfIds.length - 3], ci = cfIds[cfIds.length - 2];
		long bug, feature, high, closed, second;
		try (RedmineDatabase db = RedmineDatabase.open(compat.config(pair.redmineDb(), false))) {
			var d = db.database();
			bug = d.queryList(PreparedSql.of("select id from trackers order by id"), r -> r.getLong(1)).get(0);
			feature = d.queryList(PreparedSql.of("select id from trackers order by id"), r -> r.getLong(1)).get(1);
			high = d.queryList(PreparedSql.of("select id from enumerations where type = 'IssuePriority' order by position desc"),
					r -> r.getLong(1)).get(0);
			closed = d.queryList(PreparedSql.of("select id from issue_statuses where is_closed = ? order by position", true),
					r -> r.getLong(1)).get(0);
			second = d.queryList(PreparedSql.of("select id from issue_statuses order by position"), r -> r.getLong(1)).get(1);
			long daveId = d.queryOne(PreparedSql.of("select id from users where login = 'dave'"), r -> r.getLong(1)).orElseThrow();

			Long n = step("create", "carol", "pub", null, attrs("tracker_id", String.valueOf(bug), "subject", "Created by carol",
					"description", "line a\nline b", "priority_id", String.valueOf(high), "assigned_to_id", "me", "start_date", "2026-12-01",
					"due_date", "2026-12-10", "estimated_hours", "2h30",
					"custom_field_values", attrs(cs, "hello", cl, List.of("y", "z"), ci, "12"), "watcher_user_ids", List.of(String.valueOf(daveId))));
			step("update", "carol", null, n, attrs("status_id", String.valueOf(second), "notes", "first note", "assigned_to_id", "",
					"custom_field_values", attrs(cs, "world", cl, List.of("z")), "due_date", "2026-12-12", "lock_version", "1"));
			step("invalid", "carol", null, n, attrs("subject", "", "custom_field_values", attrs(cs, "far too long text", ci, "x1"),
					"start_date", "2026-12-31"));
			Long c = step("child", "carol", "pub", null, attrs("tracker_id", String.valueOf(bug), "subject", "child",
					"parent_issue_id", String.valueOf(n), "start_date", "2026-11-20", "due_date", "2026-12-20", "estimated_hours", "4",
					"done_ratio", "30"));
			step("child progress", "carol", null, c, attrs("done_ratio", "80", "notes", "progress"));
			step("private note", "carol", null, n, attrs("notes", "secret", "private_notes", "1"));
			step("private note with changes", "carol", null, n, attrs("notes", "secret2", "private_notes", "1", "subject", "renamed"));
			step("detach child", "carol", null, c, attrs("parent_issue_id", ""));
			step("change tracker", "carol", null, c, attrs("tracker_id", String.valueOf(feature)));
			step("required by workflow", "alice", "priv", null, attrs("tracker_id", String.valueOf(bug), "subject", "by alice"));
			step("read-only by workflow", "alice", "priv", null, attrs("tracker_id", String.valueOf(bug), "subject", "by alice",
					"start_date", "2026-12-01", "due_date", "2026-12-31"));

			Long d1 = step("dup 1", "carol", "pub", null, attrs("tracker_id", String.valueOf(bug), "subject", "original"));
			Long d2 = step("dup 2", "carol", "pub", null, attrs("tracker_id", String.valueOf(bug), "subject", "duplicate"));
			onBoth("IssueRelation.new(issue_from_id: " + d2 + ", issue_to_id: " + d1 + ", relation_type: 'duplicates').save!(validate: false)");
			step("close with duplicate", "carol", null, d1, attrs("status_id", String.valueOf(closed), "notes", "closing"));

			Long p1 = step("prec 1", "carol", "pub", null, attrs("tracker_id", String.valueOf(bug), "subject", "first",
					"start_date", "2026-12-01", "due_date", "2026-12-02"));
			Long p2 = step("prec 2", "carol", "pub", null, attrs("tracker_id", String.valueOf(bug), "subject", "second",
					"start_date", "2026-12-03", "due_date", "2026-12-04"));
			onBoth("IssueRelation.new(issue_from_id: " + p1 + ", issue_to_id: " + p2 + ", relation_type: 'precedes', delay: 1).save!(validate: false)");
			step("reschedule following", "carol", null, p1, attrs("due_date", "2026-12-07"));

			step("stale", "carol", null, n, attrs("subject", "stale", "lock_version", "0"));
			step("not allowed", "dave", null, n, attrs("subject", "by dave"));
			step("notes only", "carol", null, n, attrs("notes", "just a note"));
			step("nothing", "carol", null, n, attrs());
		}
		assertEquals(List.of(), differences, differences.size() + " differences");
	}
}
