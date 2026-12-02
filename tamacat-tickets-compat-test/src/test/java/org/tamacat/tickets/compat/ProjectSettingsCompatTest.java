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
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.ProjectSettingsService;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-208 project settings against Redmine 7.0.3: the project's attributes (name and the nested set,
 * public, parent with its allowed parents, member inheritance, custom fields, modules, trackers,
 * issue custom fields, defaults), the versions issues lose when a project moves, and the members
 * (roles the user manages, groups, roles inherited by subprojects, removal).
 */
class ProjectSettingsCompatTest {

	static final String SETUP = """
			User.current = User.find(1)
			admin = User.find(1)
			manager, developer, reporter = Role.where(builtin: 0).order(:id).first(3)
			pub = Project.find_by_identifier("pub")
			sub = Project.new(name: "sub", identifier: "sub", is_public: true, inherit_members: true, enabled_module_names: ["issue_tracking"], tracker_ids: Tracker.pluck(:id)); sub.save!; sub.set_parent!(pub)
			sub2 = Project.new(name: "sub2", identifier: "sub2", is_public: true, enabled_module_names: ["issue_tracking"], tracker_ids: Tracker.pluck(:id)); sub2.save!; sub2.set_parent!(pub)
			lim = Role.new(name: "MemberAdmin", permissions: [:manage_members, :edit_project, :view_issues, :view_project], all_roles_managed: false); lim.managed_role_ids = [developer.id]; lim.save!
			Member.create!(project: pub, principal: User.find_by_login("bob"), role_ids: [lim.id])
			eve = User.new(firstname: "eve", lastname: "Test", mail: "eve@example.com"); eve.login = "eve"; eve.password = "Password123!"; eve.save!
			v = Version.create!(project: pub, name: "shared-tree", sharing: "tree")
			sub2.reload
			Issue.create!(project: sub2, tracker: sub2.trackers.first, subject: "uses the tree version", author: admin, priority: IssuePriority.default || IssuePriority.first, fixed_version: v)
			ProjectCustomField.create!(name: "Code", field_format: "string")
			ProjectCustomField.create!(name: "Kind", field_format: "list", possible_values: ["A", "B"])
			IssueCustomField.create!(name: "Opt", field_format: "string", is_for_all: false, tracker_ids: Tracker.pluck(:id))
			puts "OUT:ok #{v.id}"
			""";

	static final String HELPERS = """
			def tt_user(login) = (User.current = login ? User.find_by_login(login) : User.anonymous)
			def tt_errors(o) = "errors " + o.errors.attribute_names.map(&:to_s).uniq.sort.join(",")
			def tt_update(login, ident, params)
			  u = tt_user(login); p = Project.find_by_identifier(ident)
			  return "forbidden" unless u.allowed_to?(:edit_project, p)
			  p.safe_attributes = params
			  p.save ? "saved" : tt_errors(p)
			end
			def tt_add(login, ident, user_ids, role_ids)
			  u = tt_user(login); p = Project.find_by_identifier(ident)
			  return "forbidden" unless u.allowed_to?(:manage_members, p)
			  members = []
			  user_ids = Array.wrap(user_ids); user_ids << nil if user_ids.empty?
			  user_ids.each { |uid| m = Member.new(project: p, user_id: uid); m.set_editable_role_ids(role_ids); members << m }
			  p.members << members
			  "ok " + members.map { |m| m.persisted? ? "1" : "0" }.join
			end
			def tt_mupdate(login, member_id, role_ids)
			  u = tt_user(login); m = Member.find_by(id: member_id)
			  return "notfound" unless m
			  return "forbidden" unless u.allowed_to?(:manage_members, m.project)
			  m.set_editable_role_ids(role_ids); m.save; "ok"
			end
			def tt_mdestroy(login, member_id)
			  u = tt_user(login); m = Member.find_by(id: member_id)
			  return "notfound" unless m
			  return "forbidden" unless u.allowed_to?(:manage_members, m.project)
			  return "forbidden" unless m.deletable?
			  m.destroy; "ok"
			end
			""";

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private interface Op {
		String run(RedmineDatabase db, ProjectSettingsService s, UserAccount user);
	}

