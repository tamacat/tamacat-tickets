/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.issue.IssueDetailService.Detail;
import org.tamacat.tickets.issue.IssueDetailService.IssueDetail;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/** The issue page on H2 (compared with Redmine in IssueDetailCompatTest). */
class IssueDetailServiceTest {

	private PooledDatabase pdb;
	private Database db;
	private IssueDetailService service;

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "detail");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		service = new IssueDetailService(db, new SettingsRepository(db));
		sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type, mail_notification,"
				+ " must_change_passwd, twofa_required) values (10, 'bob', '', 'Bob', 'B', ?, 1, '', 'User', '', ?, ?)", false, false, false);
		Object[][] projects = { { 1, true }, { 2, false } };
		for (Object[] p : projects) {
			sql("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members) values (?, ?, ?, ?, 1, ?, ?, ?)",
					p[0], "P" + p[0], "p" + p[0], p[1], (int) p[0] * 2 - 1, (int) p[0] * 2, false);
			sql("insert into enabled_modules (project_id, name) values (?, 'issue_tracking')", p[0]);
			sql("insert into projects_trackers (project_id, tracker_id) values (?, 1), (?, 2)", p[0], p[0]);
		}
		// 1 (root, lft 1..8) > 2 (2..5) > 3 (3..4); 1 > 4 in the private project (6..7); 5 alone, private project
		Object[][] issues = { { 1, 1, null, 1, 8, "2.5" }, { 2, 1, 1, 2, 5, "1" }, { 3, 1, 2, 3, 4, "0.25" }, { 4, 2, 1, 6, 7, "4" },
				{ 5, 2, null, 1, 2, null } };
		for (Object[] i : issues) {
			sql("insert into issues (id, tracker_id, project_id, subject, status_id, priority_id, author_id, lock_version, done_ratio,"
					+ " parent_id, root_id, lft, rgt, is_private, estimated_hours, description, created_on, updated_on)"
					+ " values (?, 1, ?, ?, 1, 2, 1, 0, 0, ?, ?, ?, ?, ?, ?, 'text', ?, ?)", i[0], i[1], "issue " + i[0],
					i[2] == null ? BindValue.ofNull(java.sql.Types.INTEGER) : i[2], (int) i[0] == 5 ? 5 : 1, i[3], i[4], false,
					i[5] == null ? BindValue.ofNull(java.sql.Types.NUMERIC) : new java.math.BigDecimal((String) i[5]), Instant.now(),
					Instant.now());
		}
		sql("insert into issue_relations (id, issue_from_id, issue_to_id, relation_type) values (1, 5, 1, 'blocks'), (2, 1, 2, 'relates')");
		// journals on 1: a status change, a private note by admin, a relation added with the private issue 5
		sql("insert into journals (id, journalized_id, journalized_type, user_id, notes, created_on, private_notes) values"
				+ " (1, 1, 'Issue', 1, '', ?, ?), (2, 1, 'Issue', 1, 'secret', ?, ?), (3, 1, 'Issue', 1, '', ?, ?)",
				Instant.parse("2026-01-01T00:00:00Z"), false, Instant.parse("2026-01-02T00:00:00Z"), true,
				Instant.parse("2026-01-03T00:00:00Z"), false);
		sql("insert into journal_details (journal_id, property, prop_key, old_value, `value`) values"
				+ " (1, 'attr', 'status_id', '1', '5'), (1, 'attr', 'estimated_hours', null, '1.5'), (1, 'attr', 'due_date', '2026-01-01', null),"
				+ " (3, 'relation', 'blocked', null, '5')");
		sql("insert into watchers (watchable_type, watchable_id, user_id) values ('Issue', 1, 10), ('Issue', 1, 1)");
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private UserAccount user(String login) {
		return new UserRepository(db).findByLogin(login).orElseThrow();
	}

	private IssueDetail detail(long id, String login) {
		UserAccount u = user(login);
		return service.detail(id, AccessControl.forUser(db, u), u);
	}

	@Test
	void notFoundAndForbidden() {
		UserAccount bob = user("bob");
		assertThrows(NotFoundException.class, () -> service.detail(99, AccessControl.forUser(db, bob), bob));
		assertThrows(ForbiddenException.class, () -> service.detail(5, AccessControl.forUser(db, bob), bob));
	}

	@Test
	void subtasksRelationsAndTotalsFollowVisibility() {
		IssueDetail admin = detail(1, "admin");
		assertEquals(List.of("2/0", "3/1", "4/0"), admin.children().stream().map(c -> c.issue().id() + "/" + c.level()).toList());
		assertEquals(List.of("2:relates:2", "1:blocked:5"), admin.relations().stream()
				.map(r -> r.id() + ":" + r.type() + ":" + r.other().id()).toList());
		assertEquals(0, new java.math.BigDecimal("7.75").compareTo(admin.totalEstimatedHours()));

		IssueDetail bob = detail(1, "bob");
		assertEquals(List.of("2/0", "3/1"), bob.children().stream().map(c -> c.issue().id() + "/" + c.level()).toList());
		assertEquals(List.of(2L), bob.relations().stream().map(r -> r.other().id()).toList());
		assertEquals(0, new java.math.BigDecimal("3.75").compareTo(bob.totalEstimatedHours()));
		assertEquals("text", bob.description());
	}

	@Test
	void historyHidesPrivateNotesAndInvisibleRelations() {
		IssueDetail admin = detail(1, "admin");
		assertEquals(List.of(1, 2, 3), admin.journals().stream().map(j -> j.indice()).toList());
		IssueDetail bob = detail(1, "bob");
		// the private note and the change about the private issue are not shown; indices stay
		assertEquals(List.of(1), bob.journals().stream().map(j -> j.indice()).toList());
		List<Detail> d = bob.journals().get(0).details();
		assertEquals(List.of("changed", "set", "deleted"), d.stream().map(Detail::mode).toList());
		assertEquals("field.status", d.get(0).labelKey());
		assertEquals("Closed", d.get(0).newValue().text());
		assertEquals("1:30", d.get(1).newValue().text()); // timespan_format "minutes" (Redmine's default)
		assertEquals("date", d.get(2).oldValue().type());
		assertNull(d.get(2).newValue());
		assertEquals("Blocked by", detail(1, "admin").journals().get(2).details().get(0).labelKey().equals("relation.blocked")
				? "Blocked by" : "?");
	}

	@Test
	void watchersNeedThePermission() {
		// Non member has no view_issue_watchers by default; sorted by first name ("Bob" before "Redmine")
		assertNull(detail(1, "bob").watchers());
		assertEquals(List.of(10L, 1L), detail(1, "admin").watchers().stream().map(IssueDetailService.Watcher::id).toList());
	}

	@Test
	void hours() {
		assertEquals("2:30", IssueDetailService.formatHours(2.5, true));
		assertEquals("0:15", IssueDetailService.formatHours(0.25, true));
		assertEquals("2.50", IssueDetailService.formatHours(2.5, false));
		assertEquals("-1:30", IssueDetailService.formatHours(-1.5, true));
	}
}
