/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.store.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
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
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.store.schema.RedmineDatabase.Extensions;
import org.tamacat.tickets.store.schema.SchemaStatus.Mode;

class MigratorTest {

	private static final Instant NOW = Instant.parse("2026-11-28T10:00:00.123Z");

	private String name;
	private PooledDatabase pdb;
	private Database db;

	@BeforeEach
	void setUp() {
		name = UUID.randomUUID().toString();
		pdb = DatabaseFactory.create(config(), "db", "mig");
		db = pdb.database();
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private AppConfig config(String... extra) {
		Map<String, String> m = new HashMap<>(Map.of("db.url", "jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1", "db.user", "sa"));
		for (int i = 0; i < extra.length; i += 2) {
			m.put(extra[i], extra[i + 1]);
		}
		return new AppConfig(m);
	}

	private Migrator migrator(String location) {
		return new Migrator(db, getClass().getClassLoader(), location, Duration.ofSeconds(5), Clock.fixed(NOW, ZoneOffset.UTC));
	}

	private long count(String sql) {
		return db.queryOne(PreparedSql.of(sql), r -> r.getLong(1)).orElseThrow();
	}

	private boolean tableExists(String table) {
		return db.queryOne(PreparedSql.of("select count(*) from information_schema.tables"
				+ " where table_schema = schema() and table_name = ?", table), r -> r.getLong(1)).orElseThrow() > 0;
	}

	@Test
	void appliesPendingMigrationsInVersionOrderOnce() {
		assertEquals(List.of(1, 2), migrator("db/ttkt-test").migrate());
		assertEquals(List.of(), migrator("db/ttkt-test").migrate());
		assertEquals("n", db.queryOne(PreparedSql.of("select note2 from ttkt_sample where note = ?", "x;y"),
				r -> r.getString(1)).orElseThrow());
		assertEquals(2, count("select count(*) from ttkt_schema_version"));
		assertEquals(NOW, db.queryOne(PreparedSql.of("select installed_at from ttkt_schema_version where version = ?", 1),
				r -> r.getInstant("installed_at")).orElseThrow());
		assertEquals(2, migrator("db/ttkt-test").latestVersion());
	}

	@Test
	void changedScriptStopsMigration() {
		migrator("db/ttkt-test").migrate();
		db.update(PreparedSql.of("update ttkt_schema_version set checksum = ? where version = ?", "0".repeat(64), 1));
		IllegalStateException e = assertThrows(IllegalStateException.class, () -> migrator("db/ttkt-test").migrate());
		assertTrue(e.getMessage().contains("checksum mismatch"));
	}

	@Test
	void scriptsTouchingRedmineTablesAreRejectedBeforeAnythingRuns() {
		IllegalStateException e = assertThrows(IllegalStateException.class, () -> migrator("db/ttkt-bad").migrate());
		assertTrue(e.getMessage().contains("'users'"), e.getMessage());
		assertFalse(tableExists("ttkt_ok"), "the allowed statement before it did not run either");
		assertFalse(tableExists("ttkt_schema_version"));
	}

	@Test
	void ruleAllowsOnlyExtensionTables() {
		List<String> ok = List.of(
				"create table ttkt_a (id int)", "CREATE TABLE IF NOT EXISTS `ttkt_a` (id int)",
				"alter table ttkt_a add column b int", "drop table if exists ttkt_a",
				"create unique index idx_a on ttkt_a (b)", "drop index idx_a on ttkt_a",
				"insert into ttkt_a (id) values (1)", "update ttkt_a set b = 1", "delete from ttkt_a",
				"create table ttkt_b (a_id int, foreign key (a_id) references ttkt_a (id))");
		for (String s : ok) {
			ExtensionTableRule.check("V1", s);
		}
		List<String> rejected = List.of(
				"alter table users add column x int", "create index idx on issues (subject)",
				"insert into settings (name) values ('x')", "update `users` set admin = 1", "delete from tokens",
				"drop table journals", "rename table ttkt_a to users", "select 1", "truncate table ttkt_a",
				"create table ttkt_c (user_id int, foreign key (user_id) references users (id))");
		for (String s : rejected) {
			assertThrows(IllegalStateException.class, () -> ExtensionTableRule.check("V1", s), s);
		}
	}

	@Test
	void openMigratesWhenWritableAndSkipsInPureCompatibilityMode() {
		new DatabaseInitializer(db).initialize("en", "admin");
		try (RedmineDatabase r = RedmineDatabase.open(config(RedmineDatabase.EXTENSIONS_ENABLED, "false"))) {
			assertEquals(Extensions.DISABLED, r.extensions());
		}
		assertFalse(tableExists("ttkt_schema_version"), "pure compatibility mode creates no ttkt_* table");

		try (RedmineDatabase r = RedmineDatabase.open(config())) {
			assertEquals(Mode.NORMAL, r.schemaStatus().mode());
			assertEquals(Extensions.READY, r.extensions());
		}
		assertTrue(tableExists("ttkt_schema_version"));
	}

	@Test
	void openDoesNotMigrateInReadOnlyMode() {
		new DatabaseInitializer(db).initialize("en", "admin");
		db.update(PreparedSql.of("insert into schema_migrations (version) values (?)", "1-some_plugin"));
		try (RedmineDatabase r = RedmineDatabase.open(config())) {
			assertEquals(Mode.READ_ONLY, r.schemaStatus().mode());
			assertEquals(Extensions.READ_ONLY, r.extensions());
		}
		assertFalse(tableExists("ttkt_schema_version"));
	}
}
