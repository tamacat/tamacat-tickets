/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web;

import java.util.Map;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;

/**
 * Rails' {@code errors.full_messages} from field errors (a field and a message key): "Subject
 * cannot be blank", "題名を入力してください". The messages are tamacat-tickets' own (in the
 * user's language), not Redmine's translations. Used by the REST API and the imports (T-502).
 */
public final class ErrorMessages {

	private static final Pattern LEADING_INT = Pattern.compile("\\A\\s*([+-]?\\d{1,18})");

	private ErrorMessages() {
	}

	/** One full message. */
	public static String full(Database db, String lang, String field, String key) {
		return full(db, lang, field, key, null);
	}

	/** One full message; the label {@code labelPrefix + field} (e.g. "admin.field.login") first when given. */
	public static String full(Database db, String lang, String field, String key, String labelPrefix) {
		if (field != null) {
			field = field.replaceFirst("#\\d+$", ""); // a second message of the field ("project_id#2")
		}
		String message = Messages.get(lang, key);
		if (field == null || field.equals("base") || key.startsWith("error.password.")) {
			return message; // the password messages are sentences of their own
		}
		String label;
		if (field.startsWith("custom_field_values.")) {
			Matcher m = LEADING_INT.matcher(field.substring("custom_field_values.".length()));
			long id = m.find() ? Long.parseLong(m.group(1)) : 0;
			label = db.queryOne(PreparedSql.of("select name from custom_fields where id = ?", id), r -> r.getString(1)).orElse(field);
		} else {
			String name = field.endsWith("_id") ? field.substring(0, field.length() - 3) : field;
			StringBuilder camel = new StringBuilder();
			for (String part : name.split("_")) {
				camel.append(camel.isEmpty() ? part : part.isEmpty() ? "" : Character.toUpperCase(part.charAt(0)) + part.substring(1));
			}
			String preferred = labelPrefix == null ? null : Messages.get(lang, labelPrefix + name);
			String found = preferred != null && !preferred.equals(labelPrefix + name) ? preferred : Messages.get(lang, "field." + camel);
			label = !found.equals("field." + camel) && !found.equals(labelPrefix + name) ? found
					: Character.toUpperCase(name.charAt(0)) + name.substring(1).replace('_', ' '); // humanize
		}
		// Rails' "%{attribute} %{message}" (Redmine's ja.yml has no errors.format: a space in Japanese too)
		return label + " " + message;
	}

	/** All the messages, one per line ({@code full_messages.join("\n")}). */
	public static String join(Database db, String lang, Map<String, String> errors) {
		return join(db, lang, errors, null);
	}

	/** All the messages with the labels of {@code labelPrefix} first (see {@link #full(Database, String, String, String, String)}). */
	public static String join(Database db, String lang, Map<String, String> errors, String labelPrefix) {
		StringJoiner j = new StringJoiner("\n");
		errors.forEach((field, key) -> j.add(full(db, lang, field, key, labelPrefix)));
		return j.toString();
	}
}
