/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.edit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/** Creating and updating issues on H2 (compared with Redmine in IssueEditCompatTest). */
class IssueEditServiceTest {

	private PooledDatabase pdb;
	private Database db;
	private IssueEditService service;

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "edit");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		service = new IssueEditService(db, new SettingsRepository(db), Clock.fixed(Instant.parse("2026-11-28T10:00:00Z"), ZoneOffset.UTC));
		sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type, mail_notification,"
				+ " must_change_passwd, twofa_required) values (10, 'bob', '', 'Bob', 'B', ?, 1, '', 'User', '', ?, ?)", false, false, false);
		sql("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members) values (1, 'P', 'p', ?, 1, 1, 2, ?)",
				true, false);
		sql("insert into enabled_modules (project_id, name) values (1, 'issue_tracking')");
		sql("insert into projects_trackers (project_id, tracker_id) values (1, 1), (1, 2)");
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private UserAccount user(String login) {
		return new UserRepository(db).findByLogin(login).orElseThrow();
	}

	private static Map<String, Object> attrs(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	private <T> T one(String sql, Object... args) {
		@SuppressWarnings("unchecked")
		T v = (T) db.queryOne(PreparedSql.of(sql, args), r -> r.resultSet().getObject(1)).orElse(null);
		return v;
	}

	@Test
	void createThenUpdateWithAJournal() {
		UserAccount admin = user("admin");
		IssueEditService.Saved s = service.create(admin, attrs("project_id", "p", "tracker_id", "1", "subject", "First",
				"description", "a\nb", "estimated_hours", "1:30", "start_date", "2026-12-01"));
		assertEquals(1, s.lockVersion()); // add_as_root increments it
		assertEquals("a\r\nb", one("select description from issues where id = ?", s.issueId()));
		assertEquals(1L, ((Number) one("select root_id from issues where id = ?", s.issueId())).longValue());

		IssueEditService.Saved u = service.update(s.issueId(), admin, attrs("subject", "Renamed", "notes", "changed",
				"lock_version", "1"));
		assertEquals(2, u.lockVersion());
		assertEquals("changed", one("select notes from journals where id = ?", u.journalId()));
		assertEquals(List.of("subject:First>Renamed"), db.queryList(PreparedSql.of("select prop_key, old_value, `value` from journal_details"
				+ " where journal_id = ?", u.journalId()), r -> r.getString(1) + ":" + r.getString(2) + ">" + r.getString(3)));

		assertThrows(ConflictException.class, () -> service.update(s.issueId(), admin, attrs("subject", "x", "lock_version", "1")));
		// nothing to save: no journal
		assertEquals(null, service.update(s.issueId(), admin, attrs()).journalId());
	}

	@Test
	void validation() {
		ValidationException e = assertThrows(ValidationException.class, () -> service.create(user("admin"),
				attrs("project_id", "p", "subject", "", "start_date", "2026-12-10", "due_date", "2026-12-01", "estimated_hours", "abc")));
		assertEquals(List.of("due_date", "estimated_hours", "subject"), e.fieldErrors().keySet().stream().sorted().toList());
	}

	@Test
	void subtasksUpdateTheParent() {
		UserAccount admin = user("admin");
		long parent = service.create(admin, attrs("project_id", "p", "tracker_id", "1", "subject", "parent")).issueId();
		long child = service.create(admin, attrs("project_id", "p", "tracker_id", "1", "subject", "child",
				"parent_issue_id", String.valueOf(parent), "start_date", "2026-12-01", "due_date", "2026-12-05", "done_ratio", "40"))
				.issueId();
		assertEquals("1,4", one("select concat(lft, ',', rgt) from issues where id = ?", parent));
		assertEquals("2,3", one("select concat(lft, ',', rgt) from issues where id = ?", child));
		assertEquals(40, ((Number) one("select done_ratio from issues where id = ?", parent)).intValue());
		assertEquals("2026-12-05", db.queryOne(PreparedSql.of("select due_date from issues where id = ?", parent),
				r -> r.getLocalDate(1).toString()).orElseThrow());
		assertEquals("child_id", one("select d.prop_key from journal_details d join journals j on j.id = d.journal_id"
				+ " where j.journalized_id = ?", parent));
		// detaching
		service.update(child, admin, attrs("parent_issue_id", ""));
		assertEquals("1,2", one("select concat(lft, ',', rgt) from issues where id = ?", child));
		assertEquals(child, ((Number) one("select root_id from issues where id = ?", child)).longValue());
	}

	@Test
	void nonMembersCannotEdit() {
		long id = service.create(user("admin"), attrs("project_id", "p", "tracker_id", "1", "subject", "x")).issueId();
		// Non member (built-in) may view and add notes by default, not edit
		UserAccount bob = user("bob");
		IssueEditService.Form form = service.form(bob, id, Map.of());
		assertTrue(form.safe().contains("notes") || form.safe().isEmpty());
		assertTrue(!form.safe().contains("subject"));
		service.update(id, bob, attrs("subject", "ignored", "notes", "a note"));
		assertEquals("x", one("select subject from issues where id = ?", id));
		sql("delete from roles where builtin = 1");
		assertThrows(ForbiddenException.class, () -> service.update(id, user("bob"), attrs("notes", "n")));
	}

	@Test
	void hours() {
		assertEquals(2.5, IssueEditService.toHours("2:30"));
		assertEquals(2.5, IssueEditService.toHours("2h30"));
		assertEquals(0.5, IssueEditService.toHours("30m"));
		assertEquals(1.5, IssueEditService.toHours("1,5"));
		assertEquals(null, IssueEditService.toHours("abc"));
	}
}
