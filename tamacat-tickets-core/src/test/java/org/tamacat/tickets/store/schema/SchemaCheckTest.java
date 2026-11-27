/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.store.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.store.schema.SchemaStatus.Mode;

class SchemaCheckTest {

	private static Set<String> redmine703() {
		return new TreeSet<>(RedmineSchema.migrations());
	}

	@Test
	void exactlyRedmine703IsNormal() {
		SchemaStatus s = new SchemaCheck(Set.of()).compare(redmine703());
		assertEquals(Mode.NORMAL, s.mode());
		assertTrue(s.writable());
		assertTrue(s.missing().isEmpty() && s.extra().isEmpty());
	}

	@Test
	void newerOrPluginMigrationsAreReadOnly() {
		Set<String> v = redmine703();
		v.add("20270101000000");
		v.add("1-redmine_agile");
		SchemaStatus s = new SchemaCheck(Set.of()).compare(v);
		assertEquals(Mode.READ_ONLY, s.mode());
		assertFalse(s.writable());
		assertEquals(List.of("1-redmine_agile", "20270101000000"), s.extra());
		assertTrue(s.message().contains("schema.ignored-plugins"), s.message());
		assertEquals(s, s.requireStartable());
	}

	@Test
	void listedPluginsAreIgnored() {
		Set<String> v = redmine703();
		v.add("1-redmine_agile");
		v.add("2-Redmine_Agile");
		v.add("1-other_plugin");
		SchemaCheck check = SchemaCheck.fromConfig(new AppConfig(Map.of(SchemaCheck.IGNORED_PLUGINS, " redmine_agile , ")));
		SchemaStatus s = check.compare(v);
		assertEquals(Mode.READ_ONLY, s.mode());
		assertEquals(List.of("1-other_plugin"), s.extra());
		assertEquals(List.of("1-redmine_agile", "2-Redmine_Agile"), s.ignored());

		v.remove("1-other_plugin");
		assertEquals(Mode.NORMAL, check.compare(v).mode());
		// a core migration cannot be ignored by naming it as a plugin
		v.add("20270101000000");
		assertEquals(Mode.READ_ONLY, new SchemaCheck(Set.of("20270101000000")).compare(v).mode());
	}

	@Test
	void missingMigrationsAreUnsupportedEvenWithExtraOnes() {
		Set<String> v = redmine703();
		v.remove("20260520164915");
		v.add("20270101000000");
		SchemaStatus s = new SchemaCheck(Set.of()).compare(v);
		assertEquals(Mode.UNSUPPORTED, s.mode());
		assertEquals(List.of("20260520164915"), s.missing());
		IllegalStateException e = assertThrows(IllegalStateException.class, s::requireStartable);
		assertTrue(e.getMessage().contains("Upgrade the database"), e.getMessage());
	}

	private static AppConfig h2(String name, String... extra) {
		Map<String, String> m = new java.util.HashMap<>(Map.of(
				"db.url", "jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1", "db.user", "sa"));
		for (int i = 0; i < extra.length; i += 2) {
			m.put(extra[i], extra[i + 1]);
		}
		return new AppConfig(m);
	}

	@Test
	void openRefusesAnEmptyDatabaseAndOpensAnInitializedOne() {
		String name = UUID.randomUUID().toString();
		AppConfig config = h2(name);
		IllegalStateException e = assertThrows(IllegalStateException.class, () -> RedmineDatabase.open(config));
		assertTrue(e.getMessage().contains("InitDatabaseCommand"), e.getMessage());

		try (PooledDatabase p = DatabaseFactory.create(config, "db", "init")) {
			new DatabaseInitializer(p.database()).initialize("en", "admin");
		}
		try (RedmineDatabase db = RedmineDatabase.open(config)) {
			assertEquals(Mode.NORMAL, db.schemaStatus().mode());
			db.requireWritable();
		}
	}

	@Test
	void openIsReadOnlyWithAPluginMigrationUntilThePluginIsIgnored() {
		String name = UUID.randomUUID().toString();
		AppConfig config = h2(name);
		try (PooledDatabase p = DatabaseFactory.create(config, "db", "init")) {
			new DatabaseInitializer(p.database()).initialize("en", "admin");
			p.database().update(PreparedSql.of("insert into schema_migrations (version) values (?)", "1-redmine_agile"));
		}
		try (RedmineDatabase db = RedmineDatabase.open(config)) {
			assertEquals(Mode.READ_ONLY, db.schemaStatus().mode());
			assertFalse(db.writable());
			assertThrows(RedmineDatabase.ReadOnlyException.class, db::requireWritable);
			// reads still work
			assertEquals(3L, db.database().queryOne(PreparedSql.of("select count(*) from trackers"),
					r -> r.getLong(1)).orElseThrow());
		}
		try (RedmineDatabase db = RedmineDatabase.open(h2(name, SchemaCheck.IGNORED_PLUGINS, "redmine_agile"))) {
			assertEquals(Mode.NORMAL, db.schemaStatus().mode());
			assertEquals(List.of("1-redmine_agile"), db.schemaStatus().ignored());
		}
	}

	@Test
	void dbInitCreatesAnEmptyDatabaseAtStartupOnly() {
		String name = UUID.randomUUID().toString();
		try (RedmineDatabase db = RedmineDatabase.open(h2(name, RedmineDatabase.DB_INIT, "ja", "admin.password", "Init-Pass1"))) {
			assertEquals(Mode.NORMAL, db.schemaStatus().mode());
			assertEquals("バグ", db.database().queryOne(PreparedSql.of("select name from trackers where id = ?", 1),
					r -> r.getString(1)).orElseThrow());
			var stored = new org.tamacat.tickets.user.UserRepository(db.database()).password(1).orElseThrow();
			assertTrue(org.tamacat.tickets.security.RedminePassword.matches(stored.salt(), stored.hashedPassword(), "Init-Pass1"));
			db.database().update(PreparedSql.of("update trackers set name = ? where id = ?", "changed", 1));
		}
		// a database that has tables is left alone
		try (RedmineDatabase db = RedmineDatabase.open(h2(name, RedmineDatabase.DB_INIT, "en"))) {
			assertEquals("changed", db.database().queryOne(PreparedSql.of("select name from trackers where id = ?", 1),
					r -> r.getString(1)).orElseThrow());
		}
	}
}
