/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.issue.query.IssueQuery;
import org.tamacat.tickets.issue.query.IssueQuery.Filter;
import org.tamacat.tickets.issue.query.IssueQuery.Sort;
import org.tamacat.tickets.issue.query.IssueQueryService;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-104 against Redmine 7.0.3: the same filters and sort criteria give the same issues in the
 * same order, and the same count, for several users (with different time zones) and projects.
 */
class IssueQueryCompatTest {

	/** Varied attributes, written with Redmine's models, on top of the permission scenario. */
	static final String ATTRIBUTES = """
			User.current = User.find(1)
			today = Date.today
			statuses = IssueStatus.order(:id).pluck(:id)
			priorities = IssuePriority.order(:id).pluck(:id)
			words = ["alpha beta", "Alpha", "gamma 日本語", "テスト 100%", "under_score", "delta", "Beta gamma"]
			Project.order(:id).each_with_index do |p, i|
			  Version.create!(project: p, name: "v#{i}", effective_date: (i.even? ? today + i : nil)) unless p.archived?
			  IssueCategory.create!(project: p, name: "cat#{i}") unless p.archived?
			end
			Issue.order(:id).each_with_index do |is, n|
			  v = Version.where(project_id: is.project_id).first
			  c = IssueCategory.where(project_id: is.project_id).first
			  st = statuses[n % statuses.size]
			  closed = IssueStatus.find(st).is_closed
			  is.update_columns(subject: "#{words[n % words.size]} #{n}", status_id: st, priority_id: priorities[n % priorities.size],
			    due_date: (n % 5 == 0 ? nil : today + (n % 21 - 10)), start_date: (n % 4 == 0 ? nil : today - (n % 9)),
			    done_ratio: (n * 10) % 110, estimated_hours: (n % 3 == 0 ? nil : (n % 7) * 1.5),
			    created_on: Time.now - (n % 30).days - (n % 5).hours, updated_on: Time.now - (n % 12).days - n.minutes,
			    closed_on: (closed ? Time.now - (n % 6).days : nil), fixed_version_id: (n % 3 == 1 ? nil : v&.id),
			    category_id: (n.even? ? c&.id : nil))
			end
			# watchers and journals (some with private notes) for the watcher_id / updated_by filters
			users = %w[alice bob carol dave].map { |l| User.find_by_login(l) }
			Issue.order(:id).each_with_index do |is, n|
			  Watcher.create(watchable: is, user: users[n % 4]) if n % 3 == 0
			  Watcher.create(watchable: is, user: users[(n + 1) % 4]) if n % 5 == 0
			  if n % 4 == 0
			    Journal.create!(journalized: is, user: users[n % 4], notes: "note #{n}", private_notes: (n % 8 == 0))
			  end
			end
			{ "alice" => "Tokyo", "bob" => "Hawaii" }.each do |l, tz|
			  u = User.find_by_login(l); pr = u.pref; pr.time_zone = tz; pr.save!
			end
			puts "OUT:ok #{Issue.count}"
			""";

	record Case(String name, List<Filter> filters, List<Sort> sort) {
	}

	private static Filter f(String field, String op, String... values) {
		return new Filter(field, op, values.length == 0 ? List.of("") : List.of(values));
	}

	private static List<Sort> s(String... colDir) {
		List<Sort> out = new ArrayList<>();
		for (String cd : colDir) {
			String[] x = cd.split(":");
			out.add(new Sort(x[0], x.length > 1 && x[1].equals("desc")));
		}
		return out;
	}

