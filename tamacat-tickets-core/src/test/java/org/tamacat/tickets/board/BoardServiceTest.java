/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.board;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.HashMap;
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

/** Forums, topics and replies on H2 (T-602). */
class BoardServiceTest {

	private PooledDatabase pdb;
	private Database db;
	private BoardService boards;
	private MessageService messages;

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	private long count(String s, Object... args) {
		return db.queryOne(PreparedSql.of(s, args), r -> r.getLong(1)).orElseThrow();
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "boards");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		boards = new BoardService(db, null);
		messages = new MessageService(db, Clock.fixed(Instant.parse("2026-12-12T10:00:00Z"), ZoneOffset.UTC), null);
		for (Object[] u : new Object[][] { { 10, "bob" }, { 12, "dave" } }) {
			sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type, mail_notification,"
					+ " must_change_passwd, twofa_required) values (?, ?, '', ?, 'X', ?, 1, '', 'User', 'all', ?, ?)", u[0], u[1], u[1], false,
					false, false);
		}
		// a public project where bob is a manager, a private one without members
		sql("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members) values (1, 'P', 'p', ?, 1, 1, 2, ?),"
				+ " (2, 'Q', 'q', ?, 1, 3, 4, ?)", true, false, false, false);
		sql("insert into enabled_modules (id, project_id, name) values (1, 1, 'boards'), (2, 2, 'boards')");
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

	private static Map<String, Object> p(Object... kv) {
		Map<String, Object> m = new HashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	@Test
	void boardsTreePositionsAndValidation() {
		UserAccount bob = u("bob");
		UserAccount dave = u("dave");
		assertThrows(ForbiddenException.class, () -> boards.create(1, dave, access(dave), p("name", "a", "description", "d")));
		ValidationException e = assertThrows(ValidationException.class, () -> boards.create(1, bob, access(bob), p("name", "", "description", "")));
		assertEquals(List.of("name", "description"), List.copyOf(e.fieldErrors().keySet()));
		e = assertThrows(ValidationException.class,
				() -> boards.create(1, bob, access(bob), p("name", "x".repeat(31), "description", "y".repeat(256))));
		assertEquals(Map.of("name", "error.tooLong", "description", "error.tooLong"), e.fieldErrors());
		long a = boards.create(1, bob, access(bob), p("name", "A", "description", "d"));
		long b = boards.create(1, bob, access(bob), p("name", "B", "description", "d"));
		long c = boards.create(1, bob, access(bob), p("name", "C", "description", "d", "parent_id", String.valueOf(a)));
		assertEquals(List.of(1, 2), List.of(boards.get(a).position(), boards.get(b).position()));
		assertEquals(Integer.valueOf(1), boards.get(c).position(), "positions count within the parent");
		assertEquals(List.of(a, c, b), BoardService.tree(boards.boards(1)).stream().map(n -> n.board().id()).toList());
		assertEquals(List.of(0, 1, 0), BoardService.tree(boards.boards(1)).stream().map(BoardService.Node::level).toList());
		// a board cannot be its own (or its descendant's) child
		e = assertThrows(ValidationException.class, () -> boards.update(1, a, bob, access(bob), p("name", "A", "description", "d",
				"parent_id", String.valueOf(c))));
		assertEquals(Map.of("parent_id", "error.invalid"), e.fieldErrors());
		boards.update(1, b, bob, access(bob), p("position", 1));
		assertEquals(List.of(2, 1), List.of(boards.get(a).position(), boards.get(b).position()));
		// destroying a parent keeps its children as roots
		boards.destroy(1, a, bob, access(bob));
		assertEquals(null, boards.get(c).parentId());
		assertThrows(NotFoundException.class, () -> boards.get(a));
	}

	@Test
	void topicsRepliesAndCounters() {
		UserAccount bob = u("bob");
		UserAccount dave = u("dave");
		long board = boards.create(1, bob, access(bob), p("name", "A", "description", "d"));
		ValidationException e = assertThrows(ValidationException.class, () -> messages.create(board, dave, access(dave), p("subject", "", "content", "")));
		assertEquals(List.of("subject", "content"), List.copyOf(e.fieldErrors().keySet()));
		MailEvents.begin();
		// a non member may not set sticky or locked
		long topic = messages.create(board, dave, access(dave), p("subject", "Hi", "content", "Hello", "sticky", "1", "locked", "1")).id();
		long r1 = messages.reply(board, topic, bob, access(bob), p("subject", "RE: Hi", "content", "one")).id();
		long r2 = messages.reply(board, topic, dave, access(dave), p("subject", "RE: Hi", "content", "two")).id();
		assertEquals(List.of(new MailEvents.MessagePosted(topic), new MailEvents.MessagePosted(r1), new MailEvents.MessagePosted(r2)), MailEvents.end());
		MessageService.Message t = messages.get(topic);
		assertFalse(t.sticky());
		assertFalse(t.locked());
		assertEquals(2, t.repliesCount());
		assertEquals(Long.valueOf(r2), t.lastReplyId());
		BoardService.Board bd = boards.get(board);
		assertEquals(1, bd.topicsCount());
		assertEquals(3, bd.messagesCount());
		assertEquals(Long.valueOf(r2), bd.lastMessageId());
		assertTrue(messages.watching(topic, dave), "the author watches the topic");
		assertEquals(List.of(r1, r2), messages.replies(topic, 0, 25).items().stream().map(MessageService.Message::id).toList());
		assertEquals(1, messages.pageOf(topic, r2));
		// Non member has no edit_own_messages in the default data; a manager edits any message
		assertFalse(messages.editable(messages.get(r2), dave, access(dave), 1));
		assertTrue(messages.editable(messages.get(r2), bob, access(bob), 1));
		sql("update roles set permissions = concat(permissions, '- :edit_own_messages\n') where builtin = 1");
		assertTrue(messages.editable(messages.get(r2), dave, access(dave), 1), "the author with edit_own_messages");
		assertFalse(messages.editable(messages.get(r1), dave, access(dave), 1));
		assertThrows(ForbiddenException.class, () -> messages.update(board, r1, dave, access(dave), p("subject", "x", "content", "y")));
		// a locked topic takes no reply
		messages.update(board, topic, bob, access(bob), p("subject", "Hi", "content", "Hello", "locked", "1", "sticky", "1"));
		assertTrue(messages.get(topic).locked());
		e = assertThrows(ValidationException.class, () -> messages.reply(board, topic, dave, access(dave), p("subject", "s", "content", "c")));
		assertEquals(Map.of("base", "error.message.locked"), e.fieldErrors());
		// quoting
		MessageService.Quote q = messages.quote(board, r1, bob, access(bob));
		assertEquals("RE: Hi", q.subject());
		assertEquals("> one", MessageService.quoteText("", "one", null).strip().replaceFirst("^\\n*", ""));
		// deleting a reply resets the counters, deleting the topic its replies
		assertEquals(Long.valueOf(topic), messages.destroy(board, r2, bob, access(bob)));
		assertEquals(Long.valueOf(r1), messages.get(topic).lastReplyId());
		assertEquals(2, boards.get(board).messagesCount());
		assertEquals(null, messages.destroy(board, topic, bob, access(bob)));
		assertEquals(0, count("select count(*) from messages"));
		assertEquals(0, count("select count(*) from watchers where watchable_type = 'Message'"));
		assertEquals(0, boards.get(board).topicsCount());
		assertEquals(null, boards.get(board).lastMessageId());
	}

	@Test
	void movingATopicAndVisibility() {
		UserAccount bob = u("bob");
		UserAccount dave = u("dave");
		long a = boards.create(1, bob, access(bob), p("name", "A", "description", "d"));
		long b = boards.create(1, bob, access(bob), p("name", "B", "description", "d"));
		long topic = messages.create(a, bob, access(bob), p("subject", "s", "content", "c")).id();
		long reply = messages.reply(a, topic, bob, access(bob), p("subject", "s", "content", "c")).id();
		messages.update(a, topic, bob, access(bob), p("subject", "s", "content", "c", "board_id", String.valueOf(b)));
		assertEquals(b, messages.get(reply).boardId(), "the replies move with the topic");
		assertEquals(0, boards.get(a).messagesCount());
		assertEquals(2, boards.get(b).messagesCount());
		assertThrows(NotFoundException.class, () -> messages.find(a, topic, access(bob)));
		// the private project's board
		sql("insert into boards (id, project_id, name, description, position, topics_count, messages_count) values (90, 2, 'Q', 'q', 1, 0, 0)");
		assertThrows(ForbiddenException.class, () -> boards.find(90, access(dave)));
		assertThrows(ForbiddenException.class, () -> messages.create(90, dave, access(dave), p("subject", "s", "content", "c")));
	}
}
