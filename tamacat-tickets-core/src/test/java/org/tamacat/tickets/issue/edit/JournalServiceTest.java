/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.edit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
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
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/** Editing notes on H2 (compared with Redmine in JournalEditCompatTest). */
class JournalServiceTest {

	private PooledDatabase pdb;
	private Database db;
	private JournalService service;

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "journal");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		service = new JournalService(db, Clock.fixed(Instant.parse("2026-11-28T10:00:00Z"), ZoneOffset.UTC));
		sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type, mail_notification,"
				+ " must_change_passwd, twofa_required) values (10, 'bob', '', 'Bob', 'B', ?, 1, '', 'User', '', ?, ?)", false, false, false);
		sql("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members) values (1, 'P', 'p', ?, 1, 1, 2, ?)",
				true, false);
		sql("insert into enabled_modules (project_id, name) values (1, 'issue_tracking')");
		sql("insert into issues (id, tracker_id, project_id, subject, status_id, priority_id, author_id, lock_version, done_ratio, root_id,"
				+ " lft, rgt, is_private) values (1, 1, 1, 's', 1, 2, 1, 0, 0, 1, 1, 2, ?)", false);
		sql("insert into journals (id, journalized_id, journalized_type, user_id, notes, created_on, private_notes) values"
				+ " (1, 1, 'Issue', 1, 'by admin', ?, ?), (2, 1, 'Issue', 1, 'private', ?, ?)", Instant.now(), false, Instant.now(), true);
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private UserAccount user(String login) {
		return new UserRepository(db).findByLogin(login).orElseThrow();
	}

	@Test
	void editsAndPermissions() {
		service.update(1, user("admin"), "changed", null);
		assertEquals("changed|1", db.queryOne(PreparedSql.of("select notes, updated_by_id from journals where id = 1"),
				r -> r.getString(1) + "|" + r.getLong(2)).orElseThrow());
		// Non member: may see the public note, may not edit it; the private note is not visible
		assertThrows(ForbiddenException.class, () -> service.update(1, user("bob"), "x", null));
		assertThrows(NotFoundException.class, () -> service.update(2, user("bob"), "x", null));
		assertThrows(NotFoundException.class, () -> service.update(99, user("admin"), "x", null));
		service.update(2, user("admin"), null, false);
		assertEquals(false, db.queryOne(PreparedSql.of("select private_notes from journals where id = 2"), r -> r.getBoolean("private_notes"))
				.orElseThrow());
	}
}
