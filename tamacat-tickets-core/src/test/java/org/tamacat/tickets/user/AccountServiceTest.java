/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.DatabaseInitializer;

/** My account on H2 (compared with Redmine in AccountCompatTest). */
class AccountServiceTest {

	private PooledDatabase pdb;
	private Database db;
	private AccountService service;

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "account");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		service = new AccountService(db, new SettingsRepository(db), Clock.systemUTC());
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	@Test
	void updateKeepsUnknownPreferences() {
		db.update(PreparedSql.of("delete from user_preferences where user_id = 1"));
		db.update(PreparedSql.of("insert into user_preferences (user_id, others, hide_mail, time_zone) values (1, ?, ?, ?)",
				"---\n:custom_key: kept\n:comments_sorting: asc\n", true, ""));
		service.update(1, Map.of("firstname", "Ada", "mail", " ada@Example.com "),
				Map.of("time_zone", "Tokyo", "comments_sorting", "desc", "auto_watch_on", List.of("issue_created")));
		AccountService.Account a = service.load(1);
		assertEquals("Ada", a.firstname());
		assertEquals("ada@Example.com", a.mail());
		assertEquals("Tokyo", a.timeZone());
		assertEquals("desc", a.commentsSorting());
		assertEquals(List.of("issue_created"), a.autoWatchOn());
		String others = db.queryOne(PreparedSql.of("select others from user_preferences where user_id = 1"), r -> r.getString(1)).orElseThrow();
		assertTrue(others.contains(":custom_key: kept"), others);
		assertTrue(others.contains(":my_page_layout:"), others);
	}

	@Test
	void concurrentRequestsCreateOnePreferencesRow() throws Exception {
		// user_preferences.user_id is not unique: requests of a user without preferences at the same
		// time must not each add a row (T-309); duplicates made before are read as Redmine's has_one
		db.update(PreparedSql.of("delete from user_preferences where user_id = 1"));
		var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
		try {
			var start = new java.util.concurrent.CountDownLatch(1);
			List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
			for (int i = 0; i < 8; i++) {
				futures.add(pool.submit(() -> {
					start.await();
					service.ensurePreferences(1);
					return null;
				}));
			}
			start.countDown();
			for (var f : futures) {
				f.get();
			}
		} finally {
			pool.shutdown();
		}
		assertEquals(1L, db.queryOne(PreparedSql.of("select count(*) from user_preferences where user_id = 1"), r -> r.getLong(1)).orElseThrow());

		db.update(PreparedSql.of("insert into user_preferences (user_id, others, hide_mail, time_zone) values (1, '', true, 'Tokyo')"));
		assertEquals("", service.load(1).timeZone(), "the first row");
	}

	@Test
	void validation() {
		ValidationException e = assertThrows(ValidationException.class,
				() -> service.update(1, Map.of("firstname", "", "mail", "x"), Map.of()));
		assertEquals(List.of("firstname", "mail"), e.fieldErrors().keySet().stream().sorted().toList());
	}

	@Test
	void apiKey() {
		String k = service.apiKey(1);
		assertEquals(40, k.length());
		assertEquals(k, service.apiKey(1));
		assertNotEquals(k, service.resetApiKey(1));
		assertEquals(1, db.queryOne(PreparedSql.of("select count(*) from tokens where user_id = 1 and action = 'api'"), r -> r.getLong(1))
				.orElseThrow());
	}
}
