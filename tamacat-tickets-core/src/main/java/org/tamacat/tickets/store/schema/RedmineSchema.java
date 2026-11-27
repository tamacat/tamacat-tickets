/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.store.schema;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.tamacat.sql.dialect.SqlDialect;

/**
 * The Redmine 7.0.3 schema bundled as resources under {@code db/redmine/7.0.3/}:
 * <ul>
 * <li>{@code schema-mysql.sql}: {@code mysqldump --no-data} of a fresh install (60 tables)</li>
 * <li>{@code schema_migrations.txt}: the 327 migration versions</li>
 * <li>{@code default-data.sql} and {@code default-data-<lang>.properties}: see {@link DefaultData}</li>
 * </ul>
 * tamacat-tickets runs this DDL only to create a new database; it never changes the tables of
 * an existing Redmine database (DESIGN.md 4.1).
 */
public final class RedmineSchema {

	public static final String VERSION = "7.0.3";
	static final String BASE = "db/redmine/" + VERSION + "/";

	/** Table options after the closing parenthesis: {@code ENGINE=InnoDB DEFAULT CHARSET=... COLLATE=...}. */
	private static final Pattern TABLE_OPTIONS = Pattern.compile("\\)\\s*ENGINE=[^)]*$");
	/** Column-level {@code CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci}. */
	private static final Pattern COLUMN_CHARSET = Pattern.compile("\\s+CHARACTER SET \\w+(\\s+COLLATE \\w+)?");

	private RedmineSchema() {
	}

	/** The table name of a CREATE TABLE statement. */
	private static final Pattern TABLE_NAME = Pattern.compile("^CREATE TABLE `(\\w+)`", Pattern.CASE_INSENSITIVE);
	/** A foreign key line inside CREATE TABLE. */
	private static final Pattern FOREIGN_KEY = Pattern.compile("^\\s*(CONSTRAINT `\\w+` FOREIGN KEY .*?),?$");

	/**
	 * The DDL for the dialect: the CREATE TABLE statements in dump order, then one
	 * {@code ALTER TABLE ... ADD CONSTRAINT} per foreign key. mysqldump relies on
	 * {@code FOREIGN_KEY_CHECKS=0} to create a table before the one it references; adding the
	 * foreign keys last needs no session setting. The constraint names are kept.
	 */
	public static List<String> createTables(SqlDialect dialect) {
		List<String> creates = new ArrayList<>();
		List<String> foreignKeys = new ArrayList<>();
		for (String stmt : SqlScript.split(resource("schema-mysql.sql"))) {
			Matcher name = TABLE_NAME.matcher(stmt);
			if (!name.find()) {
				throw new IllegalStateException("Unexpected statement in schema-mysql.sql: "
						+ stmt.substring(0, Math.min(40, stmt.length())));
			}
			List<String> lines = new ArrayList<>();
			for (String line : stmt.split("\n")) {
				Matcher fk = FOREIGN_KEY.matcher(line);
				if (fk.matches()) {
					foreignKeys.add("ALTER TABLE `" + name.group(1) + "` ADD " + fk.group(1));
				} else {
					lines.add(line);
				}
			}
			// the line before the closing parenthesis must not end with a comma
			int close = lines.size() - 1;
			String last = lines.get(close - 1);
			if (last.endsWith(",")) {
				lines.set(close - 1, last.substring(0, last.length() - 1));
			}
			String create = String.join("\n", lines);
			creates.add(dialect == SqlDialect.H2 ? toH2(create) : create);
		}
		creates.addAll(foreignKeys);
		return creates;
	}

	/**
	 * Converts a MySQL CREATE TABLE of the dump to H2 (MySQL mode): drops the table options and
	 * the column character sets. H2 then compares case-sensitively where MySQL does not
	 * ({@code utf8mb4_0900_ai_ci}); queries lower both sides explicitly (DESIGN.md 4.1).
	 */
	static String toH2(String createTable) {
		String s = TABLE_OPTIONS.matcher(createTable).replaceFirst(")");
		return COLUMN_CHARSET.matcher(s).replaceAll("");
	}

	/** The {@code schema_migrations.version} values of Redmine 7.0.3. */
	public static List<String> migrations() {
		return resource("schema_migrations.txt").lines().map(String::strip).filter(l -> !l.isEmpty()).toList();
	}

	static String resource(String name) {
		try (InputStream in = RedmineSchema.class.getClassLoader().getResourceAsStream(BASE + name)) {
			if (in == null) {
				throw new IllegalStateException("Missing resource: " + BASE + name);
			}
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new IllegalStateException("Cannot read resource: " + BASE + name, e);
		}
	}
}
