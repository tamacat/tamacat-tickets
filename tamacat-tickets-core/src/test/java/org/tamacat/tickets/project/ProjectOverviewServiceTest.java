/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.project;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserRepository;

/** The project overview on H2 (compared with Redmine in ProjectCompatTest). */
class ProjectOverviewServiceTest {

	private PooledDatabase pdb;
	private Database db;
	private ProjectOverviewService service;

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "overview");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		service = new ProjectOverviewService(db, new SettingsRepository(db));
		sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type, mail_notification,"
				+ " must_change_passwd, twofa_required) values (10, 'bob', '', 'Bob', 'B', ?, 1, '', 'User', '', ?, ?)", false, false, false);
		// 1 public root (lft 1..6) > 2 public child (2..3), 3 private child (4..5); 4 private root
		Object[][] projects = { { 1, null, 1, 6, true }, { 2, 1, 2, 3, true }, { 3, 1, 4, 5, false }, { 4, null, 7, 8, false } };
		for (Object[] p : projects) {
			sql("insert into projects (id, name, identifier, is_public, status, parent_id, lft, rgt, inherit_members)"
					+ " values (?, ?, ?, ?, 1, ?, ?, ?, ?)", p[0], "Project " + p[0], "p" + p[0], p[4],
					p[1] == null ? org.tamacat.dao.BindValue.ofNull(java.sql.Types.INTEGER) : p[1], p[2], p[3], false);
			sql("insert into enabled_modules (project_id, name) values (?, 'issue_tracking')", p[0]);
			sql("insert into projects_trackers (project_id, tracker_id) values (?, 1), (?, 2)", p[0], p[0]);
		}
		// bob is Developer (4) in project 1; admin is Manager (3) there
		sql("insert into members (id, user_id, project_id, created_on, mail_notification) values (1, 10, 1, ?, ?), (2, 1, 1, ?, ?)",
				java.time.Instant.now(), false, java.time.Instant.now(), false);
		sql("insert into member_roles (member_id, role_id) values (1, 4), (2, 3)");
		// issues: project 1: bug open, bug closed (status 5); project 2: feature open; project 3 (private): bug open
		Object[][] issues = { { 1, 1, 1, 1 }, { 2, 1, 1, 5 }, { 3, 2, 2, 1 }, { 4, 3, 1, 1 } };
		for (Object[] i : issues) {
			sql("insert into issues (id, tracker_id, project_id, subject, status_id, priority_id, author_id, lock_version, done_ratio,"
					+ " root_id, lft, rgt, is_private) values (?, ?, ?, 's', ?, 2, 1, 0, 0, ?, 1, 2, ?)", i[0], i[2], i[1], i[3], i[0], false);
		}
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private AccessControl bob() {
		return AccessControl.forUser(db, new UserRepository(db).findByLogin("bob").orElseThrow());
	}

	@Test
	void overviewForAMember() {
		ProjectOverviewService.Overview o = service.overview("p1", bob());
		assertEquals(List.of(2L), o.subprojects().stream().map(Project::id).toList(), "the private child is not visible");
		assertEquals(List.of("Manager:Redmine Admin", "Developer:Bob B"), o.members().stream()
				.map(m -> m.roleName() + ":" + m.principals().get(0).name()).toList());
		// with subprojects (default): bugs 2 (1 open) in project 1; the feature of project 2; not project 3's issue
		assertEquals(List.of("Bug 1/2", "Feature 1/1"), o.issues().stream()
				.map(c -> c.tracker().name() + " " + c.open() + "/" + c.total()).toList());

		sql("insert into settings (name, `value`, updated_on) values ('display_subprojects_issues', '0', ?)", java.time.Instant.now());
		assertEquals(List.of("Bug 1/2", "Feature 0/0"), service.overview("1", bob()).issues().stream()
				.map(c -> c.tracker().name() + " " + c.open() + "/" + c.total()).toList(), "by id; without subprojects");
	}

	@Test
	void listAndAccess() {
		ProjectRepository repo = new ProjectRepository(db);
		List<Project> list = repo.visible(bob(), false);
		assertEquals(List.of(1L, 2L), list.stream().map(Project::id).toList());
		assertThrows(ForbiddenException.class, () -> service.overview("p4", bob()));
		assertThrows(NotFoundException.class, () -> service.overview("nope", bob()));
		assertEquals(List.of("p1"), repo.ancestors(repo.find("p2").orElseThrow()).stream().map(Project::identifier).toList());
	}
}
