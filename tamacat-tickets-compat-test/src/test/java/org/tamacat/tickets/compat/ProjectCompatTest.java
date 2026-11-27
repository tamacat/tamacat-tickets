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
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-103 against Redmine 7.0.3, on the permission scenario of PermissionCompatTest: the project
 * list, and for every visible project the subprojects, members by role and issue counts per tracker.
 */
class ProjectCompatTest {

	static String questions(String login) {
		String user = login.equals("(anonymous)") ? "User.anonymous" : "User.find_by_login(\"" + login + "\")";
		return """
				u = %s
				User.current = u
				with = Setting.display_subprojects_issues?
				puts "OUT:L " + Project.visible(u).where(status: 1).order(:lft).pluck(:id).join(",")
				puts "OUT:LC " + Project.visible(u).where(status: [1, 5]).order(:lft).pluck(:id).join(",")
				Project.visible(u).order(:id).each do |p|
				  subs = p.leaf? ? [] : p.children.visible(u).to_a
				  puts "OUT:S#{p.id} " + subs.map(&:id).join(",")
				  h = p.principals_by_role
				  puts "OUT:M#{p.id} " + h.keys.sort.map { |r| "#{r.id}:" + h[r].map(&:id).sort.join("/") }.join(",")
				  cond = p.project_condition(with)
				  open = Issue.visible(u).open.where(cond).group(:tracker_id).count
				  total = Issue.visible(u).where(cond).group(:tracker_id).count
				  puts "OUT:T#{p.id} " + p.rolled_up_trackers(with).visible(u).map { |t| "#{t.id}:#{open[t.id] || 0}/#{total[t.id] || 0}" }.join(",")
				end
				""".formatted(user);
	}

	private static String ids(List<Project> list) {
		return String.join(",", list.stream().map(p -> String.valueOf(p.id())).toList());
	}

	@Test
	void sameProjectsAsRedmine() {
		Compat compat = Compat.require();
		Compat.Pair p = compat.pair("projects");
		assertTrue(compat.runner.run(p.redmineDb(), PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
		List<String> differences = new ArrayList<>();
		int answers = 0;
		try (RedmineDatabase db = RedmineDatabase.open(compat.config(p.redmineDb(), false))) {
			ProjectRepository projects = new ProjectRepository(db.database());
			ProjectOverviewService overviews = new ProjectOverviewService(db.database(), new SettingsRepository(db.database()));
			for (String login : PermissionCompatTest.USERS) {
				Map<String, String> expected = new TreeMap<>();
				for (String line : compat.runner.run(p.redmineDb(), questions(login))) {
					int sp = line.indexOf(' ');
					expected.put(line.substring(0, sp), line.substring(sp + 1));
				}
				if (System.getenv("TTKT_COMPAT_DEBUG") != null) {
					expected.forEach((k, v) -> System.out.println("redmine> " + login + " " + k + " " + v));
				}
				AccessControl ac = login.equals("(anonymous)") ? AccessControl.anonymous(db.database())
						: AccessControl.forUser(db.database(), new UserRepository(db.database()).findByLogin(login).orElseThrow());
				Map<String, String> actual = new TreeMap<>();
				actual.put("L", ids(projects.visible(ac, false)));
				actual.put("LC", ids(projects.visible(ac, true)));
				for (Project pr : projects.visible(ac, true).stream().sorted(java.util.Comparator.comparingLong(Project::id)).toList()) {
					ProjectOverviewService.Overview o = overviews.overview(pr.identifier(), ac);
					actual.put("S" + pr.id(), ids(o.subprojects()));
					actual.put("M" + pr.id(), String.join(",", o.members().stream().map(rm -> rm.roleId() + ":" + String.join("/",
							rm.principals().stream().map(ProjectOverviewService.Principal::id).sorted().map(String::valueOf).toList())).toList()));
					actual.put("T" + pr.id(), String.join(",", o.issues().stream()
							.map(t -> t.tracker().id() + ":" + t.open() + "/" + t.total()).toList()));
				}
				answers += expected.size();
				for (String k : expected.keySet()) {
					if (!expected.get(k).equals(actual.get(k))) {
						differences.add(login + " " + k + "\n    redmine: " + expected.get(k) + "\n    tickets: " + actual.get(k));
					}
				}
				assertEquals(expected.keySet(), actual.keySet(), login);
			}
		}
		assertTrue(answers > 50, "answers: " + answers);
		assertEquals(List.of(), differences.subList(0, Math.min(20, differences.size())), differences.size() + " differences");
	}
}
