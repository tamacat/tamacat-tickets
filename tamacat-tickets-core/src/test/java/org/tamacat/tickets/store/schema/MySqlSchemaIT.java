/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.store.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.tamacat.dao.PreparedSql;
import org.tamacat.dao.exception.DaoException;
import org.tamacat.sql.TxOptions;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.store.schema.SchemaStatus.Mode;

/**
 * Against a real MySQL (the verification environment, docs/reference/README.md). Runs only
 * when {@code TTKT_TEST_MYSQL_URL} names an empty database that the test may fill, e.g.
 * <pre>
 * TTKT_TEST_MYSQL_URL=jdbc:mysql://127.0.0.1:13306/ttkt_test TTKT_TEST_MYSQL_USER=root TTKT_TEST_MYSQL_PASSWORD=...
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "TTKT_TEST_MYSQL_URL", matches = "jdbc:mysql:.+")
class MySqlSchemaIT {

	private static AppConfig config(String... extra) {
		Map<String, String> m = new HashMap<>();
		m.put("db.url", System.getenv("TTKT_TEST_MYSQL_URL"));
		m.put("db.user", System.getenv("TTKT_TEST_MYSQL_USER"));
		m.put("db.password", System.getenv("TTKT_TEST_MYSQL_PASSWORD"));
		for (int i = 0; i < extra.length; i += 2) {
			m.put(extra[i], extra[i + 1]);
		}
		return new AppConfig(m);
	}

	@Test
	void readOnlyModeIsEnforcedByTheServer() {
		AppConfig config = config();
		try (PooledDatabase p = DatabaseFactory.create(config, "db", "init")) {
			DatabaseInitializer init = new DatabaseInitializer(p.database());
			if (!init.hasRedmineTables()) {
				init.initialize("en", "admin");
			}
			p.database().update(PreparedSql.of("delete from schema_migrations where version = ?", "1-ttkt_test"));
		}
		try (RedmineDatabase db = RedmineDatabase.open(config)) {
			assertEquals(Mode.NORMAL, db.schemaStatus().mode());
		}

		try (PooledDatabase p = DatabaseFactory.create(config, "db", "plugin")) {
			p.database().update(PreparedSql.of("insert into schema_migrations (version) values (?)", "1-ttkt_test"));
		}
		try (RedmineDatabase db = RedmineDatabase.open(config)) {
			assertEquals(Mode.READ_ONLY, db.schemaStatus().mode());
			assertEquals(3L, db.database().queryOne(PreparedSql.of("select count(*) from trackers"),
					r -> r.getLong(1)).orElseThrow());
			// writes are refused, also after a read-only transaction and connection reuse:
			// by Connector/J (S1009) and, behind it, by the server session (25006)
			db.database().inTransaction(TxOptions.READ_ONLY, tx -> tx.queryOne(PreparedSql.of("select 1"), r -> r.getInt(1)));
			assertEquals(1, db.database().queryOne(PreparedSql.of("select @@session.transaction_read_only"),
					r -> r.getInt(1)).orElseThrow());
			DaoException e = assertThrows(DaoException.class, () -> db.database().update(
					PreparedSql.of("update trackers set position = position where id = ?", 1)));
			assertTrue(e.getMessage().contains("SQLState=S1009") || e.getMessage().contains("SQLState=25006"),
					e.getMessage());
			assertThrows(DaoException.class, () -> db.database().inTransaction(tx -> tx.update(
					PreparedSql.of("delete from schema_migrations where version = ?", "1-ttkt_test"))));
		}
		try (RedmineDatabase db = RedmineDatabase.open(config(SchemaCheck.IGNORED_PLUGINS, "ttkt_test"))) {
			assertEquals(Mode.NORMAL, db.schemaStatus().mode());
			db.database().update(PreparedSql.of("delete from schema_migrations where version = ?", "1-ttkt_test"));
		}
	}

	@Test
	void extensionTablesAreMigratedOnMySqlAndDoNotChangeTheRedmineSchema() {
		AppConfig config = config();
		try (PooledDatabase p = DatabaseFactory.create(config, "db", "mig")) {
			DatabaseInitializer init = new DatabaseInitializer(p.database());
			if (!init.hasRedmineTables()) {
				init.initialize("en", "admin");
			}
			var migrator = new org.tamacat.tickets.store.migration.Migrator(p.database(), getClass().getClassLoader(),
					"db/ttkt-test", java.time.Duration.ofSeconds(5), java.time.Clock.systemUTC());
			migrator.migrate();
			assertEquals(java.util.List.of(), migrator.migrate());
			assertEquals("n", p.database().queryOne(PreparedSql.of("select note2 from ttkt_sample where id = ?", 1),
					r -> r.getString(1)).orElseThrow());
		}
		try (RedmineDatabase db = RedmineDatabase.open(config)) {
			assertEquals(Mode.NORMAL, db.schemaStatus().mode());
			assertEquals(RedmineDatabase.Extensions.READY, db.extensions());
		}
	}
}
