/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.yaml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads the YAML subset that Redmine stores, with Psych's meaning of each value:
 * <ul>
 * <li>block mappings and sequences (including sequences not indented under a key), the empty
 * flow collections {@code []} / {@code {}} and simple flow collections</li>
 * <li>plain, single-quoted, double-quoted and literal / folded block scalars, folded over lines</li>
 * <li>plain scalars resolved like Psych's ScalarScanner: null, booleans, integers, symbols, strings</li>
 * <li>tags: {@code !ruby/hash:X} and Syck's {@code !map:X} (a {@link RubyHash}), {@code !ruby/symbol},
 * {@code !!str}, {@code !!null} and the non-specific {@code !}</li>
 * </ul>
 * Anything else (anchors and aliases, floats, times, dates, binary, other Ruby objects, several
 * documents) raises {@link UnsupportedYamlException}.
 */
final class YamlParser {

	/** A scalar before resolution. */
	private record ScalarNode(String text, boolean plain, String tag) {
	}

	private final String src;
	/** Line breaks that were U+2028 / U+2029, by position in {@link #src} (kept when lines are joined). */
	private final Map<Integer, Character> separators = new java.util.HashMap<>();
	private int pos;

	/**
	 * YAML 1.1 line breaks (as in libyaml): CR LF, CR, LF and NEL are read as LF; LINE SEPARATOR
	 * and PARAGRAPH SEPARATOR are line breaks too but keep their character in the value.
	 */
	private YamlParser(String yaml) {
		StringBuilder sb = new StringBuilder(yaml.length());
		for (int i = 0; i < yaml.length(); i++) {
			char c = yaml.charAt(i);
			if (c == '\r') {
				if (i + 1 < yaml.length() && yaml.charAt(i + 1) == '\n') {
					i++;
				}
				sb.append('\n');
			} else if (c == '\u0085') {
				sb.append('\n');
			} else if (c == '\u2028' || c == '\u2029') {
				separators.put(sb.length(), c);
				sb.append('\n');
			} else {
				sb.append(c);
			}
		}
		this.src = sb.toString();
	}

	/** The character of the line break at {@code i}. */
	private char breakAt(int i) {
		Character c = separators.get(i);
		return c == null ? '\n' : c;
	}

	static Object parse(String yaml) {
		YamlParser p = new YamlParser(yaml);
		return p.document();
	}

	private static UnsupportedYamlException unsupported(String what) {
		return new UnsupportedYamlException(what);
	}

	// ---- document --------------------------------------------------------------------------

	private Object document() {
		skipBlankAndCommentLines();
		if (pos < src.length() && src.charAt(pos) == '%') {
			throw unsupported("YAML directives are not supported");
		}
		Object root;
		if (startsMarker("---")) {
			pos += 3;
			root = valueAfterIndicator(-1, false);
		} else {
			root = blockNodeOnNextLines(-1, false);
		}
		skipBlankAndCommentLines();
		if (startsMarker("...")) {
			pos += 3;
			skipSpaces();
			skipComment();
			skipBlankAndCommentLines();
		}
		if (pos < src.length()) {
			throw unsupported(startsMarker("---") ? "Several YAML documents are not supported"
					: "Unexpected content at line " + lineNumber());
		}
		return root;
	}

	/** "---" or "..." at a line start, followed by a blank or the end. */
	private boolean startsMarker(String marker) {
		return atLineStart() && src.startsWith(marker, pos)
				&& (pos + 3 >= src.length() || isBlank(src.charAt(pos + 3)) || src.charAt(pos + 3) == '\n');
	}

	// ---- block structure --------------------------------------------------------------------

	/**
	 * The value after "---", "- " or "key:" on the same line, or on the next lines when the rest
	 * of the line is empty.
	 *
	 * @param parentIndent        the column of the parent collection (-1 for the document)
	 * @param inMappingValue      a sequence at the parent's column is the value (indentless sequence)
	 */
	private Object valueAfterIndicator(int parentIndent, boolean inMappingValue) {
		// after "- " a mapping or sequence may start on the same line ("- a: 1", "- - x");
		// after "key:" or "---" it may not ("a: b: c" is an error)
		return valueAfterIndicator(parentIndent, inMappingValue, !inMappingValue && parentIndent >= 0);
	}

