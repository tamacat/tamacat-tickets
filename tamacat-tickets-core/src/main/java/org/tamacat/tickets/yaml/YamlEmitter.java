/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.yaml;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Writes a value as {@code Psych.dump} (Psych 5.3 on libyaml 0.2.5) does: the style Psych asks
 * for ({@code Psych::Visitors::YAMLTree}) and what libyaml makes of it (scalar analysis, style
 * selection, line folding at 80 columns, indentation by 2). Psych is the reference; the
 * golden test compares against its output.
 */
final class YamlEmitter {

	private static final int BEST_WIDTH = 80;
	private static final int BEST_INDENT = 2;
	private static final String YAML_TAG_PREFIX = "tag:yaml.org,2002:";

	private enum Style { ANY, PLAIN, SINGLE, DOUBLE, LITERAL }

	/** A scalar event as Psych sends it to libyaml. */
	private record Scalar(String value, String tag, boolean plainImplicit, boolean quotedImplicit, Style style) {
	}

	private static final int F = Pattern.MULTILINE | Pattern.UNIX_LINES;
	private static final Pattern INNER_NEWLINE = Pattern.compile("\n(?!\\Z)", Pattern.UNIX_LINES);
	private static final Pattern NON_WORD_START = Pattern.compile("^[^\\p{L}\\p{M}\\p{Nd}\\p{Pc}][^\"]*$", F);
	private static final Pattern OCTAL_LOOKING = Pattern.compile("\\A0[0-7]*[89]");

	private final StringBuilder out = new StringBuilder();
	private int column;
	// libyaml starts a stream with both set
	private boolean whitespace = true;
	private boolean indention = true;
	private int indent = -1;
	private boolean openEnded;

	static String dump(Object value) {
		YamlEmitter e = new YamlEmitter();
		e.document(value);
		return e.out.toString();
	}

	private void document(Object value) {
		writeIndicator("---", true, false, false);
		node(value, false, false, false);
		writeIndent();
		if (openEnded) {
			writeIndicator("...", true, false, false);
			writeIndent();
		}
	}

	// ---- nodes ------------------------------------------------------------------------------

	private void node(Object value, boolean sequenceContext, boolean mappingContext, boolean simpleKeyContext) {
		if (value instanceof List<?> list) {
			if (list.isEmpty()) {
				flowEmpty("[", "]", null);
			} else {
				blockSequence(list, mappingContext);
			}
		} else if (value instanceof Map<?, ?> map) {
			String tag = value instanceof RubyHash h ? "!ruby/hash:" + h.className() : null;
			if (map.isEmpty()) {
				flowEmpty("{", "}", tag);
			} else {
				blockMapping(map, tag);
			}
		} else {
			scalar(toScalar(value), simpleKeyContext);
		}
	}

	private void flowEmpty(String open, String close, String tag) {
		if (tag != null) {
			writeTag(tag);
		}
		writeIndicator(open, true, true, false);
		writeIndicator(close, false, false, false);
	}

	private void blockSequence(List<?> list, boolean mappingContext) {
		int saved = indent;
		increaseIndent(false, mappingContext && !indention);
		for (Object item : list) {
			writeIndent();
			writeIndicator("-", true, false, true);
			node(item, true, false, false);
		}
		indent = saved;
	}

	private void blockMapping(Map<?, ?> map, String tag) {
		if (tag != null) {
			writeTag(tag);
		}
		int saved = indent;
		increaseIndent(false, false);
		for (Map.Entry<?, ?> e : map.entrySet()) {
			writeIndent();
			Object key = e.getKey();
			if (isSimpleKey(key)) {
				node(key, false, true, true);
				writeIndicator(":", false, false, false);
			} else {
				writeIndicator("?", true, false, true);
				node(key, false, true, false);
				writeIndent();
				writeIndicator(":", true, false, true);
			}
			node(e.getValue(), false, true, false);
		}
		indent = saved;
	}

	/** libyaml's check_simple_key: a scalar or empty collection, single line, at most 128 bytes. */
	private static boolean isSimpleKey(Object key) {
		if (key instanceof List<?> l) {
			return l.isEmpty();
		}
		if (key instanceof Map<?, ?> m) {
			return m.isEmpty() && !(key instanceof RubyHash);
		}
		Scalar s = toScalar(key);
		int length = s.value().getBytes(StandardCharsets.UTF_8).length;
		if (!noTag(s) && s.tag() != null) {
			length += s.tag().length();
		}
		return length <= 128 && !analyze(s.value()).multiline;
	}

	private void increaseIndent(boolean flow, boolean indentless) {
		if (indent < 0) {
			indent = flow ? BEST_INDENT : 0;
		} else if (!indentless) {
			indent += BEST_INDENT;
		}
	}

