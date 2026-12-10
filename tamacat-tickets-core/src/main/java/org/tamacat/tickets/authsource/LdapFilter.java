/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.authsource;

/**
 * The additional filter of an auth source ({@code auth_sources.filter}), checked as Redmine does
 * with Net::LDAP::Filter.construct: an RFC 4515 filter, with or without the outer parentheses.
 */
public final class LdapFilter {

	private final String s;
	private int i;

	private LdapFilter(String s) {
		this.s = s;
	}

	/** The filter in parentheses, or null when it is not a valid filter. Blank gives "". */
	public static String normalize(String filter) {
		if (filter == null || filter.isBlank()) {
			return "";
		}
		String f = filter.strip();
		if (!f.startsWith("(")) {
			f = "(" + f + ")";
		}
		LdapFilter p = new LdapFilter(f);
		try {
			p.filter();
			return p.i == f.length() ? f : null;
		} catch (IllegalArgumentException | IndexOutOfBoundsException e) {
			return null;
		}
	}

	private void filter() {
		expect('(');
		char c = s.charAt(i);
		if (c == '&' || c == '|') {
			i++;
			int n = 0;
			while (s.charAt(i) == '(') {
				filter();
				n++;
			}
			if (n == 0) {
				throw new IllegalArgumentException("empty");
			}
		} else if (c == '!') {
			i++;
			filter();
		} else {
			item();
		}
		expect(')');
	}

	/** attr [:dn][:rule] op value; op one of = ~= >= <= := */
	private void item() {
		int start = i;
		while (i < s.length() && (Character.isLetterOrDigit(s.charAt(i)) || "-.;:".indexOf(s.charAt(i)) >= 0)) {
			if (s.charAt(i) == ':' && s.charAt(i + 1) == '=') {
				break;
			}
			i++;
		}
		if (i == start) {
			throw new IllegalArgumentException("attribute");
		}
		char c = s.charAt(i);
		if (c == '~' || c == '>' || c == '<' || c == ':') {
			i++;
		}
		expect('=');
		// value: anything but unescaped parentheses; \xx escapes
		while (s.charAt(i) != ')') {
			char v = s.charAt(i);
			if (v == '(') {
				throw new IllegalArgumentException("value");
			}
			if (v == '\\') {
				if (!isHex(s.charAt(i + 1)) || !isHex(s.charAt(i + 2))) {
					throw new IllegalArgumentException("escape");
				}
				i += 3;
			} else {
				i++;
			}
		}
	}

	private static boolean isHex(char c) {
		return Character.digit(c, 16) >= 0;
	}

	private void expect(char c) {
		if (s.charAt(i) != c) {
			throw new IllegalArgumentException("expected " + c);
		}
		i++;
	}
}
