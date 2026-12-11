/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.news;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/** News and their comments on H2 (T-601). */
class NewsServiceTest {

	private PooledDatabase pdb;
	private Database db;
	private NewsService service;

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	private long count(String s, Object... args) {
		return db.queryOne(PreparedSql.of(s, args), r -> r.getLong(1)).orElseThrow();
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "news");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		service = new NewsService(db, Clock.fixed(Instant.parse("2026-12-11T10:00:00Z"), ZoneOffset.UTC), null);
		for (Object[] u : new Object[][] { { 10, "bob" }, { 12, "dave" } }) {
			sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type, mail_notification,"
					+ " must_change_passwd, twofa_required) values (?, ?, '', ?, 'X', ?, 1, '', 'User', 'all', ?, ?)", u[0], u[1], u[1], false,
					false, false);
		}
		// a public project where bob is a manager, a private one without members
		sql("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members) values (1, 'P', 'p', ?, 1, 1, 2, ?),"
				+ " (2, 'Q', 'q', ?, 1, 3, 4, ?)", true, false, false, false);
		sql("insert into enabled_modules (id, project_id, name) values (1, 1, 'news'), (2, 2, 'news')");
		sql("insert into members (id, user_id, project_id, created_on, mail_notification) values (1, 10, 1, ?, ?)", Instant.now(), false);
		long manager = db.queryOne(PreparedSql.of("select id from roles where name = 'Manager'"), r -> r.getLong(1)).orElseThrow();
		sql("insert into member_roles (member_id, role_id) values (1, ?)", manager);
	}

	@AfterEach
	void tearDown() {
		MailEvents.end();
		pdb.close();
	}

	private UserAccount u(String login) {
		return new UserRepository(db).findByLogin(login).orElseThrow();
	}

	private AccessControl access(UserAccount user) {
		return AccessControl.forUser(db, user);
	}

	private static Map<String, Object> params(String title, String summary, String description) {
		java.util.HashMap<String, Object> m = new java.util.HashMap<>();
		m.put("title", title);
		m.put("summary", summary);
		m.put("description", description);
		return m;
	}

	@Test
	void createValidatesAndNotifies() {
		UserAccount bob = u("bob");
		UserAccount dave = u("dave");
		// a non member has no manage_news
		assertThrows(ForbiddenException.class, () -> service.create(1, dave, access(dave), params("t", "", "d")));
		// Redmine's order: title, description; the lengths
		ValidationException e = assertThrows(ValidationException.class, () -> service.create(1, bob, access(bob), params("", "", "")));
		assertEquals(List.of("title", "description"), List.copyOf(e.fieldErrors().keySet()));
		e = assertThrows(ValidationException.class, () -> service.create(1, bob, access(bob), params("x".repeat(61), "y".repeat(256), "d")));
		assertEquals(Map.of("title", "error.tooLong", "summary", "error.tooLong"), e.fieldErrors());
		MailEvents.begin();
		NewsService.Saved saved = service.create(1, bob, access(bob), params("x".repeat(60), null, "Hello"));
		assertEquals(List.of(new MailEvents.NewsAdded(saved.id())), MailEvents.end());
		NewsService.News n = service.find(saved.id(), access(bob));
		assertEquals("", n.summary(), "a missing summary is stored empty");
		assertEquals(Instant.parse("2026-12-11T10:00:00Z"), n.createdOn());
		assertEquals(Long.valueOf(10), n.authorId());
		assertTrue(service.watching(saved.id(), bob), "the author watches the news");
	}

	@Test
	void visibility() {
		UserAccount bob = u("bob");
		UserAccount dave = u("dave");
		sql("insert into news (id, project_id, title, summary, description, author_id, created_on, comments_count) values"
				+ " (1, 1, 'a', '', 'd', 10, ?, 0), (2, 1, 'b', '', 'd', 10, ?, 0), (3, 2, 'c', '', 'd', 10, ?, 0)",
				Instant.parse("2026-12-01T00:00:00Z"), Instant.parse("2026-12-02T00:00:00Z"), Instant.parse("2026-12-03T00:00:00Z"));
		NewsService.Page page = service.list(access(dave), null, 0, 10);
		assertEquals(2, page.total());
		assertEquals(List.of(2L, 1L), page.items().stream().map(NewsService.News::id).toList(), "the newest first");
		assertEquals(List.of(2L), service.list(access(dave), 1L, 0, 1).items().stream().map(NewsService.News::id).toList());
		assertThrows(ForbiddenException.class, () -> service.find(3, access(dave)));
		assertThrows(NotFoundException.class, () -> service.find(99, access(dave)));
		assertEquals(3, service.list(access(u("admin")), null, 0, 10).total());
		NewsService.Rights r = service.rights(access(dave), dave, 1);
		assertFalse(r.manage());
		assertTrue(r.comment());
		assertTrue(service.rights(access(bob), bob, 1).manage());
		assertEquals(List.of(1L), service.manageableProjects(access(bob)));
		// a closed project: read only
		sql("update projects set status = 5 where id = 1");
		assertFalse(service.rights(access(bob), bob, 1).manage());
		assertThrows(ForbiddenException.class, () -> service.update(1, bob, access(bob), params("x", "", "d")));
	}

	@Test
	void commentsAndDestroy() {
		UserAccount bob = u("bob");
		UserAccount dave = u("dave");
		long id = service.create(1, bob, access(bob), params("t", "s", "d")).id();
		assertThrows(ValidationException.class, () -> service.addComment(id, dave, access(dave), "  "));
		MailEvents.begin();
		long c1 = service.addComment(id, dave, access(dave), "first");
		long c2 = service.addComment(id, bob, access(bob), "second");
		assertEquals(List.of(new MailEvents.NewsCommentAdded(c1), new MailEvents.NewsCommentAdded(c2)), MailEvents.end());
		assertEquals(2, service.find(id, access(bob)).commentsCount());
		assertEquals(List.of(c1, c2), service.comments(id, false).stream().map(NewsService.Comment::id).toList());
		assertEquals(List.of(c2, c1), service.comments(id, true).stream().map(NewsService.Comment::id).toList());
		// only manage_news deletes comments
		assertThrows(ForbiddenException.class, () -> service.deleteComment(id, c1, dave, access(dave)));
		service.deleteComment(id, c1, bob, access(bob));
		assertEquals(1, service.find(id, access(bob)).commentsCount());
		// watching the news and the module
		service.watch(id, dave, access(dave), true);
		assertTrue(service.watching(id, dave));
		service.watchModule(1, dave, access(dave), true);
		assertTrue(service.watchingModule(1, dave));
		assertThrows(ForbiddenException.class, () -> service.watchModule(2, dave, access(dave), true));
		assertThrows(ForbiddenException.class, () -> service.destroy(id, dave, access(dave)));
		assertEquals(1L, service.destroy(id, bob, access(bob)));
		assertEquals(0, count("select count(*) from news"));
		assertEquals(0, count("select count(*) from comments"));
		assertEquals(0, count("select count(*) from watchers where watchable_type = 'News'"));
		assertEquals(1, count("select count(*) from watchers where watchable_type = 'EnabledModule'"), "the module's watchers stay");
	}
}