	static List<Case> cases() {
		LocalDate today = LocalDate.now(ZoneOffset.UTC);
		List<Case> c = new ArrayList<>();
		List<Sort> byId = s("id:desc");
		c.add(new Case("default", IssueQuery.DEFAULT_FILTERS, byId));
		c.add(new Case("all", List.of(), byId));
		c.add(new Case("closed", List.of(f("status_id", "c")), byId));
		c.add(new Case("status_in", List.of(f("status_id", "=", "1", "2")), byId));
		c.add(new Case("status_not", List.of(f("status_id", "!", "1")), byId));
		c.add(new Case("tracker", List.of(f("tracker_id", "=", "1")), byId));
		c.add(new Case("tracker_not", List.of(f("tracker_id", "!", "2")), byId));
		c.add(new Case("assigned_me", List.of(f("assigned_to_id", "=", "me")), byId));
		c.add(new Case("assigned_not_me", List.of(f("assigned_to_id", "!", "me")), byId));
		c.add(new Case("assigned_any", List.of(f("assigned_to_id", "*")), byId));
		c.add(new Case("assigned_none", List.of(f("assigned_to_id", "!*")), byId));
		c.add(new Case("author_me", List.of(f("author_id", "=", "me")), byId));
		c.add(new Case("priority", List.of(f("priority_id", "=", "2", "3")), byId));
		c.add(new Case("version_any", List.of(f("fixed_version_id", "*")), byId));
		c.add(new Case("version_none", List.of(f("fixed_version_id", "!*")), byId));
		c.add(new Case("category_any", List.of(f("category_id", "*")), byId));
		c.add(new Case("category_none", List.of(f("category_id", "!*")), byId));
		c.add(new Case("private", List.of(f("is_private", "=", "1")), byId));
		c.add(new Case("public", List.of(f("is_private", "=", "0")), byId));
		c.add(new Case("subject_word", List.of(f("subject", "~", "alpha")), byId));
		c.add(new Case("subject_words", List.of(f("subject", "~", "alpha beta")), byId));
		c.add(new Case("subject_phrase", List.of(f("subject", "~", "\"beta gamma\"")), byId));
		c.add(new Case("subject_any_word", List.of(f("subject", "*~", "alpha delta")), byId));
		c.add(new Case("subject_not", List.of(f("subject", "!~", "alpha")), byId));
		c.add(new Case("subject_starts", List.of(f("subject", "^", "Alpha")), byId));
		c.add(new Case("subject_ends", List.of(f("subject", "$", "5")), byId));
		c.add(new Case("subject_kanji", List.of(f("subject", "~", "日本")), byId));
		c.add(new Case("subject_percent", List.of(f("subject", "~", "100%")), byId));
		c.add(new Case("subject_underscore", List.of(f("subject", "~", "under_score")), byId));
		c.add(new Case("subject_short", List.of(f("subject", "~", "a 12")), byId));
		for (String op : List.of("t", "ld", "nd", "w", "lw", "l2w", "nw", "m", "lm", "nm", "y", "*", "!*")) {
			c.add(new Case("due_" + op, List.of(f("due_date", op)), byId));
		}
		for (String op : List.of(">t-", "<t-", "><t-", ">t+", "<t+", "><t+", "t+", "t-")) {
			c.add(new Case("due_" + op + "3", List.of(f("due_date", op, "3")), byId));
		}
		c.add(new Case("due_eq", List.of(f("due_date", "=", today.toString())), byId));
		c.add(new Case("due_ge", List.of(f("due_date", ">=", today.minusDays(2).toString())), byId));
		c.add(new Case("due_le", List.of(f("due_date", "<=", today.plusDays(2).toString())), byId));
		c.add(new Case("due_between", List.of(f("due_date", "><", today.minusDays(4).toString(), today.plusDays(4).toString())), byId));
		c.add(new Case("start_w", List.of(f("start_date", "w")), byId));
		c.add(new Case("created_7", List.of(f("created_on", ">t-", "7")), byId));
		c.add(new Case("created_t", List.of(f("created_on", "t")), byId));
		c.add(new Case("created_between", List.of(f("created_on", "><t-", "10")), byId));
		c.add(new Case("updated_lw", List.of(f("updated_on", "lw")), byId));
		c.add(new Case("closed_any", List.of(f("closed_on", "*")), byId));
		c.add(new Case("closed_2", List.of(f("closed_on", ">t-", "2")), byId));
		c.add(new Case("done_ge", List.of(f("done_ratio", ">=", "50")), byId));
		c.add(new Case("done_eq", List.of(f("done_ratio", "=", "30")), byId));
		c.add(new Case("done_between", List.of(f("done_ratio", "><", "20", "60")), byId));
		c.add(new Case("est_ge", List.of(f("estimated_hours", ">=", "3")), byId));
		c.add(new Case("est_eq", List.of(f("estimated_hours", "=", "1.5")), byId));
		c.add(new Case("est_none", List.of(f("estimated_hours", "!*")), byId));
		c.add(new Case("project_mine", List.of(f("project_id", "=", "mine")), byId));
		c.add(new Case("watcher_me", List.of(f("watcher_id", "=", "me")), byId));
		c.add(new Case("watcher_not_me", List.of(f("watcher_id", "!", "me")), byId));
		c.add(new Case("updated_by_me", List.of(f("updated_by", "=", "me")), byId));
		c.add(new Case("updated_by_not_me", List.of(f("updated_by", "!", "me")), byId));
		c.add(new Case("project_active", List.of(f("project.status", "=", "1")), byId));
		c.add(new Case("combined", List.of(f("status_id", "o"), f("tracker_id", "=", "1", "2"), f("subject", "~", "gamma")), byId));
		for (String sort : List.of("tracker", "status:desc", "priority:desc", "subject", "assigned_to", "author:desc", "updated_on:desc",
				"due_date", "fixed_version", "category", "done_ratio:desc", "estimated_hours", "project", "start_date:desc",
				"created_on", "closed_on:desc", "is_private", "id")) {
			c.add(new Case("sort_" + sort, List.of(), s(sort)));
		}
		c.add(new Case("sort_two", List.of(), s("priority:desc", "due_date")));
		return c;
	}

