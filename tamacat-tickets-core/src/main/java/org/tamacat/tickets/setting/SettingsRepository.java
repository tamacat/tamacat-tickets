/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.setting;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.yaml.RubyYaml;
import org.tamacat.tickets.yaml.UnsupportedYamlException;

/**
 * Reads Redmine's {@code settings} table (COMPATIBILITY.md 4.4). A setting without a row has
 * Redmine's default (its {@code config/settings.yml}); the defaults used here are listed with
 * each getter. Serialized settings are YAML ({@link RubyYaml}).
 * <p>
 * Read on each call for now; caching with {@code updated_on} comes with the settings screen
 * (DESIGN.md 4.6).
 */
public final class SettingsRepository {

	private static final Logger LOG = LoggerFactory.getLogger(SettingsRepository.class);

	private final SqlOperations db;

	/**
	 * @param db the database, or a transaction to read the settings with its connection (a
	 *           transaction that needs a second connection can wait for the pool, T-309)
	 */
	public SettingsRepository(SqlOperations db) {
		this.db = Objects.requireNonNull(db, "db");
	}

	/** The stored text, or empty when the setting has no row. */
	public Optional<String> raw(String name) {
		return db.queryOne(PreparedSql.of("select `value` from settings where name = ?", name), r -> r.getString(1))
				.map(v -> v == null ? "" : v);
	}

	public int getInt(String name, int defaultValue) {
		return raw(name).map(v -> {
			try {
				return Integer.parseInt(v.strip());
			} catch (NumberFormatException e) {
				return defaultValue; // Redmine's to_i would give 0 for garbage; keep the default instead
			}
		}).orElse(defaultValue);
	}

	/** A serialized list of strings; the default when unset or unreadable. */
	public List<String> getStringList(String name, List<String> defaultValue) {
		Optional<String> v = raw(name);
		if (v.isEmpty() || v.get().isBlank()) {
			return defaultValue;
		}
		try {
			if (RubyYaml.load(v.get()) instanceof List<?> list) {
				List<String> result = new ArrayList<>();
				list.forEach(x -> result.add(String.valueOf(x)));
				return List.copyOf(result);
			}
		} catch (UnsupportedYamlException e) {
			LOG.warn("Setting {} is not readable: {}", name, e.getMessage());
		}
		return defaultValue;
	}

	/** {@code password_min_length}, default 8. */
	public int passwordMinLength() {
		return getInt("password_min_length", 8);
	}

	/** {@code password_required_char_classes} (uppercase, lowercase, digits, special_chars), default none. */
	public List<String> passwordRequiredCharClasses() {
		return getStringList("password_required_char_classes", List.of());
	}

	/** {@code password_max_age} in days, default 0 (no limit). */
	public int passwordMaxAge() {
		return getInt("password_max_age", 0);
	}
}
