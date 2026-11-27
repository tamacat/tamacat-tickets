/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.permission;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * The main rules on H2 (the full comparison with Redmine is PermissionCompatTest in
 * tamacat-tickets-compat-test). Default data: roles 1 Non member, 2 Anonymous, 3 Manager,
 * 4 Developer, 5 Reporter; trackers 1-3.
 */
class AccessControlTest {

	private PooledDatabase pdb;
	private Database db;

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "perm");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		// users 10 alice, 11 bob (no membership); group 12 with alice
		for (Object[] u : new Object[][] { { 10, "alice", "User" }, { 11, "bob", "User" }, { 12, "", "Group" } }) {
			sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type,"
					+ " mail_notification, must_change_passwd, twofa_required) values (?, ?, '', '', ?, ?, 1, '', ?, '', ?, ?)",
					u[0], u[1], u[1], false, u[2], false, false);
		}
		sql("insert into groups_users (group_id, user_id) values (12, 10)");
		// projects: 1 public, 2 private, 3 public closed, 4 public archived, 5 public without issue tracking
		Object[][] projects = { { 1, 1, true }, { 2, 1, false }, { 3, 5, true }, { 4, 9, true }, { 5, 1, true } };
		for (Object[] p : projects) {
			sql("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members, default_version_id)"
					+ " values (?, ?, ?, ?, ?, 1, 2, ?, null)", p[0], "p" + p[0], "p" + p[0], p[2], p[1], false);
			for (String m : List.of("issue_tracking", "wiki")) {
				if (!(p[0].equals(5) && m.equals("issue_tracking"))) {
					sql("insert into enabled_modules (project_id, name) values (?, ?)", p[0], m);
				}
			}
		}
		// alice: Developer in private project 2, Reporter in archived 4
		member(1, 10, 2, 4);
		member(2, 10, 4, 5);
		// issues in project 1: 1 public by admin, 2 private by admin, 3 private assigned to the group, 4 public tracker 2
		Object[][] issues = { { 1, 1, false, 1, null }, { 2, 1, true, 1, null }, { 3, 1, true, 1, 12 }, { 4, 1, false, 2, null },
				{ 5, 2, false, 1, null }, { 6, 2, true, 1, null } };
		for (Object[] i : issues) {
			sql("insert into issues (id, tracker_id, project_id, subject, status_id, assigned_to_id, priority_id, author_id,"
					+ " lock_version, done_ratio, root_id, lft, rgt, is_private) values (?, ?, ?, 's', 1, ?, 2, 1, 0, 0, ?, 1, 2, ?)",
					i[0], i[3], i[1], i[4] == null ? org.tamacat.dao.BindValue.ofNull(java.sql.Types.INTEGER) : i[4], i[0], i[2]);
		}
	}

	private void member(long id, long user, long project, long role) {
		sql("insert into members (id, user_id, project_id, created_on, mail_notification) values (?, ?, ?, ?, ?)", id, user, project,
				java.time.Instant.now(), false);
		sql("insert into member_roles (member_id, role_id) values (?, ?)", id, role);
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private AccessControl as(String login) {
		UserAccount u = new UserRepository(db).findByLogin(login).orElseThrow();
		return AccessControl.forUser(db, u);
	}

	@Test
	void projectRules() {
		AccessControl bob = as("bob");
		assertTrue(bob.allowedTo("view_issues", 1), "Non member role on a public project");
		assertTrue(bob.allowedTo("view_project", 1), "public permission");
		assertFalse(bob.allowedTo("view_issues", 2), "private project, not a member");
		assertFalse(bob.allowedTo("add_issues", 3), "closed project: no write permission");
		assertTrue(bob.allowedTo("view_issues", 3), "closed project: read permission");
		assertFalse(bob.allowedTo("view_issues", 4), "archived project");
		assertFalse(bob.allowedTo("view_issues", 5), "module disabled");
		assertFalse(bob.allowedTo("no_such_permission", 1));

		AccessControl alice = as("alice");
		assertTrue(alice.allowedTo("edit_issues", 2), "Developer in project 2");
		assertFalse(alice.allowedTo("view_issues", 4), "archived: membership does not count");

		AccessControl admin = as("admin");
		assertTrue(admin.allowedTo("delete_project", 2));
		assertFalse(admin.allowedTo("view_issues", 4), "archived even for admins");
		assertFalse(admin.allowedTo("view_issues", 5), "disabled module even for admins");

		assertEquals(List.of(1L, 3L), bob.allowedProjectIds("view_issues"));
		assertEquals(List.of(1L, 2L, 3L), alice.allowedProjectIds("view_issues"));
		assertEquals(List.of(2L), alice.allowedProjectIds("edit_issues"), "Non member cannot edit issues in project 1");
	}

	@Test
	void issueVisibility() {
		assertEquals(List.of(1L, 4L), as("bob").visibleIssueIds(), "Non member (default): not the private ones");
		assertEquals(List.of(1L, 3L, 4L, 5L), as("alice").visibleIssueIds(),
				"private issue 3 is assigned to her group; Developer (default) does not see others' private issue 6");
		assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L), as("admin").visibleIssueIds());
		assertEquals(List.of(1L, 4L), AccessControl.anonymous(db).visibleIssueIds());

		// Non member limited to "own" issues, and to tracker 2 for viewing
		sql("update roles set issues_visibility = 'own' where builtin = 1");
		assertEquals(List.of(), as("bob").visibleIssueIds());
		sql("update roles set issues_visibility = 'all', settings = ? where builtin = 1",
				"---\npermissions_all_trackers:\n  view_issues: '0'\npermissions_tracker_ids:\n  view_issues:\n  - '2'\n");
		assertEquals(List.of(4L), as("bob").visibleIssueIds());
	}

	@Test
	void nonMemberGroupRolesReplaceTheBuiltInRole() {
		// the "Non member users" group (id 3) gets Reporter in project 1; Reporter cannot edit issues
		sql("update roles set permissions = ? where builtin = 1", "---\n- :view_issues\n- :edit_issues\n");
		assertTrue(as("bob").allowedTo("edit_issues", 1));
		member(3, 3, 1, 5);
		assertFalse(as("bob").allowedTo("edit_issues", 1));
		assertTrue(as("bob").allowedTo("view_issues", 1));
	}

	@Test
	void readsRolesLikeRedmine() {
		Role r = RoleRepository.map(9, "x", 0, "--- \n- :view_issues\n- :add_issues\n", "own", null, null,
				"--- !ruby/hash:ActiveSupport::HashWithIndifferentAccess\npermissions_all_trackers:\n  view_issues: '0'\n"
						+ "permissions_tracker_ids:\n  view_issues:\n  - '1'\n  - ''\n");
		assertEquals(Set.of("view_issues", "add_issues"), r.permissions());
		assertFalse(r.permissionsAllTrackers("view_issues"));
		assertEquals(List.of(1L), r.permissionsTrackerIds("view_issues"));
		assertTrue(r.allowedTo("view_project"), "public permission");
		assertEquals("view_project", PermissionCatalog.get().all().iterator().next().name(), "Redmine's order");
	}
}