	static final List<String> SUBPROJECT_CASES = List.of("subproject_none", "subproject_child", "subproject_not_child", "subproject_all");

	static String ruby(String login, String projectIdentifier, List<Case> cases, String child) {
		StringBuilder sb = new StringBuilder();
		sb.append("u = ").append(login.equals("(anonymous)") ? "User.anonymous" : "User.find_by_login(\"" + login + "\")").append("\n");
		sb.append("User.current = u\n");
		sb.append("proj = ").append(projectIdentifier == null ? "nil" : "Project.find_by_identifier(\"" + projectIdentifier + "\")")
				.append("\n");
		sb.append("run = lambda do |name, filters, sort|\n")
				.append("  q = IssueQuery.new(name: \"_\", project: proj)\n")
				.append("  q.filters = filters\n")
				.append("  q.sort_criteria = sort\n")
				.append("  puts \"OUT:#{name} #{q.issue_count} #{q.issues(limit: 2000).map(&:id).join(\",\")}\"\n")
				.append("end\n");
		for (Case c : cases) {
			sb.append("run.call(\"").append(c.name()).append("\", {");
			for (Filter f : c.filters()) {
				sb.append("\"").append(f.field()).append("\" => {operator: \"").append(f.operator()).append("\", values: [");
				sb.append(String.join(", ", f.values().stream().map(v -> "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"").toList()));
				sb.append("]}, ");
			}
			sb.append("}, [");
			sb.append(String.join(", ", c.sort().stream().map(s -> "[\"" + s.column() + "\", \"" + (s.desc() ? "desc" : "asc") + "\"]").toList()));
			sb.append("])\n");
		}
		return sb.toString();
	}

	static List<Case> subprojectCases(String childId) {
		List<Sort> byId = s("id:desc");
		return List.of(
				new Case("subproject_none", List.of(f("subproject_id", "!*")), byId),
				new Case("subproject_child", List.of(f("subproject_id", "=", childId)), byId),
				new Case("subproject_not_child", List.of(f("subproject_id", "!", childId)), byId),
				new Case("subproject_all", List.of(f("subproject_id", "*")), byId));
	}

	@Test
	void sameIssuesAsRedmine() {
		Compat compat = Compat.require();
		Compat.Pair p = compat.pair("query");
		assertTrue(compat.runner.run(p.redmineDb(), PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
		assertTrue(compat.runner.run(p.redmineDb(), ATTRIBUTES).get(0).startsWith("ok"));

		List<String> differences = new ArrayList<>();
		int compared = 0;
		long nonEmpty = 0;
		try (RedmineDatabase db = RedmineDatabase.open(compat.config(p.redmineDb(), false))) {
			IssueQueryService service = new IssueQueryService(db.database(), new SettingsRepository(db.database()));
			UserRepository users = new UserRepository(db.database());
			Map<String, Long> projects = new LinkedHashMap<>();
			for (String ident : List.of("pub", "priv", "child")) {
				projects.put(ident, db.database().queryOne(PreparedSql.of("select id from projects where identifier = ?", ident),
						r -> r.getLong(1)).orElseThrow());
			}
			for (String login : List.of("admin", "alice", "bob", "dave")) {
				UserAccount user = users.findByLogin(login).orElseThrow();
				AccessControl ac = AccessControl.forUser(db.database(), user);
				QueryContext ctx = QueryContext.of(db.database(), new SettingsRepository(db.database()), user, ZoneOffset.UTC,
						Clock.systemUTC());
				for (String context : new String[] { null, "pub", "priv" }) {
					List<Case> cases = new ArrayList<>(cases());
					String bobId = String.valueOf(users.findByLogin("bob").orElseThrow().id());
					String daveId = String.valueOf(users.findByLogin("dave").orElseThrow().id());
					cases.add(new Case("watcher_others", List.of(f("watcher_id", "=", bobId, daveId)), s("id:desc")));
					cases.add(new Case("watcher_me_and_other", List.of(f("watcher_id", "=", "me", daveId)), s("id:desc")));
					cases.add(new Case("updated_by_dave", List.of(f("updated_by", "=", daveId)), s("id:desc")));
					if ("priv".equals(context)) {
						cases.addAll(subprojectCases(String.valueOf(projects.get("child"))));
					}
					Map<String, String> expected = new LinkedHashMap<>();
					for (String line : compat.runner.run(p.redmineDb(), ruby(login, context, cases, null))) {
						int sp = line.indexOf(' ');
						expected.put(line.substring(0, sp), line.substring(sp + 1));
					}
					Long projectId = context == null ? null : projects.get(context);
					for (Case c : cases) {
						IssueQuery q = new IssueQuery(projectId, c.filters(), c.sort(), 1, 2000);
						IssueQueryService.Result r = service.run(q, ac, ctx);
						String actual = (r.total() + " " + String.join(",", r.issues().stream().map(x -> String.valueOf(x.id())).toList())).strip();
						String exp = expected.get(c.name()) == null ? "(missing)" : expected.get(c.name()).strip();
						compared++;
						if (!exp.startsWith("0")) {
							nonEmpty++;
						}
						if (System.getenv("TTKT_COMPAT_DEBUG") != null && context == null) {
							System.out.println("case> " + login + " " + c.name() + " " + exp);
						}
						if (!exp.equals(actual)) {
							differences.add(login + " " + (context == null ? "(all)" : context) + " " + c.name()
									+ "\n    redmine: " + exp + "\n    tickets: " + actual);
						}
					}
				}
			}
		}
		assertTrue(compared > 500, "compared: " + compared);
		assertTrue(nonEmpty > compared / 2, "most cases return issues: " + nonEmpty + " of " + compared);
		assertEquals(List.of(), differences.subList(0, Math.min(15, differences.size())), differences.size() + " differences");
	}
}
