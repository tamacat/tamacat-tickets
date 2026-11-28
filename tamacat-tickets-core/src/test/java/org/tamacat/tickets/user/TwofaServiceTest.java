/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.DatabaseInitializer;

/** Two-factor authentication on H2 (compared with Redmine in TwofaCompatTest). */
class TwofaServiceTest {

	/** RFC 6238 test secret "12345678901234567890". */
	static final String KEY = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";

	private PooledDatabase pdb;
	private Database db;

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "twofa");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		db.update(PreparedSql.of("update users set twofa_scheme = 'totp', twofa_totp_key = ? where id = 1", KEY));
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private TwofaService at(long epochSecond) {
		return new TwofaService(db, new SettingsRepository(db), Clock.fixed(Instant.ofEpochSecond(epochSecond), ZoneOffset.UTC), null);
	}

	@Test
	void rfc6238() {
		assertEquals("287082", TwofaService.totp(KEY, 59));
		assertEquals("081804", TwofaService.totp(KEY, 1111111109));
	}

	@Test
	void codeOnceAndThePreviousPeriod() {
		long t = 1_800_000_015L;
		String previous = TwofaService.totp(KEY, t - 30);
		assertTrue(at(t).verify(1, previous)); // drift_behind 30 s
		assertFalse(at(t).verify(1, previous)); // replay
		assertTrue(at(t).verify(1, TwofaService.totp(KEY, t)));
		assertFalse(at(t + 60).verify(1, previous)); // too old
		assertFalse(at(t).verify(1, "12345"));
	}

	@Test
	void backupCodes() {
		db.update(PreparedSql.of("insert into tokens (user_id, action, `value`, created_on, updated_on) values (1, 'twofa_backup_code',"
				+ " 'abcdef012345', ?, ?)", Instant.now(), Instant.now()));
		assertTrue(at(1_800_000_000L).verify(1, "ABCD EF01 2345"));
		assertFalse(at(1_800_000_000L).verify(1, "abcdef012345"));
	}

	@Test
	void mustActivate() {
		UserAccount admin = new UserRepository(db).findById(1).orElseThrow();
		db.update(PreparedSql.of("update users set twofa_scheme = null where id = 1"));
		UserAccount plain = new UserRepository(db).findById(1).orElseThrow();
		assertFalse(at(0).mustActivate(plain));
		db.update(PreparedSql.of("delete from settings where name = 'twofa'"));
		db.update(PreparedSql.of("insert into settings (name, `value`) values ('twofa', '3')"));
		assertTrue(at(0).mustActivate(plain)); // required for administrators
		assertFalse(at(0).mustActivate(admin)); // has it
	}
}