	// ---- scalars: what Psych asks for -----------------------------------------------------

	private static Scalar toScalar(Object value) {
		return switch (value) {
			case null -> new Scalar("", YAML_TAG_PREFIX + "null", true, false, Style.ANY);
			case String s -> string(s);
			case Boolean b -> new Scalar(b.toString(), null, true, false, Style.ANY);
			case Long l -> new Scalar(l.toString(), null, true, false, Style.ANY);
			case Integer i -> new Scalar(i.toString(), null, true, false, Style.ANY);
			case RubySymbol sym -> sym.name().isEmpty()
					? new Scalar("", "!ruby/symbol", false, false, Style.ANY)
					: new Scalar(":" + sym.name(), null, true, false, Style.ANY);
			default -> throw new UnsupportedYamlException("Cannot write " + value.getClass().getName() + " as Ruby YAML");
		};
	}

	/** Psych::Visitors::YAMLTree#visit_String (line_width is not set, so FOLDED is never asked). */
	private static Scalar string(String o) {
		Style style = Style.PLAIN;
		if (INNER_NEWLINE.matcher(o).find()) {
			style = Style.LITERAL;
		} else if (o.equals("<<")) {
			return new Scalar(o, YAML_TAG_PREFIX + "str", false, false, Style.SINGLE);
		} else if (o.equals("y") || o.equals("Y") || o.equals("n") || o.equals("N")) {
			style = Style.DOUBLE;
		} else if (NON_WORD_START.matcher(o).find()) {
			style = Style.DOUBLE;
		} else if (ScalarScanner.tokenize(o).kind() != ScalarScanner.Kind.STRING || OCTAL_LOOKING.matcher(o).find()) {
			style = Style.SINGLE;
		}
		return new Scalar(o, null, true, true, style);
	}

	private static boolean noTag(Scalar s) {
		// libyaml ignores the tag of an implicit scalar
		return s.tag() == null || s.plainImplicit() || s.quotedImplicit();
	}

	// ---- scalars: what libyaml makes of it ------------------------------------------------

	private void scalar(Scalar s, boolean simpleKeyContext) {
		Analysis a = analyze(s.value());
		boolean noTag = noTag(s);
		Style style = s.style() == Style.ANY ? Style.PLAIN : s.style();
		if (style == Style.PLAIN) {
			if (!a.blockPlainAllowed) {
				style = Style.SINGLE;
			}
			if (s.value().isEmpty() && simpleKeyContext) {
				style = Style.SINGLE;
			}
			if (noTag && !s.plainImplicit()) {
				style = Style.SINGLE;
			}
		}
		if (style == Style.SINGLE && !a.singleQuotedAllowed) {
			style = Style.DOUBLE;
		}
		if (style == Style.LITERAL && (!a.blockAllowed || simpleKeyContext)) {
			style = Style.DOUBLE;
		}
		if (noTag && !s.quotedImplicit() && style != Style.PLAIN) {
			writeTag("!");
		} else if (!noTag) {
			writeTag(s.tag());
		}
		int saved = indent;
		increaseIndent(true, false);
		int[] cp = s.value().codePoints().toArray();
		boolean allowBreaks = !simpleKeyContext;
		switch (style) {
			case PLAIN -> writePlain(cp, allowBreaks);
			case SINGLE -> writeSingleQuoted(cp, allowBreaks);
			case DOUBLE -> writeDoubleQuoted(cp, allowBreaks);
			case LITERAL -> writeLiteral(cp);
			default -> throw new IllegalStateException();
		}
		indent = saved;
	}

	private static final class Analysis {
		boolean multiline;
		boolean blockPlainAllowed;
		boolean singleQuotedAllowed;
		boolean blockAllowed;
	}

