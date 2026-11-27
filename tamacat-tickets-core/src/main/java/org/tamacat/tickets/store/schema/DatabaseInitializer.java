/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.store.schema;

import java.time.Clock;
import java.util.List;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.dialect.SqlDialect;

/**
 * Creates a new database with the same tables, {@code schema_migrations} and default data as
 * a new Redmine 7.0.3 install (ROADMAP.md T-004). The result can be opened by Redmine 7.0.3
 * as well as by tamacat-tickets.
 * <p>
 * Refuses to run on a database that already has Redmine tables. MySQL commits each CREATE
 * TABLE on its own, so a failure during table creation leaves a partial schema: drop and
 * re-create the database before trying again. The rows are inserted in one transaction.
 */
public final class DatabaseInitializer {

	private static final Logger LOG = LoggerFactory.getLogger(DatabaseInitializer.class);

	private final Database db;
	private final Clock clock;

	public DatabaseInitializer(Database db) {
		this(db, Clock.systemUTC());
	}

	public DatabaseInitializer(Database db, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	/** What {@link #initialize(String, String)} created. */
	public record Result(int tables, int migrations, int rows) {
	}

	/** True when the database already has Redmine tables (checked by {@code schema_migrations} and {@code users}). */
	public boolean hasRedmineTables() {
		return db.queryOne(PreparedSql.of("select count(*) from information_schema.tables"
				+ " where table_schema = schema() and lower(table_name) in (?, ?)", "schema_migrations", "users"),
				r -> r.getInt(1)).orElse(0) > 0;
	}

	/**
	 * @param language      language of the display names (see {@link DefaultData#LANGUAGES})
	 * @param adminPassword the password of the {@code admin} user, who must change it at first login
	 */
	public Result initialize(String language, String adminPassword) {
		// validate the arguments before creating anything
		List<PreparedSql> rows = DefaultData.statements(language, adminPassword, clock.instant());
		if (hasRedmineTables()) {
			throw new IllegalStateException("The database already has Redmine tables; initialize only an empty database");
		}
		List<String> ddl = RedmineSchema.createTables(db.dialect());
		for (String stmt : ddl) {
			db.update(PreparedSql.of(stmt));
		}
		int tables = (int) ddl.stream().filter(s -> s.startsWith("CREATE TABLE")).count();
		List<String> versions = RedmineSchema.migrations();
		db.inTransaction(tx -> {
			tx.batch("insert into schema_migrations (version) values (?)",
					versions.stream().map(v -> List.of(BindValue.of(v))).toList());
			for (PreparedSql row : rows) {
				tx.update(row);
			}
			return null;
		});
		if (db.dialect() == SqlDialect.H2) {
			restartH2Identities();
		}
		LOG.info("Created a Redmine {} database: {} tables, {} migrations, {} rows of default data ({})",
				RedmineSchema.VERSION, tables, versions.size(), rows.size(), language);
		return new Result(tables, versions.size(), rows.size());
	}

	/**
	 * H2 does not move an identity column past explicitly inserted ids (MySQL's AUTO_INCREMENT
	 * does), so the next generated id would collide with the default data.
	 */
	private void restartH2Identities() {
		List<String> tables = db.queryList(PreparedSql.of("select table_name from information_schema.columns"
				+ " where table_schema = schema() and column_name = ? and is_identity = ?", "id", "YES"),
				r -> r.getString(1));
		for (String table : tables) {
			long next = db.queryOne(PreparedSql.of("select coalesce(max(id), 0) + 1 from `" + table + "`"),
					r -> r.getLong(1)).orElse(1L);
			if (next > 1) {
				db.update(PreparedSql.of("alter table `" + table + "` alter column id restart with " + next));
			}
		}
	}
}
