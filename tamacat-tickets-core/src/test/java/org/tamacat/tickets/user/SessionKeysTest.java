/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.store.schema.RedmineDatabase;

class SessionKeysTest {

	private RedmineDatabase redmine;

	@BeforeEach
	void setUp() {
		AppConfig config = new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "db.user", "sa"));
		try (PooledDatabase p = DatabaseFactory.create(config, "db", "init")) {
			new DatabaseInitializer(p.database()).initialize("en", "Admin-Pass1");
			LoginServiceTest.insertUser(p.database(), 5, "taro", "Password123!", UserAccount.STATUS_ACTIVE, null, null);
		}
		redmine = RedmineDatabase.open(config);
	}

	@AfterEach
	void tearDown() {
		redmine.close();
	}

	@Test
	void inTheExtensionTable() {
		SessionKeys.Db a = new SessionKeys.Db(redmine.database(), Clock.systemUTC());
		SessionKeys.Db b = new SessionKeys.Db(redmine.database(), Clock.systemUTC()); // another node
		assertTrue(a.find(5).isEmpty());
		byte[] k = a.forSignIn(5);
		assertEquals(32, k.length);
		assertArrayEquals(k, b.forSignIn(5), "the same key on every node");
		assertTrue(b.replace(5));
		assertFalse(Arrays.equals(k, a.find(5).orElseThrow()));
	}

	@Test
	void derivedFromThePasswordWithoutTheExtensionTables() {
		SessionKeys.Derived d = new SessionKeys.Derived(new UserRepository(redmine.database()));
		byte[] k = d.forSignIn(5);
		assertArrayEquals(k, d.find(5).orElseThrow());
		assertFalse(d.replace(5), "cannot end the other sessions");
		redmine.database().update(PreparedSql.of("update users set salt = 'changed' where id = 5"));
		assertFalse(Arrays.equals(k, d.find(5).orElseThrow()), "a new password ends the sessions");
		assertTrue(d.find(999).isEmpty());
	}
}
