/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.store.schema.RedmineDatabase;

/** The queue shared by several nodes (T-407): a mail is given to one sender only. */
class MailQueueTest {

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

	private static MailMessage mail(String subject) {
		return new MailMessage("issue_add", null, List.of("a@example.com"), "tickets@example.com", subject, Map.of(), "text", null);
	}

	@Test
	void eachMailGoesToOneNode() {
		MailQueue a = new MailQueue.Db(redmine.database());
		MailQueue b = new MailQueue.Db(redmine.database());
		Instant now = Instant.parse("2026-12-10T10:00:00.123Z");
		a.enqueue(List.of(mail("one"), mail("two")), now);
		assertEquals(2, a.due(now, 10).size());
		assertTrue(b.due(now, 10).isEmpty(), "claimed by the other node");
		assertTrue(a.due(now.plusSeconds(60), 10).isEmpty(), "not again while claimed");
		// the node stopped before sending: given to another node after the claim
		List<MailQueue.Entry> again = b.due(now.plus(MailQueue.CLAIM), 10);
		assertEquals(2, again.size());
		b.sent(again.get(0).id(), now.plus(MailQueue.CLAIM));
		b.failed(again.get(1).id(), "timeout", now.plus(MailQueue.CLAIM));
		assertTrue(a.due(now.plus(MailQueue.CLAIM).plusSeconds(1), 10).isEmpty(), "sent, and the failed one waits for its retry");
		assertEquals(new MailQueue.Stats(1, 1, 0), a.stats());
	}
}