	/** @param compact whether a mapping or sequence may start on the same line */
	private Object valueAfterIndicator(int parentIndent, boolean inMappingValue, boolean compact) {
		skipSpaces();
		skipComment();
		if (atLineEnd()) {
			return blockNodeOnNextLines(parentIndent, inMappingValue);
		}
		return inlineNode(parentIndent, inMappingValue, compact);
	}

	/** A node that starts on a later line, or null when there is none (an empty value). */
	private Object blockNodeOnNextLines(int parentIndent, boolean inMappingValue) {
		int save = pos;
		skipToNextContentLine();
		if (pos >= src.length() || startsMarker("---") || startsMarker("...")) {
			pos = save;
			return null;
		}
		int col = column();
		if (col > parentIndent) {
			return nodeAtLineStart(col, parentIndent);
		}
		if (col == parentIndent && inMappingValue && isSequenceEntry()) {
			return blockSequence(col);
		}
		pos = save;
		return null;
	}

	/** A node whose first token is at the current position, the first non-space of its line. */
	private Object nodeAtLineStart(int col, int parentIndent) {
		if (isSequenceEntry()) {
			return blockSequence(col);
		}
		if (isComplexKey() || looksLikeKey()) {
			return blockMapping(col);
		}
		return inlineNode(parentIndent, false, false);
	}

	/** A node starting at the current position, not at a line start (after an indicator). */
	private Object inlineNode(int parentIndent, boolean inMappingValue, boolean compact) {
		int col = column();
		char c = src.charAt(pos);
		if (c == '&' || c == '*') {
			throw unsupported("YAML anchors and aliases are not supported");
		}
		if (c == '!') {
			int save = pos;
			String tag = readTag();
			skipSpaces();
			if (compact && !atLineEnd() && looksLikeKey()) {
				pos = save; // the tag belongs to the first key of a mapping
				return blockMapping(col);
			}
			if (atLineEnd() || atComment()) {
				skipComment();
				Object node = blockNodeOnNextLines(parentIndent, inMappingValue);
				return applyTag(tag, node);
			}
			return applyTag(tag, inlineNode(parentIndent, inMappingValue, false));
		}
		if (isSequenceEntry() || isComplexKey() || looksLikeKey()) {
			if (!compact) {
				throw unsupported("A mapping or sequence cannot start here (line " + lineNumber() + ")");
			}
			return isSequenceEntry() ? blockSequence(col) : blockMapping(col);
		}
		if (c == '[' || c == '{') {
			Object v = flowNode();
			endOfLine();
			return resolve(v);
		}
		if (c == '|' || c == '>') {
			return blockScalar(parentIndent);
		}
		ScalarNode s = c == '\'' ? singleQuoted(parentIndent) : c == '"' ? doubleQuoted(parentIndent) : plain(parentIndent, false);
		endOfLine();
		return resolve(s);
	}

	private Object blockSequence(int col) {
		List<Object> list = new ArrayList<>();
		while (true) {
			pos++; // '-'
			list.add(valueAfterIndicator(col, false));
			int save = pos;
			skipToNextContentLine();
			if (pos < src.length() && column() == col && isSequenceEntry() && !startsMarker("---")) {
				continue;
			}
			checkDedent(col, save);
			pos = save;
			return list;
		}
	}

	private Object blockMapping(int col) {
		Map<Object, Object> map = new LinkedHashMap<>();
		while (true) {
			if (isComplexKey()) {
				// "? key", then ": value" at the same column (keys with line breaks, long keys)
				pos++;
				Object key = valueAfterIndicator(col, false);
				int after = pos;
				skipToNextContentLine();
				Object value = null;
				if (pos < src.length() && column() == col && isKeyColon()) {
					pos++;
					value = valueAfterIndicator(col, true, true); // ": - x" / ": k: v" are allowed here
				} else {
					pos = after;
				}
				map.put(key, value);
			} else {
				Object key = key();
				skipSpaces();
				if (pos >= src.length() || src.charAt(pos) != ':') {
					throw unsupported("Expected ':' at line " + lineNumber());
				}
				pos++;
				map.put(key, valueAfterIndicator(col, true));
			}
			int save = pos;
			skipToNextContentLine();
			if (pos < src.length() && column() == col && !isSequenceEntry() && !startsMarker("---")
					&& !startsMarker("...")) {
				if (!isComplexKey() && !looksLikeKey()) {
					throw unsupported("Expected a mapping key at line " + lineNumber());
				}
				continue;
			}
			checkDedent(col, save);
			pos = save;
			return map;
		}
	}

