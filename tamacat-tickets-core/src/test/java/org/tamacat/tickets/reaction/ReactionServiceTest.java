/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.reaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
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
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/** Reactions on H2 (T-501). */
class ReactionServiceTest {

	private PooledDatabase pdb;
	private Database db;
	private ReactionService service;

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	private void user(long id, String login, String first, int status) {
		sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type, mail_notification,"
				+ " must_change_passwd, twofa_required) values (?, ?, '', ?, 'X', ?, ?, '', 'User', '', ?, ?)", id, login, first, false, status,
				false, false);
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "reaction");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		service = new ReactionService(db, new SettingsRepository(db), Clock.fixed(Instant.parse("2026-12-11T10:00:00Z"), ZoneOffset.UTC));
		user(10, "bob", "Bob", 1);
		user(11, "carol", "Carol", 3); // locked
		user(12, "dave", "Dave", 1);
		// a public active project and a closed one
		sql("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members) values (1, 'P', 'p', ?, 1, 1, 2, ?),"
				+ " (2, 'Q', 'q', ?, 5, 3, 4, ?)", true, false, true, false);
		sql("insert into enabled_modules (project_id, name) values (1, 'issue_tracking'), (2, 'issue_tracking')");
		sql("insert into issues (id, tracker_id, project_id, subject, status_id, priority_id, author_id, lock_version, done_ratio, root_id,"
				+ " lft, rgt, is_private) values (1, 1, 1, 's', 1, 2, 1, 0, 0, 1, 1, 2, ?), (2, 1, 2, 't', 1, 2, 1, 0, 0, 2, 1, 2, ?)", false,
				false);
		// Redmine's default data: Non member sees only members of visible projects; "all" here unless a test says otherwise
		sql("update roles set users_visibility = 'all' where builtin = 1");
		sql("insert into journals (id, journalized_id, journalized_type, user_id, notes, created_on, private_notes) values"
				+ " (1, 1, 'Issue', 1, 'public', ?, ?), (2, 1, 'Issue', 1, 'private', ?, ?)", Instant.now(), false, Instant.now(), true);
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private UserAccount u(String login) {
		return new UserRepository(db).findByLogin(login).orElseThrow();
	}

	private AccessControl access(UserAccount user) {
		return AccessControl.forUser(db, user);
	}

	private Long count(String type, long id) {
		return db.queryOne(PreparedSql.of("select count(*) from reactions where reactable_type = ? and reactable_id = ?", type, id),
				r -> r.getLong(1)).orElseThrow();
	}

	@Test
	void reactAndTakeBack() {
		UserAccount bob = u("bob");
		ReactionService.Detail d = service.react(access(bob), bob, "Issue", 1);
		assertEquals(1, d.count());
		assertEquals(List.of("Bob X"), d.names());
		assertNotNull(d.ownReactionId());
		// find_or_create: once per user
		assertEquals(1, service.react(access(bob), bob, "Issue", 1).count());
		assertEquals(1L, count("Issue", 1));
		UserAccount admin = u("admin");
		d = service.react(access(admin), admin, "Issue", 1);
		assertEquals(2, d.count());
		assertEquals("Redmine Admin", d.names().get(0), "newest first");
		// another user's reaction is not removed
		assertEquals(2, service.unreact(access(bob), bob, "Issue", 1, d.ownReactionId()).count());
		d = service.unreact(access(admin), admin, "Issue", 1, d.ownReactionId());
		assertEquals(1, d.count());
		assertNull(d.ownReactionId());
		assertEquals(1, service.react(access(bob), bob, "Journal", 1).count());
	}

	@Test
	void visibilityAndProjectState() {
		UserAccount bob = u("bob");
		// a private note of another user without view_private_notes
		assertThrows(ForbiddenException.class, () -> service.react(access(bob), bob, "Journal", 2));
		assertFalse(service.editable(access(bob), bob, "Journal", 2));
		UserAccount admin = u("admin");
		assertEquals(1, service.react(access(admin), admin, "Journal", 2).count());
		// a closed project: visible, not editable
		assertThrows(ForbiddenException.class, () -> service.react(access(bob), bob, "Issue", 2));
		assertFalse(service.editable(access(bob), bob, "Issue", 2));
		assertTrue(service.editable(access(bob), bob, "Issue", 1));
		assertThrows(NotFoundException.class, () -> service.react(access(bob), bob, "Issue", 99));
		assertThrows(NotFoundException.class, () -> service.react(access(bob), bob, "News", 1));
		// private issue of another user
		sql("update issues set is_private = ? where id = 1", true);
		assertThrows(ForbiddenException.class, () -> service.react(access(bob), bob, "Issue", 1));
		assertThrows(ForbiddenException.class, () -> service.react(null, null, "Issue", 1));
	}

	@Test
	void offWithTheSetting() {
		sql("insert into settings (name, `value`, updated_on) values ('reactions_enabled', '0', ?)", Instant.now());
		UserAccount bob = u("bob");
		assertFalse(service.enabled());
		assertThrows(ForbiddenException.class, () -> service.react(access(bob), bob, "Issue", 1));
		assertEquals(Map.of(), service.details(access(bob), bob, "Issue", List.of(1L)));
	}

	@Test
	void onlyVisibleUsersAreCounted() {
		sql("insert into reactions (reactable_type, reactable_id, user_id, created_at, updated_at) values ('Issue', 1, 11, ?, ?),"
				+ " ('Issue', 1, 12, ?, ?)", Instant.now(), Instant.now(), Instant.now(), Instant.now());
		UserAccount bob = u("bob");
		// a locked user is not visible (Principal.visible: active); administrators see everyone
		assertEquals(List.of("Dave X"), service.detail(access(bob), bob, "Issue", 1).names());
		assertEquals(2, service.detail(access(u("admin")), u("admin"), "Issue", 1).count());
		// users_visibility "members of visible projects": dave is a member of no project
		sql("update roles set users_visibility = 'members_of_visible_projects' where builtin = 1");
		assertEquals(0, service.detail(access(bob), bob, "Issue", 1).count());
		sql("insert into members (id, user_id, project_id, created_on, mail_notification) values (1, 12, 1, ?, ?)", Instant.now(), false);
		assertEquals(1, service.detail(access(bob), bob, "Issue", 1).count());
	}
}
