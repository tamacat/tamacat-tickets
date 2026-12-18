/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.store.schema.DatabaseInitializer;

/** The names in mails (the recipients are compared with Redmine in MailCompatTest). */
class RecipientsTest {

	@Test
	void namesFollowUserFormat() {
		try (PooledDatabase p = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID()
				+ ";DB_CLOSE_DELAY=-1", "db.user", "sa")), "db", "recipients")) {
			new DatabaseInitializer(p.database()).initialize("en", "admin");
			assertEquals("Redmine Admin", new Recipients(p.database()).principal(1L).orElseThrow().name());
			p.database().update(PreparedSql.of("delete from settings where name = 'user_format'"));
			p.database().update(PreparedSql.of("insert into settings (name, `value`) values ('user_format', 'lastname_firstname')"));
			assertEquals("Admin Redmine", new Recipients(p.database()).principal(1L).orElseThrow().name());
		}
	}
}