	/** After a collection at {@code col}, the next content must not be more indented. */
	private void checkDedent(int col, int save) {
		if (pos < src.length() && column() > col && !startsMarker("---") && !startsMarker("...")) {
			pos = save;
			throw unsupported("Unexpected indentation at line " + (lineNumber() + 1));
		}
	}

	private Object key() {
		char c = src.charAt(pos);
		if (c == '&' || c == '*') {
			throw unsupported("YAML anchors and aliases are not supported");
		}
		String tag = null;
		if (c == '!') {
			tag = readTag();
			skipSpaces();
			c = src.charAt(pos);
		}
		ScalarNode s;
		if (c == '\'') {
			s = singleQuoted(Integer.MAX_VALUE);
		} else if (c == '"') {
			s = doubleQuoted(Integer.MAX_VALUE);
		} else if (c == '[' || c == '{') {
			Object v = flowNode();
			if (tag != null) {
				throw unsupported("Tagged collection keys are not supported");
			}
			return resolve(v);
		} else {
			s = plain(Integer.MAX_VALUE, true);
		}
		return tag == null ? resolve(s) : applyTag(tag, s);
	}

	/** At "? " / "?" + end of line: an explicit (complex) mapping key. */
	private boolean isComplexKey() {
		return pos < src.length() && src.charAt(pos) == '?'
				&& (pos + 1 >= src.length() || isBlank(src.charAt(pos + 1)) || src.charAt(pos + 1) == '\n');
	}

	/** At "- " / "-" + end of line. */
	private boolean isSequenceEntry() {
		return pos < src.length() && src.charAt(pos) == '-'
				&& (pos + 1 >= src.length() || isBlank(src.charAt(pos + 1)) || src.charAt(pos + 1) == '\n');
	}

	/** Whether a mapping key ("key:" followed by a blank or the end of the line) starts here. */
	private boolean looksLikeKey() {
		int save = pos;
		try {
			char c = src.charAt(pos);
			if (c == '!') {
				readTag();
				skipSpaces();
				if (atLineEnd()) {
					return false;
				}
				c = src.charAt(pos);
			}
			if (c == '\'' || c == '"') {
				int end = quotedEndOnLine(pos, c);
				if (end < 0) {
					return false;
				}
				pos = end;
				skipSpaces();
				return isKeyColon();
			}
			if (c == '[' || c == '{' || c == '-' && isSequenceEntry() || c == '|' || c == '>' || c == '#') {
				return false;
			}
			while (pos < src.length() && src.charAt(pos) != '\n') {
				if (isKeyColon()) {
					return true;
				}
				if (src.charAt(pos) == '#' && pos > 0 && isBlank(src.charAt(pos - 1))) {
					return false;
				}
				pos++;
			}
			return false;
		} catch (StringIndexOutOfBoundsException e) {
			return false;
		} finally {
			pos = save;
		}
	}

	private boolean isKeyColon() {
		return pos < src.length() && src.charAt(pos) == ':'
				&& (pos + 1 >= src.length() || isBlank(src.charAt(pos + 1)) || src.charAt(pos + 1) == '\n');
	}

	/** The index after the closing quote, if it is on the same line; else -1. */
	private int quotedEndOnLine(int start, char quote) {
		for (int i = start + 1; i < src.length(); i++) {
			char c = src.charAt(i);
			if (c == '\n') {
				return -1;
			}
			if (quote == '"' && c == '\\') {
				i++;
			} else if (c == quote) {
				if (quote == '\'' && i + 1 < src.length() && src.charAt(i + 1) == '\'') {
					i++;
				} else {
					return i + 1;
				}
			}
		}
		return -1;
	}

	// ---- scalars ----------------------------------------------------------------------------

