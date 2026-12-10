/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.master.Masters.CustomField;

/**
 * Custom field values as Redmine shows them ({@code format.formatted_value(..., html = false)}
 * and {@code format_object}): values are cast by the field format, unreadable ones dropped, and the
 * values of a multiple field sorted. Dates, booleans and hours are left to the screen's locale.
 */
public final class CustomFieldValues {

	/**
	 * A value to show. {@code type} is {@code text}, {@code date} (ISO), {@code bool} ("1" / "0"),
	 * {@code hours} ("%.2f"), {@code user}, {@code version}, {@code issue}, {@code attachment} or
	 * {@code project}; {@code id} is set for the linked ones.
	 */
	public record Value(String type, String text, Long id) {

		public static Value text(String s) {
			return new Value("text", s, null);
		}
	}

	private static final Pattern INT = Pattern.compile("^\\s*[+-]?\\d+");
	private static final Pattern FLOAT = Pattern.compile("^\\s*[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?");

	private final Database db;

	public CustomFieldValues(Database db) {
		this.db = Objects.requireNonNull(db, "db");
	}

	/** Redmine's change_as_diff (long text: the journal says "updated" with a diff link). */
	public static boolean changeAsDiff(CustomField cf) {
		return "text".equals(cf.fieldFormat());
	}

	/** Redmine's change_no_details (file fields: the journal says "updated"). */
	public static boolean changeNoDetails(CustomField cf) {
		return "attachment".equals(cf.fieldFormat());
	}

	/** Shown below the description across the page ({@code full_width_layout}, long text only). */
	public static boolean fullWidth(CustomField cf) {
		return "text".equals(cf.fieldFormat()) && "1".equals(String.valueOf(cf.formatStore().get("full_width_layout")));
	}

	/** One stored value, or null when Redmine would show nothing for it. */
	public Value format(CustomField cf, String raw) {
		Typed t = cast(cf, raw);
		return t == null ? null : t.value();
	}

	/** The values of a field (several for a multiple field), cast and sorted as Redmine does. */
	public List<Value> formatAll(CustomField cf, List<String> raws) {
		List<Typed> typed = new ArrayList<>();
		for (String raw : raws) {
			Typed t = cast(cf, raw);
			if (t != null) {
				typed.add(t);
			}
		}
		if (typed.size() > 1) {
			typed.sort(Comparator.comparing(Typed::key, CustomFieldValues::compareKeys));
		}
		return typed.stream().map(Typed::value).toList();
	}

	/** A value and what Ruby's {@code sort} compares it by. */
	private record Typed(Value value, Comparable<?> key) {
	}

	@SuppressWarnings({ "unchecked", "rawtypes" })
	private static int compareKeys(Comparable a, Comparable b) {
		return a.compareTo(b);
	}

	private Typed cast(CustomField cf, String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		String format = cf.fieldFormat() == null ? "string" : cf.fieldFormat();
		switch (format) {
		case "int": {
			Matcher m = INT.matcher(raw);
			long v = m.find() ? Long.parseLong(m.group().strip().replace("+", "")) : 0;
			return new Typed(Value.text(String.valueOf(v)), v);
		}
		case "float": {
			Matcher m = FLOAT.matcher(raw);
			double v = m.find() ? Double.parseDouble(m.group().strip()) : 0;
			return new Typed(Value.text(new BigDecimal(v).setScale(2, java.math.RoundingMode.HALF_EVEN).toPlainString()), v);
		}
		case "date": {
			try {
				LocalDate d = LocalDate.parse(raw.strip());
				return new Typed(new Value("date", d.toString(), null), d);
			} catch (DateTimeParseException e) {
				return null;
			}
		}
		case "bool":
			return new Typed(new Value("bool", "1".equals(raw) ? "1" : "0", null), "1".equals(raw) ? 1 : 0);
		case "enumeration":
			return lookup("select name, position from custom_field_enumerations where id = ? and custom_field_id = ?", raw, cf.id(),
					"text", (name, pos) -> pos);
		case "user":
			return db.queryOne(PreparedSql.of("select id, firstname, lastname, login from users where id = ? and type in (?, ?)",
					toLong(raw), "User", "AnonymousUser"), r -> {
						String n = names(r.getString("firstname"), r.getString("lastname"), r.getString("login"));
						return new Typed(new Value("user", n, r.getLong("id")), n.toLowerCase(Locale.ROOT));
					}).orElse(null);
		case "version":
			return db.queryOne(PreparedSql.of("select id, name, effective_date from versions where id = ?", toLong(raw)), r -> {
				LocalDate d = r.getLocalDate("effective_date");
				String name = r.getString("name");
				// Version#<=>: dated ones first by date, then by name and id
				String key = (d == null ? "1" : "0" + d) + "\u0000" + name + "\u0000" + String.format("%019d", r.getLong("id"));
				return new Typed(new Value("version", name, r.getLong("id")), key);
			}).orElse(null);
		case "attachment":
			return db.queryOne(PreparedSql.of("select id, filename from attachments where id = ?", toLong(raw)),
					r -> new Typed(new Value("attachment", r.getString("filename"), r.getLong("id")), r.getLong("id"))).orElse(null);
		default: // string, text, link, list
			return new Typed(Value.text(raw), raw);
		}
	}

	private Typed lookup(String sql, String raw, long cfId, String type, java.util.function.BiFunction<String, Integer, Comparable<?>> key) {
		return db.queryOne(PreparedSql.of(sql, toLong(raw), cfId), r -> new Typed(new Value(type, r.getString("name"), null),
				key.apply(r.getString("name"), r.getInt("position")))).orElse(null);
	}

	/** Ruby's {@code to_i}. */
	static long toLong(String raw) {
		Matcher m = INT.matcher(raw == null ? "" : raw);
		return m.find() ? Long.parseLong(m.group().strip().replace("+", "")) : 0;
	}

	/** "Firstname Lastname" (default {@code user_format}), or the login. */
	public static String names(String first, String last, String login) {
		String n = ((first == null ? "" : first) + " " + (last == null ? "" : last)).strip();
		return n.isEmpty() ? (login == null ? "" : login) : n;
	}
}
