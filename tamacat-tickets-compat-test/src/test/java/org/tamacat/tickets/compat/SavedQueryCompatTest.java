/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.issue.query.IssueQueryService;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.issue.query.SavedQueryRepository;
import org.tamacat.tickets.issue.query.SavedQueryRepository.SavedQuery;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/** T-104 saved queries against Redmine 7.0.3: which ones a user sees, what they return, the default. */
class SavedQueryCompatTest {

	static final String QUERIES = """
			User.current = User.find(1)
			developer = Role.where(builtin: 0).order(:id).to_a[1]
			alice, bob = User.find_by_login("alice"), User.find_by_login("bob")
			pub, priv = Project.find_by_identifier("pub"), Project.find_by_identifier("priv")
			mk = lambda do |name, user, project, visibility, filters, sort, roles = []|
			  q = IssueQuery.new(name: name, user: user, project: project, visibility: visibility)
			  q.filters = filters
			  q.sort_criteria = sort
			  q.column_names = [:tracker, :subject, :due_date]
			  q.role_ids = roles.map(&:id) if roles.any?
			  q.save!(validate: false)
			  q
			end
			q1 = mk.call("Public open bugs", User.find(1), nil, 2, {"status_id" => {operator: "o", values: [""]}, "tracker_id" => {operator: "=", values: ["1"]}}, [["priority", "desc"]])
			q2 = mk.call("Alice private", alice, nil, 0, {"assigned_to_id" => {operator: "=", values: ["me"]}}, [["id", "asc"]])
			q3 = mk.call("Developers in priv", User.find(1), priv, 1, {"status_id" => {operator: "*", values: [""]}}, [], [developer])
			q4 = mk.call("Pub public", User.find(1), pub, 2, {"subject" => {operator: "~", values: ["alpha"]}}, [["subject", "asc"]])
			q5 = mk.call("Bob private in pub", bob, pub, 0, {}, [])
			q6 = mk.call("Developers anywhere", User.find(1), nil, 1, {"done_ratio" => {operator: ">=", values: ["50"]}}, [], [developer])
			Setting.default_issue_query = q1.id.to_s
			pr = alice.pref; pr.default_issue_query = q2.id.to_s; pr.save!
			pub.update_column(:default_issue_query_id, q4.id)
			puts "OUT:ok"
			""";

	static String questions(String login) {
		return """
				u = User.find_by_login("%s")
				User.current = u
				[nil, "pub", "priv"].each do |ident|
				  p = ident && Project.find_by_identifier(ident)
				  qs = IssueQuery.visible(u).global_or_on_project(p).sorted.to_a
				  puts "OUT:V#{ident} " + qs.map(&:id).join(",")
				  qs.each { |q| q.project = p; puts "OUT:C#{ident}-#{q.id} #{q.issue_count}" }
				  puts "OUT:D#{ident} #{IssueQuery.default(project: p, user: u)&.id}"
				end
				""".formatted(login);
	}

	@Test
	void sameSavedQueriesAsRedmine() {
		Compat compat = Compat.require();
		Compat.Pair p = compat.pair("saved");
		assertTrue(compat.runner.run(p.redmineDb(), PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
		assertTrue(compat.runner.run(p.redmineDb(), IssueQueryCompatTest.ATTRIBUTES).get(0).startsWith("ok"));
		assertEquals(List.of("ok"), compat.runner.run(p.redmineDb(), QUERIES));
		List<String> differences = new ArrayList<>();
		try (RedmineDatabase db = RedmineDatabase.open(compat.config(p.redmineDb(), false))) {
			SettingsRepository settings = new SettingsRepository(db.database());
			SavedQueryRepository repo = new SavedQueryRepository(db.database(), settings);
			IssueQueryService service = new IssueQueryService(db.database(), settings);
			for (String login : List.of("admin", "alice", "bob", "dave")) {
				Map<String, String> expected = new TreeMap<>();
				for (String line : compat.runner.run(p.redmineDb(), questions(login))) {
					int sp = line.indexOf(' ');
					expected.put(line.substring(0, sp), line.substring(sp + 1).strip());
				}
				UserAccount user = new UserRepository(db.database()).findByLogin(login).orElseThrow();
				AccessControl ac = AccessControl.forUser(db.database(), user);
				QueryContext ctx = QueryContext.of(db.database(), settings, user, ZoneOffset.UTC, Clock.systemUTC());
				Map<String, String> actual = new TreeMap<>();
				for (String ident : new String[] { null, "pub", "priv" }) {
					Long pid = ident == null ? null : db.database().queryOne(PreparedSql.of("select id from projects where identifier = ?",
							ident), r -> r.getLong(1)).orElseThrow();
					String key = ident == null ? "" : ident;
					List<SavedQuery> qs = repo.visible(ac, user, pid);
					actual.put("V" + key, String.join(",", qs.stream().map(q -> String.valueOf(q.id())).toList()));
					for (SavedQuery q : qs) {
						actual.put("C" + key + "-" + q.id(), String.valueOf(service.run(SavedQueryRepository.toIssueQuery(q, pid, 1, 1),
								ac, ctx).total()));
					}
					actual.put("D" + key, repo.defaultQuery(ac, user, pid).map(q -> String.valueOf(q.id())).orElse(""));
				}
				for (var e : expected.entrySet()) {
					if (!e.getValue().equals(actual.get(e.getKey()))) {
						differences.add(login + " " + e.getKey() + "\n    redmine: " + e.getValue() + "\n    tickets: " + actual.get(e.getKey()));
					}
				}
				assertEquals(expected.keySet(), actual.keySet(), login);
			}
		}
		assertEquals(List.of(), differences.subList(0, Math.min(15, differences.size())), differences.size() + " differences");
	}
}