	/**
	 * A plain scalar. In a key, it ends at ": "; elsewhere it may continue on more indented
	 * lines (folded: a line break is a space, an empty line is a line break).
	 */
	private ScalarNode plain(int parentIndent, boolean key) {
		StringBuilder sb = new StringBuilder();
		sb.append(plainLine(key));
		if (!key) {
			int breaks = 0;
			while (true) {
				int save = pos;
				if (pos >= src.length() || src.charAt(pos) != '\n') {
					break;
				}
				pos++;
				int blankLines = 0;
				while (true) {
					int lineStart = pos;
					skipSpaces();
					if (pos < src.length() && src.charAt(pos) == '\n') {
						blankLines++;
						pos++;
						continue;
					}
					pos = lineStart;
					break;
				}
				int ls = pos;
				skipSpaces();
				int col = pos - ls;
				if (pos >= src.length() || col <= parentIndent || startsMarkerAt(ls) || atComment()
						|| isSequenceEntry() && col <= parentIndent + 1) {
					pos = save;
					break;
				}
				if (looksLikeKey()) {
					throw unsupported("A mapping key cannot follow a multi-line plain scalar (line " + lineNumber() + ")");
				}
				sb.append(blankLines == 0 ? " " : "\n".repeat(blankLines));
				sb.append(plainLine(false));
				breaks++;
			}
		}
		return new ScalarNode(sb.toString(), true, null);
	}

	private boolean startsMarkerAt(int lineStart) {
		int save = pos;
		pos = lineStart;
		boolean r = startsMarker("---") || startsMarker("...");
		pos = save;
		return r;
	}

	/** The rest of a plain scalar on this line, without trailing spaces or a comment. */
	private String plainLine(boolean key) {
		int start = pos;
		int end = pos;
		while (pos < src.length() && src.charAt(pos) != '\n') {
			char c = src.charAt(pos);
			if (c == ':' && (pos + 1 >= src.length() || isBlank(src.charAt(pos + 1)) || src.charAt(pos + 1) == '\n')) {
				if (key) {
					break;
				}
				throw unsupported("':' followed by a space in a plain value (line " + lineNumber() + ")");
			}
			if (c == '#' && pos > start && isBlank(src.charAt(pos - 1))) {
				break;
			}
			pos++;
			if (!isBlank(c)) {
				end = pos;
			}
		}
		String text = src.substring(start, end);
		if (!key) {
			skipComment();
			pos = Math.max(pos, end);
			while (pos < src.length() && src.charAt(pos) != '\n') {
				pos++;
			}
		} else {
			pos = end;
		}
		return text;
	}

	private ScalarNode singleQuoted(int parentIndent) {
		pos++;
		StringBuilder sb = new StringBuilder();
		while (true) {
			if (pos >= src.length()) {
				throw unsupported("Unterminated single-quoted scalar");
			}
			char c = src.charAt(pos);
			if (c == '\'') {
				if (pos + 1 < src.length() && src.charAt(pos + 1) == '\'') {
					sb.append('\'');
					pos += 2;
					continue;
				}
				pos++;
				return new ScalarNode(sb.toString(), false, null);
			}
			if (c == '\n' || c == ' ' || c == '\t') {
				foldWhitespace(sb, false);
				continue;
			}
			sb.append(c);
			pos++;
		}
	}

	private ScalarNode doubleQuoted(int parentIndent) {
		pos++;
		StringBuilder sb = new StringBuilder();
		while (true) {
			if (pos >= src.length()) {
				throw unsupported("Unterminated double-quoted scalar");
			}
			char c = src.charAt(pos);
			if (c == '"') {
				pos++;
				return new ScalarNode(sb.toString(), false, null);
			}
			if (c == '\\') {
				pos++;
				if (pos >= src.length()) {
					throw unsupported("Unterminated double-quoted scalar");
				}
				char e = src.charAt(pos++);
				switch (e) {
					case '0' -> sb.append('\0');
					case 'a' -> sb.append('\u0007');
					case 'b' -> sb.append('\b');
					case 't', '\t' -> sb.append('\t');
					case 'n' -> sb.append('\n');
					case 'v' -> sb.append('\u000B');
					case 'f' -> sb.append('\f');
					case 'r' -> sb.append('\r');
					case 'e' -> sb.append('\u001B');
					case ' ' -> sb.append(' ');
					case '"' -> sb.append('"');
					case '/' -> sb.append('/');
					case '\\' -> sb.append('\\');
					case 'N' -> sb.append('\u0085');
					case '_' -> sb.append(' ');
					case 'L' -> sb.append(' ');
					case 'P' -> sb.append(' ');
					case 'x' -> sb.appendCodePoint(hex(2));
					case 'u' -> sb.appendCodePoint(hex(4));
					case 'U' -> sb.appendCodePoint(hex(8));
					case '\n' -> {
						// escaped line break: joins the lines without a space
						while (pos < src.length() && isBlank(src.charAt(pos))) {
							pos++;
						}
					}
					default -> throw unsupported("Unknown escape \\" + e + " in a double-quoted scalar");
				}
				continue;
			}
			if (c == '\n' || c == ' ' || c == '\t') {
				foldWhitespace(sb, true);
				continue;
			}
			sb.append(c);
			pos++;
		}
	}

