/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.dialect.SqlDialect;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;

class DatabaseFactoryTest {

	@Test
	void h2DefaultsAreAddedUnlessTheUrlSetsThem() {
		assertEquals("jdbc:h2:mem:x;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;TIME ZONE=UTC",
				DatabaseFactory.withH2Defaults("jdbc:h2:mem:x"));
		assertEquals("jdbc:h2:mem:x;mode=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;TIME ZONE=UTC",
				DatabaseFactory.withH2Defaults("jdbc:h2:mem:x;mode=MySQL;DB_CLOSE_DELAY=-1"));
	}

	@Test
	void createsAWorkingH2DatabaseInUtc() {
		AppConfig config = new AppConfig(Map.of(
				"db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa",
				"db.pool.max-size", "2"));
		try (PooledDatabase pdb = DatabaseFactory.create(config, "db", "tickets")) {
			Database db = pdb.database();
			assertEquals(SqlDialect.H2, db.dialect());
			// Redmine-style identifiers: unquoted names are stored and matched in lower case
			db.update(PreparedSql.of("CREATE TABLE Issues (id INT AUTO_INCREMENT PRIMARY KEY, created_on DATETIME)"));
			Instant t = Instant.parse("2026-11-27T12:34:56Z");
			db.update(PreparedSql.of("insert into issues (created_on) values (?)", t));
			assertEquals(t, db.queryOne(PreparedSql.of("select created_on from ISSUES"),
					r -> r.getInstant("created_on")).orElseThrow());
			assertEquals("issues", db.queryOne(PreparedSql.of(
					"select table_name from information_schema.tables where table_schema = ?", "public"),
					r -> r.getString(1)).orElseThrow());
			assertEquals("UTC", db.queryOne(PreparedSql.of(
					"select setting_value from information_schema.settings where setting_name = ?", "TIME ZONE"),
					r -> r.getString(1)).orElseThrow());
		}
	}

	@Test
	void rejectsPasswordInUrlAndUnsupportedDatabases() {
		AppConfig withPassword = new AppConfig(Map.of("db.url", "jdbc:mysql://db/redmine?user=x&password=y"));
		IllegalStateException e = assertThrows(IllegalStateException.class,
				() -> DatabaseFactory.create(withPassword, "db", "tickets"));
		assertTrue(e.getMessage().contains("db.password.file"));
		assertThrows(RuntimeException.class,
				() -> DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:oracle:thin:@x")), "db", "tickets"));
	}

	@Test
	void mysqlConnectionsAreHardenedAndUseUtc() {
		Properties p = DatabaseFactory.hardening(SqlDialect.MYSQL);
		assertEquals("false", p.getProperty("allowLoadLocalInfile"));
		assertEquals("false", p.getProperty("autoDeserialize"));
		assertEquals("UTC", p.getProperty("connectionTimeZone"));
		assertEquals("true", p.getProperty("forceConnectionTimeZoneToSession"));
		assertTrue(DatabaseFactory.hardening(SqlDialect.H2).isEmpty());
		assertEquals("org.h2.Driver", DatabaseFactory.defaultDriver(SqlDialect.H2));
		assertEquals("com.mysql.cj.jdbc.Driver", DatabaseFactory.defaultDriver(SqlDialect.MYSQL));
	}
}
