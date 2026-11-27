/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.PermissionCatalog;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-101 against Redmine 7.0.3: Redmine builds a permission scenario with its own models, then
 * answers {@code allowed_to?} for every user, project and permission, {@code Project.allowed_to},
 * {@code Issue.visible} and global permissions; tamacat-tickets must give the same answers on
 * the same database.
 */
class PermissionCompatTest {

	static final List<String> USERS = List.of("admin", "taro", "alice", "bob", "carol", "dave", "(anonymous)");

	/** The scenario, written with Redmine's models (validations bypassed only where noted). */
	static final String SCENARIO = """
			User.current = User.find(1)
			manager, developer, reporter = Role.where(builtin: 0).order(:id).first(3)
			own = Role.create!(name: "Own", issues_visibility: "own", permissions: [:view_issues, :add_issues, :add_issue_notes])
			limited = Role.new(name: "Limited", issues_visibility: "all", permissions: [:view_issues, :edit_issues, :log_time])
			limited.set_permission_trackers(:view_issues, [Tracker.order(:id).first.id])
			limited.save!
			empty = Role.create!(name: "Empty", issues_visibility: "default", permissions: [])
			all_modules = Redmine::AccessControl.available_project_modules.map(&:to_s)
			trackers = Tracker.pluck(:id)
			mk = lambda do |ident, pub, parent = nil, modules = all_modules, inherit = false|
			  p = Project.new(name: ident, identifier: ident, is_public: pub, enabled_module_names: modules, tracker_ids: trackers, inherit_members: inherit)
			  p.save!
			  p.set_parent!(parent) if parent
			  p.reload
			end
			pub = mk.call("pub", true)
			priv = mk.call("priv", false)
			child = mk.call("child", true, priv, all_modules, true)
			closed = mk.call("closed", true)
			archived = mk.call("archived", true)
			noissues = mk.call("noissues", true, nil, all_modules - ["issue_tracking"])
			groupproj = mk.call("groupproj", false)
			override = mk.call("override", true)
			users = {}
			%w[alice bob carol dave].each do |l|
			  u = User.new(firstname: l, lastname: "Test", mail: "#{l}@example.com"); u.login = l; u.password = "Password123!"; u.save!
			  users[l] = u
			end
			g = Group.new(lastname: "G1"); g.save!; g.users << users["alice"]
			Member.create!(project: priv, principal: users["alice"], role_ids: [developer.id])
			Member.create!(project: groupproj, principal: g, role_ids: [developer.id])
			Member.create!(project: pub, principal: users["carol"], role_ids: [manager.id])
			Member.create!(project: closed, principal: users["carol"], role_ids: [own.id])
			Member.create!(project: archived, principal: users["carol"], role_ids: [limited.id])
			Member.create!(project: pub, principal: users["dave"], role_ids: [empty.id])
			Member.create!(project: noissues, principal: users["dave"], role_ids: [reporter.id])
			Member.create!(project: priv, principal: users["dave"], role_ids: [limited.id])
			Member.create!(project: override, principal: GroupNonMember.first, role_ids: [own.id])
			Member.create!(project: override, principal: GroupAnonymous.first, role_ids: [limited.id])
			Project.where(id: closed.id).update_all(status: Project::STATUS_CLOSED) # Project#close did not take effect here
			archived.archive
			bug, feature = trackers.first(2)
			n = 0
			[pub, priv, child, closed, archived, noissues, groupproj, override].each do |p|
			  [[false, 1, nil, bug], [true, 1, nil, bug], [true, users["dave"].id, nil, feature], [true, 1, users["alice"].id, feature],
			   [true, 1, g.id, bug], [false, users["bob"].id, nil, feature], [true, users["carol"].id, nil, bug]].each do |priv_flag, author, assignee, tracker|
			    n += 1
			    i = Issue.new(project_id: p.id, tracker_id: tracker, subject: "#{p.identifier}-#{n}", author: User.find(1), priority: IssuePriority.default || IssuePriority.first)
			    i.save!(validate: false)
			    # authors / assignees / privacy set directly: the scenario needs combinations the UI would refuse
			    i.update_columns(is_private: priv_flag, author_id: author, assigned_to_id: assignee)
			  end
			end
			puts "OUT:ok #{Project.count} #{Issue.count}"
			""";

