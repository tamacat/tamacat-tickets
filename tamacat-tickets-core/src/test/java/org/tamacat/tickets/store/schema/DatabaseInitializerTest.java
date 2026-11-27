/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.store.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.dialect.SqlDialect;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.security.RedminePassword;

class DatabaseInitializerTest {

	private static final Instant NOW = Instant.parse("2026-11-28T01:02:03.456789123Z");

	private PooledDatabase pdb;
	private Database db;

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of(
				"db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "db.user", "sa")), "db", "init");
		db = pdb.database();
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private DatabaseInitializer initializer() {
		return new DatabaseInitializer(db, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	private long count(String table) {
		return db.queryOne(PreparedSql.of("select count(*) from " + table), r -> r.getLong(1)).orElseThrow();
	}

	private String string(String sql, Object... values) {
		return db.queryOne(PreparedSql.of(sql, values), r -> r.getString(1)).orElseThrow();
	}

	@Test
	void bundledSchemaHas60TablesAnd327Migrations() {
		List<String> ddl = RedmineSchema.createTables(SqlDialect.MYSQL);
		assertEquals(64, ddl.size(), "60 tables and 4 foreign keys");
		assertEquals("ALTER TABLE `oauth_access_tokens` ADD CONSTRAINT `fk_rails_ee63f25419` FOREIGN KEY"
				+ " (`resource_owner_id`) REFERENCES `users` (`id`)", ddl.get(63));
		assertTrue(ddl.stream().filter(s -> s.startsWith("CREATE")).noneMatch(s -> s.contains("FOREIGN KEY")));
		List<String> versions = RedmineSchema.migrations();
		assertEquals(327, versions.size());
		assertEquals("20260520164915", versions.get(versions.size() - 1));
		for (String h2 : RedmineSchema.createTables(SqlDialect.H2)) {
			assertFalse(h2.contains("ENGINE=") || h2.contains("CHARACTER SET"), h2);
		}
	}

	@Test
	void createsTheSameRowsAsAFreshRedmineInstall() {
		DatabaseInitializer init = initializer();
		assertFalse(init.hasRedmineTables());
		DatabaseInitializer.Result r = init.initialize("ja", "s3cret!");
		assertEquals(new DatabaseInitializer.Result(60, 327, 185), r);
		assertEquals(60L, db.queryOne(PreparedSql.of("select count(*) from information_schema.tables where table_schema = schema()"),
				row -> row.getLong(1)).orElseThrow());
		assertTrue(init.hasRedmineTables());

		// row counts of a reference install after db:migrate + load_default_data
		Map<String, Long> expected = new LinkedHashMap<>();
		expected.put("ar_internal_metadata", 1L);
		expected.put("email_addresses", 1L);
		expected.put("enumerations", 9L);
		expected.put("issue_statuses", 6L);
		expected.put("queries", 7L);
		expected.put("roles", 5L);
		expected.put("schema_migrations", 327L);
		expected.put("settings", 5L);
		expected.put("trackers", 3L);
		expected.put("users", 4L);
		expected.put("workflows", 144L);
		expected.forEach((table, n) -> assertEquals(n, count(table), table));
		assertEquals(0, count("projects"));

		assertEquals("バグ", string("select name from trackers where id = ?", 1));
		assertEquals("Non member", string("select name from roles where builtin = ?", 1));
		assertEquals("---\n- :view_issues\n- :view_gantt\n- :view_calendar\n- :view_time_entries\n- :view_news\n"
				+ "- :view_documents\n- :view_wiki_pages\n- :view_wiki_edits\n- :view_messages\n- :view_files\n"
				+ "- :browse_repository\n- :view_changesets\n",
				string("select permissions from roles where builtin = ?", 2));
		assertEquals("---\n- '1'\n- '2'\n- '3'\n",
				string("select `value` from settings where name = ?", "default_projects_tracker_ids"));

		// admin: password given, must change it, times are the install time in UTC
		var admin = db.queryOne(PreparedSql.of("select salt, hashed_password, must_change_passwd, admin, created_on"
				+ " from users where login = ?", "admin"),
				row -> new Object[] { row.getString("salt"), row.getString("hashed_password"),
						row.getInt("must_change_passwd"), row.getInt("admin"), row.getInstant("created_on") })
				.orElseThrow();
		assertTrue(RedminePassword.matches((String) admin[0], (String) admin[1], "s3cret!"));
		assertEquals(1, admin[2]);
		assertEquals(1, admin[3]);
		assertEquals(Instant.parse("2026-11-28T01:02:03Z"), admin[4]);
		assertEquals("2026-11-28 01:02:03.456789", string(
				"select formatdatetime(created_at, 'yyyy-MM-dd HH:mm:ss.SSSSSS') from ar_internal_metadata"));
	}

	@Test
	void nextIdsFollowTheDefaultData() {
		initializer().initialize("en", "admin");
		assertEquals("Bug", string("select name from trackers where id = ?", 1));
		long id = db.insertAndGetKey(PreparedSql.of("insert into trackers (name, position, default_status_id)"
				+ " values (?, ?, ?)", "Task", 4, 1));
		assertEquals(4, id);
		long wf = db.insertAndGetKey(PreparedSql.of("insert into workflows (tracker_id, old_status_id, new_status_id,"
				+ " role_id, type) values (?, ?, ?, ?, ?)", 4, 1, 2, 3, "WorkflowTransition"));
		assertEquals(145, wf);
	}

	@Test
	void refusesADatabaseThatHasTablesAndUnknownLanguages() {
		DatabaseInitializer init = initializer();
		assertThrows(IllegalArgumentException.class, () -> init.initialize("fr", "admin"));
		assertFalse(init.hasRedmineTables(), "nothing is created for a bad argument");
		init.initialize("en", "admin");
		IllegalStateException e = assertThrows(IllegalStateException.class, () -> init.initialize("en", "admin"));
		assertTrue(e.getMessage().contains("already has Redmine tables"));
	}
}
