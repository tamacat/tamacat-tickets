/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.admin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.user.UserAccount;

/**
 * Form parameters as Rails casts them into attributes (ActiveModel::Type): the admin screens
 * (T-301) take the same parameters as Redmine's forms, as strings and lists of strings.
 */
public final class Attrs {

	private static final Set<String> FALSE_VALUES = Set.of("0", "f", "false", "off", "F", "FALSE", "OFF");
	private static final Pattern NUMERIC = Pattern.compile("\\A\\s*[+-]?\\d.*", Pattern.DOTALL);

	private final Map<String, ?> params;

	public Attrs(Map<String, ?> params) {
		this.params = params == null ? Map.of() : params;
	}

	/** Only administrators (require_admin). */
	public static void requireAdmin(UserAccount user) {
		if (user == null || !user.admin()) {
			throw new ForbiddenException();
		}
	}

	public boolean has(String key) {
		return params.containsKey(key);
	}

	/** The parameter names in their order. */
	public List<String> keys() {
		return List.copyOf(params.keySet());
	}

	public Object raw(String key) {
		return params.get(key);
	}

	/** The value as a string (null when missing or null). */
	public String string(String key) {
		Object v = params.get(key);
		return v == null ? null : v instanceof Collection<?> c ? (c.isEmpty() ? "" : String.valueOf(c.iterator().next())) : String.valueOf(v);
	}

	/** ActiveModel::Type::Boolean: "" and null are nil; "0", "f", "false", "off" are false; anything else is true. */
	public static Boolean asBool(Object v) {
		if (v == null) {
			return null;
		}
		if (v instanceof Boolean b) {
			return b;
		}
		String s = String.valueOf(v);
		if (s.isEmpty()) {
			return null;
		}
		return !FALSE_VALUES.contains(s);
	}

	public Boolean bool(String key) {
		return asBool(params.get(key));
	}

	/** ActiveModel::Type::Integer: blank strings are nil, else String#to_i (the leading integer, 0 when none). */
	public static Integer asInteger(Object v) {
		if (v == null) {
			return null;
		}
		if (v instanceof Number n) {
			return n.intValue();
		}
		if (v instanceof Boolean b) {
			return b ? 1 : 0;
		}
		String s = String.valueOf(v);
		if (s.isBlank()) {
			return null;
		}
		if (!NUMERIC.matcher(s).matches()) {
			return 0;
		}
		String t = s.strip();
		int i = 0;
		boolean neg = false;
		if (t.charAt(0) == '+' || t.charAt(0) == '-') {
			neg = t.charAt(0) == '-';
			i = 1;
		}
		long n = 0;
		while (i < t.length() && Character.isDigit(t.charAt(i))) {
			n = Math.min(n * 10 + (t.charAt(i++) - '0'), (long) Integer.MAX_VALUE + 1);
		}
		return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, neg ? -n : n));
	}

	public Integer integer(String key) {
		return asInteger(params.get(key));
	}

	/** A list parameter (a single value becomes a list of one). */
	public List<String> list(String key) {
		Object v = params.get(key);
		List<String> out = new ArrayList<>();
		if (v instanceof Collection<?> c) {
			c.forEach(x -> out.add(x == null ? null : String.valueOf(x)));
		} else if (v != null) {
			out.add(String.valueOf(v));
		}
		return out;
	}

	/** Ids from a list parameter, blanks dropped (Rails' collection_singular_ids=). */
	public List<Long> ids(String key) {
		List<Long> out = new ArrayList<>();
		for (String s : list(key)) {
			Integer i = asInteger(s);
			if (i != null && !out.contains(i.longValue())) {
				out.add(i.longValue());
			}
		}
		return out;
	}

	/** A nested hash parameter. */
	@SuppressWarnings("unchecked")
	public Map<String, Object> map(String key) {
		Object v = params.get(key);
		return v instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
	}

	/** String#strip as Rails' normalizes do not apply here: the value as given. */
	public static String lower(String s) {
		return s == null ? null : s.toLowerCase(Locale.ROOT);
	}
}
