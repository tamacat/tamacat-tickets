/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.yaml;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What Psych's {@code ScalarScanner#tokenize} (Psych 5.3) makes of a plain scalar: the same
 * regular expressions, with Ruby's semantics ({@code ^} / {@code $} match at every line,
 * {@code match?} searches anywhere).
 * <p>
 * Floats, times and dates are {@link Kind#OTHER}: RubyYaml does not model them.
 */
final class ScalarScanner {

	enum Kind { STRING, NULL, BOOLEAN, INTEGER, SYMBOL, OTHER }

	record Token(Kind kind, Object value) {
	}

	private static final int F = Pattern.MULTILINE | Pattern.UNIX_LINES;
	private static final int FI = F | Pattern.CASE_INSENSITIVE;

	private static final Pattern STRINGISH = Pattern.compile(
			"^[^\\d.:-]?[\\p{IsAlphabetic}_\\s!@#$%\\^&*(){}<>|/\\\\~;=]+", F);
	private static final Pattern NOT_YTONF = Pattern.compile("^[^ytonf~]", FI);
	private static final Pattern NULL = Pattern.compile("^null$", FI);
	private static final Pattern TRUE = Pattern.compile("^(yes|true|on)$", FI);
	private static final Pattern FALSE = Pattern.compile("^(no|false|off)$", FI);
	private static final Pattern TIME = Pattern.compile(
			"^-?(\\d{4})-(\\d{1,2})-(\\d{1,2})(?:[Tt]|\\s+)(\\d{1,2}):(\\d\\d):(\\d\\d)(?:\\.\\d*)?(?:\\s*(?:Z|[-+]\\d{1,2}:?(?:\\d\\d)?))?$", F);
	private static final Pattern DATE = Pattern.compile("^(\\d{4})-(1[012]|0\\d|\\d)-([12]\\d|3[01]|0\\d|\\d)$", F);
	private static final Pattern INF = Pattern.compile("^\\+?\\.inf$", FI);
	private static final Pattern NEG_INF = Pattern.compile("^-\\.inf$", FI);
	private static final Pattern NAN = Pattern.compile("^\\.nan$", FI);
	private static final Pattern SYMBOL = Pattern.compile("^:.", F);
	private static final Pattern QUOTED_SYMBOL = Pattern.compile("^:([\"'])(.*)\\1", F);
	private static final Pattern SEXAGESIMAL_INT = Pattern.compile("^[-+]?[0-9][0-9_]*(:[0-5]?[0-9]){1,2}$", F);
	private static final Pattern SEXAGESIMAL_FLOAT = Pattern.compile("^[-+]?[0-9][0-9_]*(:[0-5]?[0-9]){1,2}\\.[0-9_]*$", F);
	private static final Pattern FLOAT = Pattern.compile("^(?:[-+]?([0-9][0-9_,]*)?\\.[0-9]*([eE][-+][0-9]+)?)$", F);
	private static final Pattern LONE_DOT = Pattern.compile("\\A[-+]?\\.\\Z", Pattern.UNIX_LINES);
	private static final Pattern INTEGER_LEGACY = Pattern.compile(
			"^(?:[-+]?0b[_,]*[0-1][0-1_,]*|[-+]?0[_,]*[0-7][0-7_,]*|[-+]?(?:0|[1-9](?:[0-9]|,[0-9]|_[0-9])*)|[-+]?0x[_,]*[0-9a-fA-F][0-9a-fA-F_,]*)$", F);

	private ScalarScanner() {
	}

	private static boolean find(Pattern p, String s) {
		return p.matcher(s).find();
	}

	static Token tokenize(String s) {
		if (s.isEmpty()) {
			return new Token(Kind.NULL, null);
		}
		if (find(STRINGISH, s) || s.indexOf('\n') >= 0) {
			if (s.codePointCount(0, s.length()) > 5 || find(NOT_YTONF, s)) {
				return string(s);
			}
			if (s.equals("~") || find(NULL, s)) {
				return new Token(Kind.NULL, null);
			}
			if (find(TRUE, s)) {
				return new Token(Kind.BOOLEAN, Boolean.TRUE);
			}
			if (find(FALSE, s)) {
				return new Token(Kind.BOOLEAN, Boolean.FALSE);
			}
			return string(s);
		}
		Matcher time = TIME.matcher(s);
		if (time.find()) {
			return validTime(time) ? other() : string(s);
		}
		Matcher date = DATE.matcher(s);
		if (date.find()) {
			try {
				LocalDate.of(Integer.parseInt(date.group(1)), Integer.parseInt(date.group(2)), Integer.parseInt(date.group(3)));
				return other();
			} catch (DateTimeException e) {
				return string(s);
			}
		}
		if (find(INF, s) || find(NEG_INF, s) || find(NAN, s)) {
			return other();
		}
		if (find(SYMBOL, s)) {
			Matcher q = QUOTED_SYMBOL.matcher(s);
			String name = q.find() ? q.group(2).replaceFirst("(?m)^:", "") : s.replaceFirst("(?m)^:", "");
			return new Token(Kind.SYMBOL, new RubySymbol(name));
		}
		if (find(SEXAGESIMAL_INT, s)) {
			return sexagesimal(s);
		}
		if (find(SEXAGESIMAL_FLOAT, s)) {
			return other();
		}
		if (find(FLOAT, s)) {
			return find(LONE_DOT, s) ? string(s) : other();
		}
		if (find(INTEGER_LEGACY, s)) {
			return integer(s.replace(",", "").replace("_", ""));
		}
		return string(s);
	}

	/** Psych's parse_time raises ArgumentError (and keeps the string) for out-of-range fields. */
	private static boolean validTime(Matcher m) {
		int month = Integer.parseInt(m.group(2));
		int day = Integer.parseInt(m.group(3));
		int hour = Integer.parseInt(m.group(4));
		int min = Integer.parseInt(m.group(5));
		int sec = Integer.parseInt(m.group(6));
		return month >= 1 && month <= 12 && day >= 1 && day <= 31 && hour <= 24 && min <= 59 && sec <= 60;
	}

	private static Token string(String s) {
		return new Token(Kind.STRING, s);
	}

	private static Token other() {
		return new Token(Kind.OTHER, null);
	}

	private static Token sexagesimal(String s) {
		long result = 0;
		String[] parts = s.split(":");
		for (int e = 0; e < parts.length; e++) {
			String n = parts[e].replace("_", "");
			long v;
			try {
				v = Long.parseLong(n);
			} catch (NumberFormatException ex) {
				return other();
			}
			result += v * (long) Math.pow(60, Math.abs(e - 2));
		}
		return new Token(Kind.INTEGER, result);
	}

	/** Ruby's Integer(): an optional sign, then 0b / 0x / 0 (octal) / decimal. */
	private static Token integer(String s) {
		boolean negative = s.startsWith("-");
		String body = s.startsWith("-") || s.startsWith("+") ? s.substring(1) : s;
		int radix = 10;
		if (body.startsWith("0b")) {
			radix = 2;
			body = body.substring(2);
		} else if (body.startsWith("0x")) {
			radix = 16;
			body = body.substring(2);
		} else if (body.length() > 1 && body.startsWith("0")) {
			radix = 8;
			body = body.substring(1);
		}
		try {
			long v = Long.parseLong(body, radix);
			return new Token(Kind.INTEGER, negative ? -v : v);
		} catch (NumberFormatException e) {
			return other(); // out of the long range
		}
	}
}