	private int hex(int digits) {
		if (pos + digits > src.length()) {
			throw unsupported("Bad escape in a double-quoted scalar");
		}
		try {
			int v = Integer.parseInt(src.substring(pos, pos + digits), 16);
			pos += digits;
			return v;
		} catch (NumberFormatException e) {
			throw unsupported("Bad escape in a double-quoted scalar");
		}
	}

	/**
	 * Whitespace inside a quoted scalar: spaces before a line break are dropped, one line break
	 * becomes a space, each further (empty) line a line break, and the next line's indentation
	 * is dropped. Spaces not followed by a break are kept.
	 */
	private void foldWhitespace(StringBuilder sb, boolean doubleQuoted) {
		// libyaml scan_flow_scalar: whitespaces, leading_break, trailing_breaks
		StringBuilder whitespaces = new StringBuilder();
		StringBuilder trailingBreaks = new StringBuilder();
		char leadingBreak = 0;
		while (pos < src.length() && (isBlank(src.charAt(pos)) || src.charAt(pos) == '\n')) {
			char c = src.charAt(pos);
			if (c != '\n') {
				if (leadingBreak == 0) {
					whitespaces.append(c);
				}
			} else if (leadingBreak == 0) {
				whitespaces.setLength(0);
				leadingBreak = breakAt(pos);
			} else {
				trailingBreaks.append(breakAt(pos));
			}
			pos++;
		}
		if (leadingBreak == 0) {
			sb.append(whitespaces);
		} else if (leadingBreak == '\n') {
			sb.append(trailingBreaks.isEmpty() ? " " : trailingBreaks);
		} else {
			sb.append(leadingBreak).append(trailingBreaks);
		}
	}