	private void step(String name, String login, String ruby, Op ours) {
		Compat.Run byRedmine = compat.redmineWithOutput(pair, HELPERS + "puts \"OUT:\" + (" + ruby + ").to_s\n");
		String redmineOut = byRedmine.out().isEmpty() ? "(nothing)" : byRedmine.out().get(byRedmine.out().size() - 1);
		String[] result = new String[1];
		List<String> byTickets = compat.tickets(pair, db -> {
			UserAccount u = login == null ? null : new UserRepository(db.database()).findByLogin(login).orElseThrow();
			ProjectSettingsService s = new ProjectSettingsService(db.database(), new SettingsRepository(db.database()), Clock.systemUTC());
			try {
				result[0] = ours.run(db, s, u);
			} catch (ValidationException e) {
				// Redmine names a custom field error after the field
				result[0] = "errors " + String.join(",", new TreeSet<>(e.fieldErrors().keySet().stream()
						.map(k -> k.startsWith("custom_field_values.") ? db.database().queryOne(PreparedSql.of(
								"select name from custom_fields where id = ?", Long.parseLong(k.substring(20))), r -> r.getString(1)).orElse(k)
								: k).toList()));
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

	private void update(String name, String login, String project, Map<String, Object> params) {
		step(name, login, "tt_update(" + rb(login) + ", " + rb(project) + ", " + rb(params) + ")", (db, s, u) -> {
			s.update(projectId(db, project), u, new LinkedHashMap<>(params));
			return "saved";
		});
	}

	private void add(String name, String login, String project, List<String> users, List<String> roles) {
		step(name, login, "tt_add(" + rb(login) + ", " + rb(project) + ", " + rb(users) + ", " + rb(roles) + ")", (db, s, u) -> {
			long pid = projectId(db, project);
			if (!AccessControl.forUser(db.database(), u).allowedTo("manage_members", pid)) {
				return "forbidden";
			}
			return "ok " + s.addMembers(pid, u, users, roles).stream().map(x -> x == null ? "0" : "1").collect(Collectors.joining());
		});
	}

	private void updateMember(String name, String login, String memberId, List<String> roles) {
		step(name, login, "tt_mupdate(" + rb(login) + ", " + memberId + ", " + rb(roles) + ")", (db, s, u) -> {
			s.updateMember(Long.parseLong(memberId), u, roles);
			return "ok";
		});
	}

	private void destroyMember(String name, String login, String memberId) {
		step(name, login, "tt_mdestroy(" + rb(login) + ", " + memberId + ")", (db, s, u) -> {
			s.removeMember(Long.parseLong(memberId), u);
			return "ok";
		});
	}

	private static long projectId(RedmineDatabase db, String identifier) {
		return db.database().queryOne(PreparedSql.of("select id from projects where identifier = ?", identifier), r -> r.getLong(1))
				.orElseThrow(() -> new NotFoundException(identifier));
	}

	private String query(String sql, Object... args) {
		String[] out = new String[1];
		compat.tickets(pair, db -> out[0] = db.database().queryList(PreparedSql.of(sql, args), r -> r.getString(1)).stream().findFirst()
				.orElse("0"));
		return out[0];
	}

	private String memberId(String project, String principal) {
		return query("select m.id from members m join projects p on p.id = m.project_id join users u on u.id = m.user_id"
				+ " where p.identifier = ? and (u.login = ? or u.lastname = ?)", project, principal, principal);
	}

	private String roleId(String name) {
		return query("select id from roles where name = ?", name);
	}

	@Test
	void sameProjectSettingsAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("settings");
		String out = null;
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			compat.runner.run(db, "Setting.notified_events = []\nputs 'OUT:ok'");
			out = compat.runner.run(db, SETUP).get(0);
		}
		assertTrue(out.startsWith("ok"), out);
		String version = out.split(" ")[1];
		String manager = query("select id from roles where builtin = 0 order by id");
		String developer = query("select id from roles where builtin = 0 and id > ? order by id", Long.parseLong(manager));
		String reporter = query("select id from roles where builtin = 0 and id > ? order by id", Long.parseLong(developer));
		String code = query("select id from custom_fields where name = 'Code'");
		String kind = query("select id from custom_fields where name = 'Kind'");
		String opt = query("select id from custom_fields where name = 'Opt'");
		String firstTracker = query("select min(id) from trackers");
		String carol = query("select id from users where login = 'carol'");
		String alice = query("select id from users where login = 'alice'");
		String eve = query("select id from users where login = 'eve'");
		String dave = query("select id from users where login = 'dave'");
		String bob = query("select id from users where login = 'bob'");
		String group = query("select id from users where lastname = 'G1'");

		// the project
		update("rename (moves among the roots)", "carol", "pub", attrs("name", "Pub renamed", "description", "desc", "homepage", "http://example.com"));
		update("blank name", "carol", "pub", attrs("name", "", "homepage", "h".repeat(256)));
		update("without edit_project", "dave", "pub", attrs("name", "x"));
		update("private", "carol", "pub", attrs("is_public", "0"));
		update("modules", "carol", "pub", attrs("enabled_module_names", List.of("issue_tracking", "time_tracking", "wiki", "")));
		update("enable the wiki (creates it)", "admin", "sub", attrs("enabled_module_names", List.of("issue_tracking", "wiki", "")));
		update("trackers and issue custom fields", "carol", "pub", attrs("tracker_ids", List.of(firstTracker, ""), "issue_custom_field_ids",
				List.of(opt, "")));
		update("defaults", "carol", "pub", attrs("default_version_id", version, "default_assigned_to_id", carol, "default_issue_query_id", ""));
		update("custom field not in the list", "carol", "pub", attrs("custom_field_values", attrs(code, "X1", kind, "C")));
		update("custom fields", "carol", "pub", attrs("custom_field_values", attrs(code, "X1", kind, "A")));
		update("parent not allowed", "carol", "sub2", attrs("parent_id", projectId0("priv")));
		update("parent: a subproject of itself", "admin", "pub", attrs("parent_id", projectId0("sub")));
		update("make a root project (the version is lost)", "carol", "sub2", attrs("parent_id", ""));
		update("move under priv, inheriting members", "admin", "sub2", attrs("parent_id", projectId0("priv"), "inherit_members", "1"));
		update("stop inheriting members", "admin", "child", attrs("inherit_members", "0"));
		update("inherit members again", "admin", "child", attrs("inherit_members", "1"));

		// members
		add("a user and a group", "carol", "pub", List.of(alice, group), List.of(developer, reporter));
		add("already a member", "carol", "pub", List.of(dave), List.of(developer));
		add("no role", "carol", "pub", List.of(eve), List.of());
		add("nobody", "carol", "pub", List.of(), List.of(developer));
		add("roles the user does not manage", "bob", "pub", List.of(eve), List.of(manager, developer));
		add("without manage_members", "dave", "pub", List.of(eve), List.of(developer));
		updateMember("keep the roles not managed, and inherited", "bob", memberId("pub", "alice"), List.of());
		updateMember("change roles", "carol", memberId("pub", "alice"), List.of(manager, reporter));
		updateMember("no role left: the member is deleted", "carol", memberId("pub", "eve"), List.of());
		updateMember("without manage_members", "dave", memberId("pub", "alice"), List.of(developer));
		updateMember("no such member", "carol", "99999", List.of(developer));
		destroyMember("a member with inherited roles", "carol", memberId("sub", "alice"));
		destroyMember("roles not managed", "bob", memberId("pub", "carol"));
		destroyMember("a group (and what its users inherited)", "carol", memberId("pub", "G1"));
		destroyMember("a user", "carol", memberId("pub", "alice"));
		destroyMember("no such member", "carol", "99999");
		assertTrue(!bob.isEmpty() && !reporter.isEmpty());

		assertEquals(List.of(), differences, differences.size() + " differences");
	}

	private String projectId0(String identifier) {
		return query("select id from projects where identifier = ?", identifier);
	}
}
