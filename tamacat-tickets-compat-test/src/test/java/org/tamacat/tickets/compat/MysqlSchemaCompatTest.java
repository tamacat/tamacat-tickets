/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.dao.exception.DaoException;
import org.tamacat.sql.TxOptions;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.store.schema.SchemaCheck;
import org.tamacat.tickets.store.schema.SchemaStatus.Mode;

/**
 * T-005 / T-006 on MySQL 8.4 (formerly MySqlSchemaIT in core): read-only connections are refused
 * writes by the driver and the server; the extension tables are created; Redmine 7.0.3 still sees
 * a complete schema with them.
 */
class MysqlSchemaCompatTest {

	private static AppConfig with(AppConfig base, String key, String value) {
		Map<String, String> m = new HashMap<>();
		for (String k : new String[] { "db.url", "db.user", "db.password", "db.pool.max-size", RedmineDatabase.EXTENSIONS_ENABLED }) {
			base.get(k).ifPresent(v -> m.put(k, v));
		}
		m.put(key, value);
		return new AppConfig(m);
	}

	@Test
	void readOnlyModeIsEnforcedByTheServer() {
		Compat compat = Compat.require();
		Compat.Pair p = compat.pair("readonly");
		AppConfig config = compat.config(p.ticketsDb(), true);
		try (RedmineDatabase db = RedmineDatabase.open(config)) {
			assertEquals(Mode.NORMAL, db.schemaStatus().mode());
		}
		compat.sqlOnBoth(p, "insert into schema_migrations (version) values ('1-some_plugin')");
		try (RedmineDatabase db = RedmineDatabase.open(config)) {
			assertEquals(Mode.READ_ONLY, db.schemaStatus().mode());
			assertEquals(3L, db.database().queryOne(PreparedSql.of("select count(*) from trackers"), r -> r.getLong(1)).orElseThrow());
			// refused by Connector/J (S1009) and, behind it, by the server session (25006),
			// also after a read-only transaction and connection reuse
			db.database().inTransaction(TxOptions.READ_ONLY, tx -> tx.queryOne(PreparedSql.of("select 1"), r -> r.getInt(1)));
			assertEquals(1, db.database().queryOne(PreparedSql.of("select @@session.transaction_read_only"),
					r -> r.getInt(1)).orElseThrow());
			DaoException e = assertThrows(DaoException.class, () -> db.database().update(
					PreparedSql.of("update trackers set position = position where id = ?", 1)));
			assertTrue(e.getMessage().contains("SQLState=S1009") || e.getMessage().contains("SQLState=25006"), e.getMessage());
		}
		try (RedmineDatabase db = RedmineDatabase.open(with(config, SchemaCheck.IGNORED_PLUGINS, "some_plugin"))) {
			assertEquals(Mode.NORMAL, db.schemaStatus().mode());
		}
	}

	@Test
	void extensionTablesDoNotDisturbRedmine() {
		Compat compat = Compat.require();
		Compat.Pair p = compat.pair("extensions");
		try (RedmineDatabase db = RedmineDatabase.open(compat.config(p.ticketsDb(), true))) {
			assertEquals(RedmineDatabase.Extensions.READY, db.extensions());
			// one row per script of migrations.list (comments and blank lines aside)
			long scripts;
			try (var in = MysqlSchemaCompatTest.class.getClassLoader().getResourceAsStream("db/ttkt/migrations.list")) {
				scripts = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).lines().map(String::strip)
						.filter(l -> !l.isEmpty() && !l.startsWith("#")).count();
			} catch (java.io.IOException e) {
				throw new java.io.UncheckedIOException(e);
			}
			assertEquals(scripts, db.database().queryOne(PreparedSql.of("select count(*) from ttkt_schema_version"),
					r -> r.getLong(1)).orElseThrow());
		}
		assertEquals(List.of("false"), compat.runner.run(p.ticketsDb(),
				"puts \"OUT:#{ActiveRecord::Base.connection_pool.migration_context.needs_migration?}\""));
	}
}
