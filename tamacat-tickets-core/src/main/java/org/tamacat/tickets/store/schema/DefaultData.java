/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.store.schema;

import java.io.IOException;
import java.io.StringReader;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.security.RedminePassword;

/**
 * The rows a new Redmine 7.0.3 database holds after {@code rake db:migrate} and
 * {@code rake redmine:load_default_data}: the admin user, the built-in groups, users and roles,
 * three roles, trackers, statuses, priorities, activities, workflows, the default queries and
 * a few settings (COMPATIBILITY.md 3).
 * <p>
 * {@code default-data.sql} was generated from reference installs in English and Japanese, which
 * differ only in display names. Each {@code {{key}}} in it becomes a bound parameter:
 * <ul>
 * <li>{@code now} / {@code now6}: the install time in seconds / microseconds (UTC)</li>
 * <li>{@code admin.salt} / {@code admin.hashed_password}: the admin password</li>
 * <li>other keys: display names from {@code default-data-<language>.properties}</li>
 * </ul>
 */
public final class DefaultData {

	/** Languages that have a name file. */
	public static final Set<String> LANGUAGES = Set.of("en", "ja");

	private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([a-z0-9_.]+)}}");

	private DefaultData() {
	}

	/** The INSERT statements, with their values bound. */
	public static List<PreparedSql> statements(String language, String adminPassword, Instant now) {
		Objects.requireNonNull(adminPassword, "adminPassword");
		Map<String, Object> values = values(language, adminPassword, now);
		List<PreparedSql> result = new ArrayList<>();
		for (String stmt : SqlScript.split(RedmineSchema.resource("default-data.sql"))) {
			result.add(bind(stmt, values));
		}
		return result;
	}

	static PreparedSql bind(String stmt, Map<String, Object> values) {
		Matcher m = PLACEHOLDER.matcher(stmt);
		StringBuilder sql = new StringBuilder();
		List<Object> binds = new ArrayList<>();
		while (m.find()) {
			String key = m.group(1);
			if (!values.containsKey(key)) {
				throw new IllegalStateException("No value for {{" + key + "}} in default-data.sql");
			}
			binds.add(values.get(key));
			m.appendReplacement(sql, "?");
		}
		m.appendTail(sql);
		return PreparedSql.of(sql.toString(), binds.toArray());
	}

	private static Map<String, Object> values(String language, String adminPassword, Instant now) {
		String lang = language == null ? "" : language.toLowerCase(Locale.ROOT);
		if (!LANGUAGES.contains(lang)) {
			throw new IllegalArgumentException("Unsupported language for the default data: " + language
					+ " (supported: " + LANGUAGES + ")");
		}
		Properties names = new Properties();
		try {
			names.load(new StringReader(RedmineSchema.resource("default-data-" + lang + ".properties")));
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
		java.util.HashMap<String, Object> values = new java.util.HashMap<>();
		for (String key : names.stringPropertyNames()) {
			values.put(key, names.getProperty(key));
		}
		values.put("now", now.truncatedTo(ChronoUnit.SECONDS));
		values.put("now6", now.truncatedTo(ChronoUnit.MICROS));
		RedminePassword.Stored admin = RedminePassword.create(adminPassword);
		values.put("admin.salt", admin.salt());
		values.put("admin.hashed_password", admin.hashedPassword());
		return values;
	}
}