	/** A literal (|) or folded (>) block scalar with optional indentation and chomping indicators. */
	private Object blockScalar(int parentIndent) {
		boolean literal = src.charAt(pos) == '|';
		pos++;
		int indentHint = 0;
		char chomp = 'c';
		for (int i = 0; i < 2 && pos < src.length(); i++) {
			char c = src.charAt(pos);
			if (c >= '1' && c <= '9' && indentHint == 0) {
				indentHint = c - '0';
				pos++;
			} else if ((c == '-' || c == '+') && chomp == 'c') {
				chomp = c;
				pos++;
			}
		}
		skipSpaces();
		skipComment();
		if (!atLineEnd()) {
			throw unsupported("Unexpected text after a block scalar indicator (line " + lineNumber() + ")");
		}
		if (pos < src.length()) {
			pos++; // the line break after the header
		}
		int base = Math.max(parentIndent, 0);
		int contentIndent = indentHint > 0 ? base + indentHint : -1;
		List<String> lines = new ArrayList<>();
		List<Character> lineBreaks = new ArrayList<>(); // the break that ends each line (0 at the end)
		while (pos < src.length()) {
			int ls = pos;
			int spaces = 0;
			while (pos < src.length() && src.charAt(pos) == ' ') {
				pos++;
				spaces++;
			}
			boolean empty = pos >= src.length() || src.charAt(pos) == '\n';
			if (contentIndent < 0 && !empty) {
				if (spaces <= parentIndent) {
					pos = ls;
					break;
				}
				contentIndent = spaces;
			}
			if (!empty && spaces < Math.max(contentIndent, parentIndent + 1)) {
				pos = ls;
				break;
			}
			if (startsMarkerAt(ls) && spaces == 0) {
				pos = ls;
				break;
			}
			int lineEnd = src.indexOf('\n', pos);
			if (lineEnd < 0) {
				lineEnd = src.length();
			}
			String line = empty ? "" : src.substring(ls + contentIndent, lineEnd);
			if (empty && contentIndent > 0 && spaces > contentIndent) {
				line = src.substring(ls + contentIndent, lineEnd);
			}
			lines.add(line);
			lineBreaks.add(lineEnd < src.length() ? breakAt(lineEnd) : (char) 0);
			pos = lineEnd < src.length() ? lineEnd + 1 : lineEnd;
		}
		// trailing empty lines belong to the chomping
		int last = lines.size();
		while (last > 0 && lines.get(last - 1).isEmpty()) {
			last--;
		}
		int trailingEmpty = lines.size() - last;
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < last; i++) {
			String line = lines.get(i);
			if (i > 0) {
				String prev = lines.get(i - 1);
				char br = lineBreaks.get(i - 1);
				if (literal || br != '\n' || prev.startsWith(" ") || line.startsWith(" ") || prev.isEmpty()) {
					sb.append(br);
				} else if (!line.isEmpty()) {
					sb.append(' '); // folded: a single break is a space; before empty lines it is dropped
				}
			}
			sb.append(line);
		}
		// the breaks after the last content line (or all of them when there is none):
		// kept (+), the first one (clip) or none (-)
		StringBuilder tail = new StringBuilder();
		for (int i = Math.max(last - 1, 0); i < lines.size(); i++) {
			char br = lineBreaks.get(i);
			if (br != 0) {
				tail.append(br);
			}
		}
		switch (chomp) {
			case '-' -> {
			}
			case '+' -> sb.append(tail);
			default -> {
				if (last > 0 && tail.length() > 0) {
					sb.append(tail.charAt(0));
				}
			}
		}
		// position at the end of the last consumed line (before its break) for the caller
		if (pos > 0 && src.charAt(pos - 1) == '\n') {
			pos--;
		}
		return sb.toString();
	}

	// ---- flow collections --------------------------------------------------------------------

	private Object flowNode() {
		skipFlowWhitespace();
		char c = src.charAt(pos);
		if (c == '[') {
			pos++;
			List<Object> list = new ArrayList<>();
			skipFlowWhitespace();
			if (src.charAt(pos) == ']') {
				pos++;
				return list;
			}
			while (true) {
				list.add(resolve(flowNode()));
				skipFlowWhitespace();
				char d = src.charAt(pos++);
				if (d == ']') {
					return list;
				}
				if (d != ',') {
					throw unsupported("Expected ',' or ']' in a flow sequence");
				}
			}
		}
		if (c == '{') {
			pos++;
			Map<Object, Object> map = new LinkedHashMap<>();
			skipFlowWhitespace();
			if (src.charAt(pos) == '}') {
				pos++;
				return map;
			}
			while (true) {
				Object key = resolve(flowNode());
				skipFlowWhitespace();
				Object value = null;
				if (src.charAt(pos) == ':') {
					pos++;
					skipFlowWhitespace();
					char n = src.charAt(pos);
					value = n == ',' || n == '}' ? null : resolve(flowNode());
					skipFlowWhitespace();
				}
				map.put(key, value);
				char d = src.charAt(pos++);
				if (d == '}') {
					return map;
				}
				if (d != ',') {
					throw unsupported("Expected ',' or '}' in a flow mapping");
				}
			}
		}
		if (c == '\'') {
			return singleQuoted(-1);
		}
		if (c == '"') {
			return doubleQuoted(-1);
		}
		if (c == '!' || c == '&' || c == '*') {
			throw unsupported("Tags, anchors and aliases inside flow collections are not supported");
		}
		int start = pos;
		while (pos < src.length()) {
			char d = src.charAt(pos);
			if (d == ',' || d == ']' || d == '}' || d == '\n'
					|| d == ':' && (pos + 1 >= src.length() || isBlank(src.charAt(pos + 1)) || ",]}\n".indexOf(src.charAt(pos + 1)) >= 0)) {
				break;
			}
			pos++;
		}
		return new ScalarNode(src.substring(start, pos).strip(), true, null);
	}

	private void skipFlowWhitespace() {
		while (pos < src.length() && (isBlank(src.charAt(pos)) || src.charAt(pos) == '\n')) {
			pos++;
		}
		if (pos >= src.length()) {
			throw unsupported("Unterminated flow collection");
		}
	}

	// ---- tags and resolution -----------------------------------------------------------------

	private String readTag() {
		int start = pos;
		while (pos < src.length() && !isBlank(src.charAt(pos)) && src.charAt(pos) != '\n') {
			pos++;
		}
		return src.substring(start, pos);
	}

	private static Object applyTag(String tag, Object node) {
		if (tag.startsWith("!ruby/hash:") || tag.startsWith("!map:")) {
			String className = tag.substring(tag.indexOf(':') + 1);
			if (!(node instanceof Map<?, ?> map) || node instanceof RubyHash) {
				throw unsupported("Tag " + tag + " on a value that is not a mapping");
			}
			if (className.equals("Hash")) {
				return map;
			}
			if (className.equals("HashWithIndifferentAccess")) {
				className = RubyHash.HASH_WITH_INDIFFERENT_ACCESS; // the top-level alias of old Rails
			}
			if (className.isEmpty() || !className.matches("[A-Z][A-Za-z0-9_]*(::[A-Z][A-Za-z0-9_]*)*")) {
				throw unsupported("Unsupported tag " + tag);
			}
			return new RubyHash(className, map);
		}
		if (node instanceof Map<?, ?> || node instanceof List<?>) {
			throw unsupported("Unsupported tag " + tag + " on a collection");
		}
		ScalarNode s = node instanceof ScalarNode n ? n : new ScalarNode(node == null ? "" : String.valueOf(node), false, null);
		if (node != null && !(node instanceof ScalarNode) && !(node instanceof String)) {
			throw unsupported("Unsupported tag " + tag);
		}
		return switch (tag) {
			case "!ruby/symbol", "!ruby/sym" -> new RubySymbol(s.text());
			case "!!str", "!str", "!<tag:yaml.org,2002:str>" -> s.text();
			case "!!null" -> null;
			case "!" -> resolvePlain(s.text()); // Psych resolves a non-specific tag by content, even when quoted
			default -> throw unsupported("Unsupported tag " + tag);
		};
	}

	private static Object resolve(Object node) {
		if (node instanceof ScalarNode s) {
			return s.plain() ? resolvePlain(s.text()) : s.text();
		}
		return node;
	}

	private static Object resolvePlain(String text) {
		ScalarScanner.Token t = ScalarScanner.tokenize(text);
		if (t.kind() == ScalarScanner.Kind.OTHER) {
			throw unsupported("Unsupported scalar (float, time or date): " + abbreviate(text));
		}
		return t.value();
	}

	private static String abbreviate(String s) {
		return s.length() <= 40 ? s : s.substring(0, 40) + "...";
	}

	// ---- low level ----------------------------------------------------------------------------

	private static boolean isBlank(char c) {
		return c == ' ' || c == '\t';
	}

	private boolean atLineStart() {
		return pos == 0 || src.charAt(pos - 1) == '\n';
	}

	private boolean atLineEnd() {
		return pos >= src.length() || src.charAt(pos) == '\n';
	}

	private boolean atComment() {
		return pos < src.length() && src.charAt(pos) == '#';
	}

	private void skipSpaces() {
		while (pos < src.length() && isBlank(src.charAt(pos))) {
			pos++;
		}
	}

	private void skipComment() {
		if (atComment()) {
			while (pos < src.length() && src.charAt(pos) != '\n') {
				pos++;
			}
		}
	}

	/** Expects only spaces or a comment up to the end of the line. */
	private void endOfLine() {
		skipSpaces();
		skipComment();
		if (!atLineEnd()) {
			throw unsupported("Unexpected text at line " + lineNumber());
		}
	}

	/** Moves to the first non-space of the next line that has content (not blank, not a comment). */
	private void skipToNextContentLine() {
		while (pos < src.length() && src.charAt(pos) != '\n') {
			pos++;
		}
		while (pos < src.length()) {
			pos++; // the line break
			int ls = pos;
			skipSpaces();
			if (pos < src.length() && src.charAt(pos) != '\n' && !atComment()) {
				return;
			}
			skipComment();
			if (pos >= src.length()) {
				return;
			}
			if (ls == pos && pos < src.length() && src.charAt(pos) != '\n') {
				return;
			}
		}
	}

	private void skipBlankAndCommentLines() {
		while (pos < src.length()) {
			int ls = pos;
			skipSpaces();
			skipComment();
			if (pos < src.length() && src.charAt(pos) == '\n') {
				pos++;
				continue;
			}
			if (pos >= src.length()) {
				return;
			}
			pos = ls;
			return;
		}
	}

	private int column() {
		int ls = src.lastIndexOf('\n', pos - 1) + 1;
		return pos - ls;
	}

	private int lineNumber() {
		int n = 1;
		for (int i = 0; i < pos && i < src.length(); i++) {
			if (src.charAt(i) == '\n') {
				n++;
			}
		}
		return n;
	}
}
