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
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.issue.query.IssueQuery;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.timelog.TimeEntryService;
import org.tamacat.tickets.timelog.TimeReport;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-203 spent time against Redmine 7.0.3: logging time (the hours formats, the default activity,
 * an activity the project overrides, an issue of the project, logging for another user, the
 * maximum hours per day, required fields), editing and deleting (own entries, others'), the
 * {@code own} visibility of entries, the time entry query (filters, sorts, total hours) and the
 * report (criteria and periods).
 */
class TimelogCompatTest {

	static final String SETUP = """
			User.current = User.find(1)
			pub = Project.find_by_identifier("pub")
			own = Role.create!(name: "TimeOwn", time_entries_visibility: "own", permissions: [:view_issues, :view_time_entries, :log_time, :edit_own_time_entries])
			Member.create!(project: pub, principal: User.find_by_login("bob"), role_ids: [own.id])
			shared = TimeEntryActivity.shared.active.order(:position).to_a
			TimeEntryActivity.create!(name: "PubOff", project: pub, parent: shared.first, active: false, position: 99)
			puts "OUT:#{shared.map(&:id).join(",")}"
			""";

	static final String HELPERS = """
			require "active_support/testing/time_helpers"
			include ActiveSupport::Testing::TimeHelpers
			def tt_user(login) = (User.current = login ? User.find_by_login(login) : User.anonymous)
			def tt_errors(o) = "errors " + o.errors.attribute_names.map(&:to_s).uniq.sort.join(",")
			def tt_create(login, project, params)
			  u = tt_user(login); p = project && Project.find(project); issue = nil
			  if p.nil? && params["issue_id"].present?
			    issue = Issue.find_by(id: params["issue_id"]); return "notfound" unless issue
			    p = issue.project
			    return "forbidden" unless u.allowed_to?(:log_time, p)
			  else
			    return "forbidden" unless u.allowed_to?({controller: "timelog", action: "create"}, p, global: true)
			  end
			  t = TimeEntry.new(project: p, issue: issue, author: u, user: u, spent_on: u.today)
			  t.safe_attributes = params
			  return "forbidden" if t.project && !u.allowed_to?(:log_time, t.project)
			  t.save ? "saved" : tt_errors(t)
			end
			def tt_update(login, id, params)
			  u = tt_user(login); t = TimeEntry.find_by(id: id)
			  return "notfound" unless t
			  return "forbidden" unless t.visible?(u) && t.editable_by?(u) && u.allowed_to?({controller: "timelog", action: "update"}, t.project)
			  t.safe_attributes = params
			  t.save ? "saved" : tt_errors(t)
			end
			def tt_delete(login, ids)
			  u = tt_user(login); ts = TimeEntry.where(id: ids).to_a
			  return "notfound" if ts.empty?
			  return "forbidden" unless ts.all? { |t| t.editable_by?(u) }
			  TimeEntry.transaction { ts.each(&:destroy) }; "ok"
			end
			def tt_query(login, project, filters, sort)
			  tt_user(login)
			  q = TimeEntryQuery.new(name: "_", project: project && Project.find(project)); q.filters = {}
			  filters.each { |f, op, v| q.add_filter(f, op, v) }
			  q.sort_criteria = sort
			  s = q.results_scope
			  "#{s.count} #{q.total_for(:hours)} " + s.pluck(:id).join(",")
			end
			def tt_report(login, project, criteria, columns, filters)
			  tt_user(login)
			  q = TimeEntryQuery.new(name: "_", project: project && Project.find(project)); q.filters = {}
			  filters.each { |f, op, v| q.add_filter(f, op, v) }
			  r = Redmine::Helpers::TimeReport.new(q.project, criteria, columns, q.results_scope)
			  rows = r.hours.map { |h| (criteria.map { |c| h[c].to_s } + [h[columns].to_s, h["hours"].to_f.round(4).to_s]).join("|") }.sort
			  "#{r.total_hours.to_f.round(4)} #{r.periods.join(",")} " + rows.join(";")
			end
			""";

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private interface Op {
		String run(RedmineDatabase db, TimeEntryService s, UserAccount user);
	}

	private UserAccount user(RedmineDatabase db, String login) {
		return login == null ? null : new UserRepository(db.database()).findByLogin(login).orElseThrow();
	}

	private String step(String name, String login, String ruby, Op ours) {
		Compat.Run byRedmine = compat.redmineWithOutput(pair, HELPERS + "travel_to(Time.now.change(usec: 0)) { puts \"OUT:\" + (" + ruby
				+ ").to_s }\n");
		String redmineOut = byRedmine.out().isEmpty() ? "(nothing)" : byRedmine.out().get(byRedmine.out().size() - 1);
		String[] result = new String[1];
		List<String> byTickets = compat.tickets(pair, db -> {
			TimeEntryService s = new TimeEntryService(db.database(), new SettingsRepository(db.database()), Clock.systemUTC());
			try {
				result[0] = ours.run(db, s, user(db, login));
			} catch (ValidationException e) {
				// "field#2" is a second message of the field (ErrorMessages drops the suffix); Redmine's names are unique
				result[0] = "errors " + e.fieldErrors().keySet().stream().map(k -> k.replaceFirst("#\\d+$", "")).distinct().sorted()
						.collect(Collectors.joining(","));
			} catch (ForbiddenException e) {
				result[0] = "forbidden";
			} catch (NotFoundException e) {
				result[0] = "notfound";
			}
		});
		if (!redmineOut.equals(result[0])) {
			differences.add(name + " result\n    redmine: " + redmineOut + "\n    tickets: " + result[0]);
		}
		if (!byRedmine.diff().equals(byTickets)) {
			differences.add(name + " changes\n    redmine: " + String.join("\n             ", byRedmine.diff())
					+ "\n    tickets: " + String.join("\n             ", byTickets));
		}
		return redmineOut;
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

	private void create(String name, String login, String project, Map<String, Object> params) {
		step(name, login, "tt_create(" + rb(login) + ", " + rb(project) + ", " + rb(params) + ")", (db, s, u) -> {
			Long pid = project == null ? null
					: db.database().queryOne(PreparedSql.of("select id from projects where identifier = ?", project), r -> r.getLong(1)).orElseThrow();
			if (pid == null && !params.containsKey("issue_id") && !AccessControl.forUser(db.database(), u).allowedToGlobally("log_time")) {
				return "forbidden";
			}
			if (pid == null && params.containsKey("issue_id")) {
				long iid = Long.parseLong(String.valueOf(params.get("issue_id")));
				Long ip = db.database().queryOne(PreparedSql.of("select project_id from issues where id = ?", iid), r -> r.getLong(1)).orElse(null);
				if (ip == null) {
					return "notfound";
				}
				if (!AccessControl.forUser(db.database(), u).allowedTo("log_time", ip)) {
					return "forbidden";
				}
			} else if (pid != null && !AccessControl.forUser(db.database(), u).allowedTo("log_time", pid)) {
				return "forbidden";
			}
			s.create(u, pid, new LinkedHashMap<>(params));
			return "saved";
		});
	}

	private void update(String name, String login, long id, Map<String, Object> params) {
		step(name, login, "tt_update(" + rb(login) + ", " + id + ", " + rb(params) + ")", (db, s, u) -> {
			s.update(id, u, new LinkedHashMap<>(params));
			return "saved";
		});
	}

	/** A filter list as Ruby [[field, op, [values]], ...]. */
	private static String rubyFilters(List<IssueQuery.Filter> filters) {
		return "[" + filters.stream().map(f -> "[" + rb(f.field()) + ", " + rb(f.operator()) + ", " + rb(f.values()) + "]")
				.collect(Collectors.joining(", ")) + "]";
	}

	private static String rubySort(List<IssueQuery.Sort> sort) {
		return "[" + sort.stream().map(s -> "[" + rb(s.column()) + ", " + rb(s.desc() ? "desc" : "asc") + "]").collect(Collectors.joining(", "))
				+ "]";
	}

	private Long projectId(RedmineDatabase db, String project) {
		return project == null ? null
				: db.database().queryOne(PreparedSql.of("select id from projects where identifier = ?", project), r -> r.getLong(1)).orElseThrow();
	}

	private void query(String name, String login, String project, List<IssueQuery.Filter> filters, List<IssueQuery.Sort> sort) {
		step(name, login, "tt_query(" + rb(login) + ", " + rb(project) + ", " + rubyFilters(filters) + ", " + rubySort(sort) + ")",
				(db, s, u) -> {
					AccessControl access = u == null ? AccessControl.anonymous(db.database()) : AccessControl.forUser(db.database(), u);
					QueryContext ctx = QueryContext.of(db.database(), new SettingsRepository(db.database()), u, null, Clock.systemUTC());
					Long pid = projectId(db, project);
					TimeEntryService.Result r = s.query(pid, filters, sort, 1, 1000, access, ctx);
					return r.total() + " " + r.totalHours() + " " + s.ids(pid, filters, sort, access, ctx).stream().map(String::valueOf)
							.collect(Collectors.joining(","));
				});
	}

	private void report(String name, String login, String project, List<String> criteria, String columns, List<IssueQuery.Filter> filters) {
		step(name, login, "tt_report(" + rb(login) + ", " + rb(project) + ", " + rb(criteria) + ", " + rb(columns) + ", " + rubyFilters(filters)
				+ ")", (db, s, u) -> {
					AccessControl access = u == null ? AccessControl.anonymous(db.database()) : AccessControl.forUser(db.database(), u);
					QueryContext ctx = QueryContext.of(db.database(), new SettingsRepository(db.database()), u, null, Clock.systemUTC());
					TimeReport.Report r = new TimeReport(db.database(), new SettingsRepository(db.database())).run(projectId(db, project), filters,
							criteria, columns, access, ctx);
					List<String> rows = r.rows().stream().map(x -> String.join("|", x.values().stream().map(v -> v == null ? "" : String.valueOf(v))
							.toList()) + "|" + x.period() + "|" + Math.round(x.hours() * 10000) / 10000.0).sorted().toList();
					return Math.round(r.totalHours() * 10000) / 10000.0 + " " + String.join(",", r.periods()) + " " + String.join(";", rows);
				});
	}

	private static IssueQuery.Filter f(String field, String op, String... values) {
		return new IssueQuery.Filter(field, op, List.of(values));
	}

	@Test
	void sameTimeTrackingAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("timelog");
		String activities = null;
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			compat.runner.run(db, "Setting.notified_events = []\nputs 'OUT:ok'");
			activities = compat.runner.run(db, SETUP).get(0);
		}
		String[] act = activities.split(",");
		String first = act[0];
		String second = act[1];
		long pubIssue = compat.tickets(pair, db -> {
		}).isEmpty() ? issueOf("pub") : issueOf("pub");
		long privIssue = issueOf("priv");

		// logging time
		create("hours h:mm, default activity", "carol", "pub", attrs("hours", "1:30", "comments", "first", "spent_on", "2026-11-02"));
		create("from an issue, 2h30", "carol", null, attrs("issue_id", String.valueOf(pubIssue), "hours", "2h30", "activity_id", second,
				"spent_on", "2026-11-03"));
		create("for another member", "carol", "pub", attrs("user_id", userId("bob"), "hours", "1.25", "activity_id", second,
				"spent_on", "2026-11-04"));
		create("for a member who may not log time", "carol", "pub", attrs("user_id", userId("dave"), "hours", "1", "activity_id", second));
		create("hours not a number", "bob", "pub", attrs("hours", "abc", "activity_id", second));
		create("own entry, 45m", "bob", "pub", attrs("hours", "45m", "activity_id", second, "spent_on", "2026-11-10", "comments", "bob's"));
		create("for another user without the permission", "bob", "pub", attrs("user_id", userId("carol"), "hours", "1", "activity_id", second));
		create("no permission", "dave", "pub", attrs("hours", "1", "activity_id", second));
		create("activity overridden by the project", "carol", "pub", attrs("hours", "1", "activity_id", first));
		create("issue of another project", "carol", "pub", attrs("hours", "1", "activity_id", second, "issue_id", String.valueOf(privIssue)));
		create("negative hours", "carol", "pub", attrs("hours", "-1", "activity_id", second));
		create("blank hours", "carol", "pub", attrs("hours", "", "activity_id", second));
		create("comments too long", "carol", "pub", attrs("hours", "1", "activity_id", second, "comments", "c".repeat(1025)));
		create("invalid date", "carol", "pub", attrs("hours", "1", "activity_id", second, "spent_on", "2026-13-45"));
		create("hours with a comma", "admin", "pub", attrs("hours", "0,5", "activity_id", second, "spent_on", "2026-10-30"));

		// editing and deleting
		long e1 = entryId("first");
		long bobs = entryId("bob's");
		update("edit hours and comments", "carol", e1, attrs("hours", "3", "comments", "changed"));
		update("edit another user's entry (not visible)", "bob", e1, attrs("hours", "1"));
		update("edit own entry", "bob", bobs, attrs("hours", "1", "spent_on", "2026-11-11"));
		update("edit with an invalid activity", "carol", e1, attrs("activity_id", first));
		compat.sqlOnBoth(pair, "delete from settings where name = 'timelog_max_hours_per_day'",
				"insert into settings (name, value, updated_on) values ('timelog_max_hours_per_day', '4', now())");
		create("more than the maximum per day", "carol", "pub", attrs("hours", "1.5", "activity_id", second, "spent_on", "2026-11-02"));
		compat.sqlOnBoth(pair, "delete from settings where name = 'timelog_required_fields'",
				"insert into settings (name, value, updated_on) values ('timelog_required_fields', '---\n- issue_id\n', now())");
		create("issue required", "carol", "pub", attrs("hours", "1", "activity_id", second, "spent_on", "2026-11-05"));
		compat.sqlOnBoth(pair, "delete from settings where name in ('timelog_required_fields', 'timelog_max_hours_per_day')");

		// queries
		List<IssueQuery.Sort> bySpent = List.of(new IssueQuery.Sort("spent_on", true));
		query("all of pub", "carol", "pub", List.of(f("spent_on", "*")), bySpent);
		query("own entries only", "bob", "pub", List.of(f("spent_on", "*")), bySpent);
		query("anonymous", null, "pub", List.of(f("spent_on", "*")), bySpent);
		query("everywhere, mine, by hours", "carol", null, List.of(f("user_id", "=", "me")), List.of(new IssueQuery.Sort("hours", false)));
		query("everywhere as admin, by user", "admin", null, List.of(f("spent_on", "*")), List.of(new IssueQuery.Sort("user", false)));
		query("hours >= 1.5", "carol", "pub", List.of(f("hours", ">=", "1.5")), List.of(new IssueQuery.Sort("activity", true)));
		query("activity", "carol", "pub", List.of(f("activity_id", "=", second)), List.of(new IssueQuery.Sort("issue", false)));
		query("issue and subtasks", "carol", "pub", List.of(f("issue_id", "~", String.valueOf(pubIssue))), bySpent);
		query("filter without values (skipped)", "carol", "pub", List.of(f("issue_id", "!*")), bySpent);
		query("no issue", "carol", "pub", List.of(f("issue_id", "!*", "")), List.of(new IssueQuery.Sort("tweek", false)));
		query("comments", "carol", "pub", List.of(f("comments", "~", "chan")), bySpent);
		query("date range", "carol", "pub", List.of(f("spent_on", "><", "2026-11-01", "2026-11-05")), List.of(new IssueQuery.Sort("created_on", true)));
		query("author", "carol", "pub", List.of(f("author_id", "=", userId("carol"))), List.of(new IssueQuery.Sort("issue.status", false)));
		query("issue tracker", "admin", null, List.of(f("issue.tracker_id", "=", "1")), List.of(new IssueQuery.Sort("project", false)));

		// report
		report("by user and activity, month", "carol", "pub", List.of("user", "activity"), "month", List.of(f("spent_on", "*")));
		report("by project, week", "admin", null, List.of("project"), "week", List.of(f("spent_on", "*")));
		report("by issue and status, day", "carol", "pub", List.of("issue", "status"), "day", List.of(f("spent_on", "*")));
		report("own entries, year", "bob", "pub", List.of("user"), "year", List.of(f("spent_on", "*")));

		// deleting
		long e2 = entryId("first", true);
		step("delete another user's entry", "bob", "tt_delete(\"bob\", [" + e1 + "])", (db, s, u) -> {
			s.delete(List.of(e1), u);
			return "ok";
		});
		step("delete", "carol", "tt_delete(\"carol\", [" + e1 + ", 99999])", (db, s, u) -> {
			s.delete(List.of(e1, 99999L), u);
			return "ok";
		});
		assertTrue(e2 > 0);
		assertEquals(List.of(), differences, differences.size() + " differences");
	}

	private long issueOf(String project) {
		long[] id = new long[1];
		compat.tickets(pair, db -> id[0] = db.database().queryOne(PreparedSql.of("select min(i.id) from issues i join projects p"
				+ " on p.id = i.project_id where p.identifier = ? and i.is_private = ?", project, false), r -> r.getLong(1)).orElseThrow());
		return id[0];
	}

	private String userId(String login) {
		long[] id = new long[1];
		compat.tickets(pair, db -> id[0] = new UserRepository(db.database()).findByLogin(login).orElseThrow().id());
		return String.valueOf(id[0]);
	}

	private long entryId(String comments) {
		return entryId(comments, false);
	}

	private long entryId(String comments, boolean any) {
		long[] id = new long[1];
		compat.tickets(pair, db -> id[0] = db.database().queryOne(PreparedSql.of("select coalesce(min(id), 0) from time_entries where comments"
				+ (any ? " is not null or id > 0" : " = ?"), any ? new Object[0] : new Object[] { comments }), r -> r.getLong(1)).orElse(0L));
		return id[0];
	}
}
