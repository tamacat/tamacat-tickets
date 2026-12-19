/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.setting.SettingsRepository;

/**
 * How users' names are shown and sorted: Redmine's {@code user_format} setting
 * ({@code User::USER_FORMATS}, COMPATIBILITY.md C-04). Every name shown goes through this class.
 * <p>
 * An instance holds the format read once from the settings: get one with {@link #of} before a
 * query and use it in the row mapper (a query inside a mapper would need a second connection).
 */
public final class UserNames {

	private enum Format {
		FIRSTNAME_LASTNAME("firstname", "lastname"),
		FIRSTNAME_LASTINITIAL("firstname", "lastname"),
		FIRSTINITIAL_LASTNAME("firstname", "lastname"),
		FIRSTNAME("firstname"),
		LASTNAME_FIRSTNAME("lastname", "firstname"),
		LASTNAMEFIRSTNAME("lastname", "firstname"),
		LASTNAME_COMMA_FIRSTNAME("lastname", "firstname"),
		LASTNAME("lastname"),
		USERNAME("login");

		/** {@code :order} without the id. */
		private final List<String> order;

		Format(String... order) {
			this.order = List.of(order);
		}
	}

	private static final Map<String, Format> FORMATS = Map.of(
			"firstname_lastname", Format.FIRSTNAME_LASTNAME,
			"firstname_lastinitial", Format.FIRSTNAME_LASTINITIAL,
			"firstinitial_lastname", Format.FIRSTINITIAL_LASTNAME,
			"firstname", Format.FIRSTNAME,
			"lastname_firstname", Format.LASTNAME_FIRSTNAME,
			"lastnamefirstname", Format.LASTNAMEFIRSTNAME,
			"lastname_comma_firstname", Format.LASTNAME_COMMA_FIRSTNAME,
			"lastname", Format.LASTNAME,
			"username", Format.USERNAME);

	/** Ruby's {@code /(([[:alpha:]])[[:alpha:]]*\.?)/}. */
	private static final Pattern WORD = Pattern.compile("(\\p{IsAlphabetic})\\p{IsAlphabetic}*\\.?");

	private final Format format;

	private UserNames(Format format) {
		this.format = format;
	}

	/** The format of the {@code user_format} setting (default {@code firstname_lastname}). */
	public static UserNames of(SqlOperations db) {
		return ofFormat(new SettingsRepository(db).raw("user_format").orElse(null));
	}

	/** A format by its name; unknown ones are {@code firstname_lastname}, as {@code User.name_formatter}. */
	public static UserNames ofFormat(String name) {
		return new UserNames(name == null ? Format.FIRSTNAME_LASTNAME : FORMATS.getOrDefault(name, Format.FIRSTNAME_LASTNAME));
	}

	/**
	 * {@code User#name}. When the format gives nothing (Redmine requires both names, but imported
	 * rows may lack them) the login is shown. A row without a login is the anonymous user or a
	 * group: its name is stored in {@code lastname} and does not depend on the format.
	 */
	public String name(String firstname, String lastname, String login) {
		String first = nz(firstname);
		String last = nz(lastname);
		if (nz(login).isEmpty() || (first.isBlank() && last.isBlank())) {
			String n = (first + " " + last).strip();
			return n.isEmpty() ? nz(login) : n;
		}
		String n = switch (format) {
			case FIRSTNAME_LASTNAME -> first + " " + last;
			case FIRSTNAME_LASTINITIAL -> first + " " + (last.isEmpty() ? "" : Character.toString(last.codePointAt(0))) + ".";
			case FIRSTINITIAL_LASTNAME -> WORD.matcher(first).replaceAll("$1.") + " " + last;
			case FIRSTNAME -> first;
			case LASTNAME_FIRSTNAME -> last + " " + first;
			case LASTNAMEFIRSTNAME -> last + first;
			case LASTNAME_COMMA_FIRSTNAME -> last + ", " + first;
			case LASTNAME -> last;
			case USERNAME -> login;
		};
		n = n.strip();
		return n.isEmpty() ? login : n;
	}

	/** {@code Principal#name}: a user's name by the format; the others (groups, Anonymous) have theirs in {@code lastname}. */
	public String principal(String type, String firstname, String lastname, String login) {
		return "User".equals(type) ? name(firstname, lastname, login) : nz(lastname);
	}

	/** {@code User.fields_for_order_statement}: the columns to sort users by, of this table (or alias). */
	public List<String> order(String table) {
		List<String> columns = new ArrayList<>();
		format.order.forEach(c -> columns.add(table + "." + c));
		columns.add(table + ".id");
		return columns;
	}

	/** {@link #order} without regard to case, whatever the collation (not for {@code select distinct}). */
	public List<String> orderIgnoreCase(String table) {
		return ignoreCase(order(table), table);
	}

	/** {@code Principal.fields_for_order_statement} (users before groups), as an ORDER BY list. */
	public String principalOrder(String table) {
		return table + ".type DESC, " + String.join(", ", principalColumns(table));
	}

	/** {@link #principalOrder} without regard to case, whatever the collation (not for {@code select distinct}). */
	public String principalOrderIgnoreCase(String table) {
		return table + ".type DESC, " + String.join(", ", ignoreCase(principalColumns(table), table));
	}

	private List<String> principalColumns(String table) {
		Set<String> columns = new LinkedHashSet<>();
		format.order.forEach(c -> columns.add(table + "." + c));
		columns.add(table + ".lastname"); // a group's name
		columns.add(table + ".id");
		return List.copyOf(columns);
	}

	/**
	 * {@code Principal#<=>}: users before groups, then by the name shown. Redmine sorts the lists
	 * to choose from (assignees, watchers, who spent the time) and the members box this way; lists
	 * it reads with {@code sorted} are in {@link #order} or {@link #principalOrder} instead.
	 */
	public static <T> Comparator<T> byName(Predicate<T> group, Function<T, String> name) {
		return Comparator.comparing((T x) -> group.test(x)).thenComparing(x -> foldCase(name.apply(x)));
	}

	/** What Ruby's {@code casecmp} compares: only the case of ASCII letters is ignored. */
	public static String foldCase(String s) {
		StringBuilder b = new StringBuilder(nz(s));
		for (int i = 0; i < b.length(); i++) {
			char c = b.charAt(i);
			if (c >= 'A' && c <= 'Z') {
				b.setCharAt(i, (char) (c + 32));
			}
		}
		return b.toString();
	}

	private static List<String> ignoreCase(List<String> columns, String table) {
		return columns.stream().map(c -> c.equals(table + ".id") ? c : "lower(" + c + ")").toList();
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}
}