	/** libyaml's yaml_emitter_analyze_scalar (block context; Psych enables unicode output). */
	static Analysis analyze(String value) {
		Analysis a = new Analysis();
		int[] s = value.codePoints().toArray();
		if (s.length == 0) {
			a.blockPlainAllowed = true;
			a.singleQuotedAllowed = true;
			return a;
		}
		boolean blockIndicators = false;
		boolean lineBreaks = false;
		boolean special = false;
		boolean leadingSpace = false;
		boolean leadingBreak = false;
		boolean trailingSpace = false;
		boolean trailingBreak = false;
		boolean breakSpace = false;
		boolean spaceBreak = false;
		boolean previousSpace = false;
		boolean previousBreak = false;
		if (s.length >= 3 && ((s[0] == '-' && s[1] == '-' && s[2] == '-') || (s[0] == '.' && s[1] == '.' && s[2] == '.'))) {
			blockIndicators = true;
		}
		boolean precededByWhitespace = true;
		boolean followedByWhitespace = s.length < 2 || isBlankz(s[1]);
		for (int i = 0; i < s.length; i++) {
			int c = s[i];
			boolean first = i == 0;
			boolean last = i == s.length - 1;
			if (first) {
				switch (c) {
					case '#', ',', '[', ']', '{', '}', '&', '*', '!', '|', '>', '\'', '"', '%', '@', '`' -> blockIndicators = true;
					case '?', ':' -> {
						if (followedByWhitespace) {
							blockIndicators = true;
						}
					}
					case '-' -> {
						if (followedByWhitespace) {
							blockIndicators = true;
						}
					}
					default -> {
					}
				}
			} else {
				switch (c) {
					case ':' -> {
						if (followedByWhitespace) {
							blockIndicators = true;
						}
					}
					case '#' -> {
						if (precededByWhitespace) {
							blockIndicators = true;
						}
					}
					default -> {
					}
				}
			}
			if (!isPrintable(c)) {
				special = true;
			}
			if (isBreak(c)) {
				lineBreaks = true;
			}
			if (c == ' ') {
				if (first) {
					leadingSpace = true;
				}
				if (last) {
					trailingSpace = true;
				}
				if (previousBreak) {
					breakSpace = true;
				}
				previousSpace = true;
				previousBreak = false;
			} else if (isBreak(c)) {
				if (first) {
					leadingBreak = true;
				}
				if (last) {
					trailingBreak = true;
				}
				if (previousSpace) {
					spaceBreak = true;
				}
				previousBreak = true;
				previousSpace = false;
			} else {
				previousSpace = false;
				previousBreak = false;
			}
			precededByWhitespace = isBlankz(c);
			if (i + 1 < s.length) {
				followedByWhitespace = i + 2 >= s.length || isBlankz(s[i + 2]);
			}
		}
		a.multiline = lineBreaks;
		a.blockPlainAllowed = true;
		a.singleQuotedAllowed = true;
		a.blockAllowed = true;
		if (leadingSpace || leadingBreak || trailingSpace || trailingBreak) {
			a.blockPlainAllowed = false;
		}
		if (trailingSpace) {
			a.blockAllowed = false;
		}
		if (breakSpace) {
			a.blockPlainAllowed = false;
			a.singleQuotedAllowed = false;
		}
		if (spaceBreak || special) {
			a.blockPlainAllowed = false;
			a.singleQuotedAllowed = false;
			a.blockAllowed = false;
		}
		if (lineBreaks || blockIndicators) {
			a.blockPlainAllowed = false;
		}
		return a;
	}

	static boolean isBreak(int c) {
		return c == '\r' || c == '\n' || c == 0x85 || c == 0x2028 || c == 0x2029;
	}

	private static boolean isBlankz(int c) {
		return c == ' ' || c == '\t' || isBreak(c) || c == 0;
	}

	/** libyaml's IS_PRINTABLE (UTF-8): note that TAB, U+0085 and characters above U+FFFF are not. */
	static boolean isPrintable(int c) {
		return c == 0x0A || (c >= 0x20 && c <= 0x7E) || (c >= 0xA0 && c <= 0xD7FF)
				|| (c >= 0xE000 && c <= 0xFFFD && c != 0xFEFF);
	}

	// ---- writers (libyaml emitter.c) --------------------------------------------------------

	private void put(char c) {
		out.append(c);
		column++;
	}

	private void putBreak() {
		out.append('\n');
		column = 0;
	}

	private void write(int cp) {
		out.appendCodePoint(cp);
		column++;
	}

	private void writeBreak(int cp) {
		if (cp == '\n') {
			putBreak();
		} else {
			out.appendCodePoint(cp);
			column = 0;
		}
	}

	private void writeIndent() {
		int ind = Math.max(indent, 0);
		if (!indention || column > ind || (column == ind && !whitespace)) {
			putBreak();
		}
		while (column < ind) {
			put(' ');
		}
		whitespace = true;
		indention = true;
	}

	private void writeIndicator(String indicator, boolean needWhitespace, boolean isWhitespace, boolean isIndention) {
		if (needWhitespace && !whitespace) {
			put(' ');
		}
		for (int i = 0; i < indicator.length(); i++) {
			put(indicator.charAt(i));
		}
		whitespace = isWhitespace;
		indention = indention && isIndention;
		openEnded = false;
	}

