/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.store.schema;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.config.AppConfig;

/**
 * Compares {@code schema_migrations} with the 327 migrations of Redmine 7.0.3 (DESIGN.md 4.2):
 * <ul>
 * <li>same set: {@link SchemaStatus.Mode#NORMAL}</li>
 * <li>Redmine 7.0.3 migrations missing (an older Redmine): {@link SchemaStatus.Mode#UNSUPPORTED}</li>
 * <li>extra migrations (a newer Redmine, or a plugin: {@code <number>-<plugin>}):
 * {@link SchemaStatus.Mode#READ_ONLY}, unless every extra one belongs to a plugin listed in
 * {@code schema.ignored-plugins}</li>
 * <li>no Redmine tables: {@link SchemaStatus.Mode#EMPTY}</li>
 * </ul>
 * Missing migrations take precedence over extra ones. Reads only; never changes the database.
 */
public final class SchemaCheck {

	private static final Logger LOG = LoggerFactory.getLogger(SchemaCheck.class);

	/** Configuration key: comma-separated plugin names whose migrations are ignored. */
	public static final String IGNORED_PLUGINS = "schema.ignored-plugins";

	/** Redmine plugin migrations are stored as {@code <number>-<plugin name>}. */
	private static final Pattern PLUGIN_MIGRATION = Pattern.compile("^\\d+-([A-Za-z0-9_]+)$");

	private final Set<String> ignoredPlugins;

	public SchemaCheck(Set<String> ignoredPlugins) {
		Set<String> lower = new LinkedHashSet<>();
		for (String p : Objects.requireNonNull(ignoredPlugins, "ignoredPlugins")) {
			lower.add(p.strip().toLowerCase(Locale.ROOT));
		}
		lower.remove("");
		this.ignoredPlugins = Set.copyOf(lower);
	}

	public static SchemaCheck fromConfig(AppConfig config) {
		return new SchemaCheck(new LinkedHashSet<>(Arrays.asList(config.get(IGNORED_PLUGINS, "").split(","))));
	}

	/** Checks the database and logs the result. */
	public SchemaStatus check(Database db) {
		SchemaStatus status = hasMigrationsTable(db) ? compare(versions(db)) : new SchemaStatus(
				SchemaStatus.Mode.EMPTY, List.of(), List.of(), List.of());
		switch (status.mode()) {
			case NORMAL -> LOG.info("[{}] {}", db.name(), status.message());
			case READ_ONLY -> LOG.warn("[{}] {}", db.name(), status.message());
			case EMPTY -> LOG.warn("[{}] {}", db.name(), status.message()); // fatal unless db.init creates it
			default -> LOG.error("[{}] {}", db.name(), status.message());
		}
		return status;
	}

	/** Compares the versions found in {@code schema_migrations}. */
	public SchemaStatus compare(Set<String> versions) {
		Set<String> expected = new TreeSet<>(RedmineSchema.migrations());
		List<String> missing = new ArrayList<>();
		for (String v : expected) {
			if (!versions.contains(v)) {
				missing.add(v);
			}
		}
		List<String> extra = new ArrayList<>();
		List<String> ignored = new ArrayList<>();
		for (String v : new TreeSet<>(versions)) {
			if (expected.contains(v)) {
				continue;
			}
			Matcher m = PLUGIN_MIGRATION.matcher(v);
			if (m.matches() && ignoredPlugins.contains(m.group(1).toLowerCase(Locale.ROOT))) {
				ignored.add(v);
			} else {
				extra.add(v);
			}
		}
		SchemaStatus.Mode mode = !missing.isEmpty() ? SchemaStatus.Mode.UNSUPPORTED
				: !extra.isEmpty() ? SchemaStatus.Mode.READ_ONLY
				: SchemaStatus.Mode.NORMAL;
		return new SchemaStatus(mode, missing, extra, ignored);
	}

	private static boolean hasMigrationsTable(Database db) {
		return db.queryOne(PreparedSql.of("select count(*) from information_schema.tables"
				+ " where table_schema = schema() and lower(table_name) = ?", "schema_migrations"),
				r -> r.getInt(1)).orElse(0) > 0;
	}

	private static Set<String> versions(Database db) {
		return new TreeSet<>(db.queryList(PreparedSql.of("select version from schema_migrations"),
				r -> r.getString(1)));
	}
}
