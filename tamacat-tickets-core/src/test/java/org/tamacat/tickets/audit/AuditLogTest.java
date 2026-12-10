/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.mail.MailMessage;
import org.tamacat.tickets.mail.MailQueue;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.store.schema.RedmineDatabase;

/** T-307: the audit log in the extension table and in memory; the mail queue as the status page uses it. */
class AuditLogTest {

	private static final Instant T0 = Instant.parse("2026-12-01T09:00:00Z");

	private RedmineDatabase redmine;

	@BeforeEach
	void setUp() {
		AppConfig config = new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "db.user", "sa"));
		try (PooledDatabase p = DatabaseFactory.create(config, "db", "init")) {
			new DatabaseInitializer(p.database()).initialize("en", "Admin-Pass1");
		}
		redmine = RedmineDatabase.open(config);
	}

	@AfterEach
	void tearDown() {
		redmine.close();
	}

	private static void fill(AuditLog log) {
		log.record(new AuditLog.Actor(null, "Alice", "10.0.0.1"), new AuditLog.Event(AuditLog.AUTH, "login", null, null,
				Map.of("reason", "error.login.invalid")), AuditLog.Result.FAILURE);
		log.record(new AuditLog.Actor(5L, "alice", "10.0.0.1"), new AuditLog.Event(AuditLog.AUTH, "login", "user", "5", null),
				AuditLog.Result.SUCCESS);
		log.record(new AuditLog.Actor(1L, "admin", "10.0.0.2"), new AuditLog.Event(AuditLog.ADMIN, "DELETE admin/users/5", "users", "5",
				Map.of("status", 200)), AuditLog.Result.SUCCESS);
	}

	private static void searches(AuditLog log) {
		AuditLog.Page all = log.search(new AuditLog.Query(null, null, null, null, null, null, 0, 50));
		assertEquals(3, all.total());
		assertEquals("DELETE admin/users/5", all.entries().get(0).action(), "newest first");
		assertEquals("{\"status\":200}", all.entries().get(0).detail());
		assertEquals("{\"reason\":\"error.login.invalid\"}", all.entries().get(2).detail());
		assertNull(all.entries().get(2).userId());

		assertEquals(2, log.search(new AuditLog.Query("ALI", null, null, null, null, null, 0, 50)).total(), "login: start, any case");
		assertEquals(1, log.search(new AuditLog.Query(null, null, "users/", null, null, null, 0, 50)).total(), "action: any part");
		assertEquals(2, log.search(new AuditLog.Query(null, AuditLog.AUTH, null, null, null, null, 0, 50)).total());
		assertEquals(1, log.search(new AuditLog.Query(null, null, null, "FAILURE", null, null, 0, 50)).total());
		AuditLog.Page paged = log.search(new AuditLog.Query(null, null, null, null, null, null, 1, 1));
		assertEquals(3, paged.total());
		assertEquals(List.of("login"), paged.entries().stream().map(AuditLog.Entry::action).toList());
		assertEquals(0, log.search(new AuditLog.Query(null, null, null, null, T0.plusSeconds(1), null, 0, 50)).total(), "from");
		assertEquals(3, log.search(new AuditLog.Query(null, null, null, null, T0, T0.plusSeconds(1), 0, 50)).total(), "from and to");
		assertEquals(0, log.search(new AuditLog.Query("x%", null, null, null, null, null, 0, 50)).total(), "wildcards are literal");
	}

	@Test
	void db() {
		assertEquals(RedmineDatabase.Extensions.READY, redmine.extensions());
		AuditLog.Db log = new AuditLog.Db(redmine.database(), Clock.fixed(T0, ZoneOffset.UTC), Duration.ofDays(10));
		assertTrue(log.persistent());
		fill(log);
		searches(log);
		assertEquals(0, log.purge(T0.plus(Duration.ofDays(10))));
		assertEquals(3, log.purge(T0.plus(Duration.ofDays(10)).plusMillis(1)));
	}

	@Test
	void memory() {
		AuditLog.Memory log = new AuditLog.Memory(Clock.fixed(T0, ZoneOffset.UTC), 3);
		assertFalse(log.persistent());
		fill(log);
		searches(log);
		log.record(new AuditLog.Actor(1L, "admin", null), new AuditLog.Event(AuditLog.AUTH, "logout", "user", "1", null), AuditLog.Result.SUCCESS);
		assertEquals(3, log.search(new AuditLog.Query(null, null, null, null, null, null, 0, 50)).total(), "the oldest dropped");
	}

	@Test
	void json() {
		assertNull(AuditLog.json(Map.of()));
		assertEquals("{\"a\":\"x\\\"<\\u003c\",\"b\":[1,true]}".replace("<\\u003c", "\\u003c"),
				AuditLog.json(Map.of("b", List.of(1, true), "a", "x\"<")));
	}

	private static void mailQueue(MailQueue q) {
		Instant now = T0;
		q.enqueue(List.of(new MailMessage("issue_add", 5L, List.of("a@example.com", "b@example.com"), "r@example.com", "Hello",
				Map.of(), "body", null)), now);
		long id = q.due(now, 10).get(0).id();
		assertEquals(1, q.list(MailQueue.QUEUED, 10).size());
		assertEquals(2, q.list(MailQueue.QUEUED, 10).get(0).recipients());
		assertFalse(q.retry(id, now), "only failed mails are queued again");
		for (int i = 0; i < MailQueue.MAX_ATTEMPTS; i++) {
			q.failed(id, "connection refused", now);
		}
		MailQueue.Item failed = q.list(MailQueue.FAILED, 10).get(0);
		assertEquals("connection refused", failed.lastError());
		assertEquals(MailQueue.MAX_ATTEMPTS, failed.attempts());
		assertTrue(q.retry(id, now.plusSeconds(60)));
		List<MailQueue.Entry> again = q.due(now.plusSeconds(60), 10); // claimed: a second call would not get it
		assertEquals(1, again.size());
		assertEquals(0, again.get(0).attempts());
		assertTrue(q.delete(id));
		assertFalse(q.delete(id));
		assertEquals(new MailQueue.Stats(0, 0, 0), q.stats());
	}

	@Test
	void mailQueueDb() {
		mailQueue(new MailQueue.Db(redmine.database()));
	}

	@Test
	void mailQueueMemory() {
		mailQueue(new MailQueue.Memory());
	}
}
