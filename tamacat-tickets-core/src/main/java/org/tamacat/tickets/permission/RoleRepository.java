/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.permission;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.yaml.RubySymbol;
import org.tamacat.tickets.yaml.RubyYaml;
import org.tamacat.tickets.yaml.UnsupportedYamlException;

/** Reads {@code roles}, with the YAML of {@code permissions} and {@code settings}. */
public final class RoleRepository {

	private static final Logger LOG = LoggerFactory.getLogger(RoleRepository.class);
	/** Redmine's lenient reading of {@code roles.permissions}: every ":name" (COMPATIBILITY.md 4.1). */
	private static final Pattern SYMBOL = Pattern.compile(":([a-z0-9_]+)");

	private final Database db;

	public RoleRepository(Database db) {
		this.db = Objects.requireNonNull(db, "db");
	}

	/** All roles by id. */
	public Map<Long, Role> findAll() {
		Map<Long, Role> roles = new LinkedHashMap<>();
		for (Role r : db.queryList(PreparedSql.of("select id, name, builtin, permissions, issues_visibility,"
				+ " users_visibility, time_entries_visibility, settings from roles order by id"), row -> map(
						row.getLong("id"), row.getString("name"), row.getInt("builtin"), row.getString("permissions"),
						row.getString("issues_visibility"), row.getString("users_visibility"),
						row.getString("time_entries_visibility"), row.getString("settings")))) {
			roles.put(r.id(), r);
		}
		return roles;
	}

	static Role map(long id, String name, int builtin, String permissions, String issuesVisibility, String usersVisibility,
			String timeEntriesVisibility, String settings) {
		Map<String, String> allTrackers = new LinkedHashMap<>();
		Map<String, List<Long>> trackerIds = new LinkedHashMap<>();
		if (settings != null && !settings.isBlank()) {
			try {
				if (RubyYaml.load(settings) instanceof Map<?, ?> s) {
					if (s.get("permissions_all_trackers") instanceof Map<?, ?> m) {
						m.forEach((k, v) -> allTrackers.put(key(k), v == null ? "" : String.valueOf(v)));
					}
					if (s.get("permissions_tracker_ids") instanceof Map<?, ?> m) {
						m.forEach((k, v) -> {
							List<Long> ids = new ArrayList<>();
							if (v instanceof List<?> list) {
								for (Object o : list) {
									try {
										ids.add(Long.parseLong(String.valueOf(o).strip()));
									} catch (NumberFormatException e) {
										// Redmine's to_i ignores blanks
									}
								}
							}
							trackerIds.put(key(k), List.copyOf(ids));
						});
					}
				}
			} catch (UnsupportedYamlException e) {
				LOG.warn("roles.settings of role {} is not readable: {}", id, e.getMessage());
			}
		}
		return new Role(id, name, builtin, permissions(permissions), issuesVisibility == null ? "default" : issuesVisibility,
				usersVisibility, timeEntriesVisibility, Map.copyOf(allTrackers), Map.copyOf(trackerIds));
	}

	private static String key(Object k) {
		return k instanceof RubySymbol s ? s.name() : String.valueOf(k);
	}

	/** The permission names; read like Redmine, which takes every ":name" in the text. */
	static Set<String> permissions(String yaml) {
		Set<String> result = new LinkedHashSet<>();
		if (yaml == null) {
			return result;
		}
		Matcher m = SYMBOL.matcher(yaml);
		while (m.find()) {
			result.add(m.group(1));
		}
		return Set.copyOf(result);
	}
}