	/** A tag: {@code tag:yaml.org,2002:x} is written {@code !!x}; local tags as they are. */
	private void writeTag(String tag) {
		String text = tag.startsWith(YAML_TAG_PREFIX) ? "!!" + tag.substring(YAML_TAG_PREFIX.length()) : tag;
		if (!whitespace) {
			put(' ');
		}
		for (int i = 0; i < text.length(); i++) {
			put(text.charAt(i));
		}
		whitespace = false;
		indention = false;
	}

	private void writePlain(int[] s, boolean allowBreaks) {
		if (!whitespace && s.length > 0) {
			put(' ');
		}
		boolean spaces = false;
		for (int i = 0; i < s.length; i++) {
			int c = s[i];
			if (c == ' ') {
				if (allowBreaks && !spaces && column > BEST_WIDTH && !(i + 1 < s.length && s[i + 1] == ' ')) {
					writeIndent();
				} else {
					write(c);
				}
				spaces = true;
			} else {
				write(c);
				indention = false;
				spaces = false;
			}
		}
		whitespace = false;
		indention = false;
	}

	private void writeSingleQuoted(int[] s, boolean allowBreaks) {
		writeIndicator("'", true, false, false);
		boolean spaces = false;
		boolean breaks = false;
		for (int i = 0; i < s.length; i++) {
			int c = s[i];
			if (c == ' ') {
				if (allowBreaks && !spaces && column > BEST_WIDTH && i != 0 && i != s.length - 1
						&& !(i + 1 < s.length && s[i + 1] == ' ')) {
					writeIndent();
				} else {
					write(c);
				}
				spaces = true;
			} else if (isBreak(c)) {
				if (!breaks && c == '\n') {
					putBreak();
				}
				writeBreak(c);
				indention = true;
				breaks = true;
			} else {
				if (breaks) {
					writeIndent();
				}
				write(c);
				if (c == '\'') {
					put('\'');
				}
				indention = false;
				spaces = false;
				breaks = false;
			}
		}
		if (breaks) {
			writeIndent();
		}
		writeIndicator("'", false, false, false);
	}

	private void writeDoubleQuoted(int[] s, boolean allowBreaks) {
		writeIndicator("\"", true, false, false);
		boolean spaces = false;
		for (int i = 0; i < s.length; i++) {
			int c = s[i];
			if (!isPrintable(c) || c == 0xFEFF || isBreak(c) || c == '"' || c == '\\') {
				put('\\');
				switch (c) {
					case 0x00 -> put('0');
					case 0x07 -> put('a');
					case 0x08 -> put('b');
					case 0x09 -> put('t');
					case 0x0A -> put('n');
					case 0x0B -> put('v');
					case 0x0C -> put('f');
					case 0x0D -> put('r');
					case 0x1B -> put('e');
					case '"' -> put('"');
					case '\\' -> put('\\');
					case 0x85 -> put('N');
					case 0xA0 -> put('_');
					case 0x2028 -> put('L');
					case 0x2029 -> put('P');
					default -> {
						String hex;
						if (c <= 0xFF) {
							put('x');
							hex = String.format("%02X", c);
						} else if (c <= 0xFFFF) {
							put('u');
							hex = String.format("%04X", c);
						} else {
							put('U');
							hex = String.format("%08X", c);
						}
						for (int k = 0; k < hex.length(); k++) {
							put(hex.charAt(k));
						}
					}
				}
				spaces = false;
			} else if (c == ' ') {
				if (allowBreaks && !spaces && column > BEST_WIDTH && i != 0 && i != s.length - 1) {
					writeIndent();
					if (i + 1 < s.length && s[i + 1] == ' ') {
						put('\\');
					}
				} else {
					write(c);
				}
				spaces = true;
			} else {
				write(c);
				spaces = false;
			}
		}
		writeIndicator("\"", false, false, false);
	}

	private void writeLiteral(int[] s) {
		writeIndicator("|", true, false, false);
		// block scalar hints
		if (s.length > 0 && (s[0] == ' ' || isBreak(s[0]))) {
			writeIndicator(Integer.toString(BEST_INDENT), false, false, false);
		}
		boolean keep = false;
		if (s.length == 0 || !isBreak(s[s.length - 1])) {
			writeIndicator("-", false, false, false);
		} else if (s.length == 1 || isBreak(s[s.length - 2])) {
			writeIndicator("+", false, false, false);
			keep = true;
		}
		putBreak();
		indention = true;
		whitespace = true;
		boolean breaks = true;
		for (int c : s) {
			if (isBreak(c)) {
				writeBreak(c);
				indention = true;
				breaks = true;
			} else {
				if (breaks) {
					writeIndent();
				}
				write(c);
				indention = false;
				breaks = false;
			}
		}
		if (keep) {
			openEnded = true;
		}
	}
}