	/** Redmine's answers for one user. */
	static String questions(String login) {
		String user = login.equals("(anonymous)") ? "User.anonymous" : "User.find_by_login(\"" + login + "\")";
		return """
				u = %s
				perms = Redmine::AccessControl.permissions.map(&:name)
				Project.order(:id).each do |p|
				  puts "OUT:A #{p.id} " + perms.map { |x| u.allowed_to?(x, p) ? 1 : 0 }.join
				end
				perms.each { |x| puts "OUT:P #{x} #{Project.allowed_to(u, x).order(:id).pluck(:id).join(",")}" }
				puts "OUT:I #{Issue.visible(u).order(:id).pluck(:id).join(",")}"
				puts "OUT:G " + perms.map { |x| u.allowed_to?(x, nil, global: true) ? 1 : 0 }.join
				""".formatted(user);
	}

	@Test
	void sameAnswersAsRedmine() {
		Compat compat = Compat.require();
		Compat.Pair p = compat.pair("perm");
		assertTrue(compat.runner.run(p.redmineDb(), SCENARIO).get(0).startsWith("ok"));

		List<String> perms = PermissionCatalog.get().all().stream().map(PermissionCatalog.Permission::name).toList();
		List<String> differences = new ArrayList<>();
		java.util.Set<String> visibleIssueSets = new java.util.LinkedHashSet<>();
		int answers = 0;
		try (RedmineDatabase db = RedmineDatabase.open(compat.config(p.redmineDb(), false))) {
			List<Long> projectIds = db.database().queryList(PreparedSql.of("select id from projects order by id"), r -> r.getLong(1));
			for (String login : USERS) {
				List<String> expected = compat.runner.run(p.redmineDb(), questions(login));
				AccessControl ac = login.equals("(anonymous)") ? AccessControl.anonymous(db.database())
						: AccessControl.forUser(db.database(), new UserRepository(db.database()).findByLogin(login).orElseThrow());
				List<String> actual = new ArrayList<>();
				for (long projectId : projectIds) {
					StringBuilder sb = new StringBuilder("A " + projectId + " ");
					perms.forEach(x -> sb.append(ac.allowedTo(x, projectId) ? '1' : '0'));
					actual.add(sb.toString());
				}
				for (String x : perms) {
					actual.add("P " + x + " " + join(ac.allowedProjectIds(x)));
				}
				actual.add("I " + join(ac.visibleIssueIds()));
				StringBuilder g = new StringBuilder("G ");
				perms.forEach(x -> g.append(ac.allowedToGlobally(x) ? '1' : '0'));
				actual.add(g.toString());

				answers += expected.size();
				Map<String, String> exp = byKey(expected);
				visibleIssueSets.add(exp.get("I"));
				System.out.println("visible issues of " + login + ": " + (exp.get("I").isEmpty() ? 0 : exp.get("I").split(",").length));
				Map<String, String> act = byKey(actual);
				exp.forEach((k, v) -> {
					if (!v.equals(act.get(k))) {
						differences.add(login + " " + k + "\n    redmine: " + v + "\n    tickets: " + act.get(k) + describe(k, v, act.get(k), perms));
					}
				});
				assertEquals(exp.keySet(), act.keySet(), login);
			}
		}
		assertTrue(answers > 500, "answers compared: " + answers);
		// the scenario must tell the users apart (not everyone sees everything or nothing)
		assertTrue(visibleIssueSets.size() >= 5, "distinct visible issue sets: " + visibleIssueSets.size());
		assertEquals(List.of(), differences.subList(0, Math.min(20, differences.size())), differences.size() + " differences");
	}

	private static String join(List<Long> ids) {
		return String.join(",", ids.stream().map(String::valueOf).toList());
	}

	private static Map<String, String> byKey(List<String> lines) {
		Map<String, String> m = new TreeMap<>();
		for (String l : lines) {
			String[] f = l.split(" ", -1);
			String key = f[0].equals("I") || f[0].equals("G") ? f[0] : f[0] + " " + f[1];
			m.put(key, l.substring(key.length()).strip());
		}
		return m;
	}

	/** For "A" / "G" lines: which permissions differ. */
	private static String describe(String key, String exp, String act, List<String> perms) {
		if (act == null || !(key.startsWith("A") || key.startsWith("G")) || exp.length() != act.length()) {
			return "";
		}
		List<String> names = new ArrayList<>();
		for (int i = 0; i < exp.length(); i++) {
			if (exp.charAt(i) != act.charAt(i)) {
				names.add(perms.get(i) + "=" + exp.charAt(i));
			}
		}
		return "\n    differ (redmine value): " + names;
	}
}
