/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.imports;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A CSV file to import, read as Redmine 7.0.3's {@code Import#read_rows} reads it with Ruby's CSV:
 * the encoding of the settings ("UTF-8" drops a byte order mark), the separator and the wrapper,
 * the row separator ("\r\n" when the settings say so, else the first line end of the file). A
 * blank line is a row without fields; an unquoted empty field is null, a quoted one "".
 * Malformed files fail with {@link ImportFileException} as Ruby's CSV does.
 */
public final class CsvFile {

	/** {@code Setting::ENCODINGS}: the encodings the settings offer. */
	public static final List<String> ENCODINGS = List.of("US-ASCII", "windows-1250", "windows-1251", "windows-1252", "windows-1253",
			"windows-1254", "windows-1255", "windows-1256", "windows-1257", "windows-1258", "windows-31j", "windows-874", "ISO-2022-JP",
			"ISO-8859-1", "ISO-8859-2", "ISO-8859-3", "ISO-8859-4", "ISO-8859-5", "ISO-8859-6", "ISO-8859-7", "ISO-8859-8", "ISO-8859-9",
			"ISO-8859-13", "ISO-8859-15", "KOI8-R", "UTF-8", "UTF-16", "UTF-16BE", "UTF-16LE", "EUC-JP", "Shift_JIS", "CP932", "CP949",
			"GB18030", "GBK", "EUC-KR", "Big5", "Big5-HKSCS", "TIS-620");

	/** Ruby's names that Java knows by another name. */
	private static final Map<String, String> JAVA_NAMES = Map.of("cp932", "windows-31j", "cp949", "x-windows-949", "big5-hkscs", "Big5-HKSCS",
			"tis-620", "TIS-620");

	private CsvFile() {
	}

	/** The Java charset of an encoding of {@link #ENCODINGS}, or null. */
	public static Charset charset(String encoding) {
		if (encoding == null || ENCODINGS.stream().noneMatch(e -> e.equalsIgnoreCase(encoding))) {
			return null;
		}
		try {
			return Charset.forName(JAVA_NAMES.getOrDefault(encoding.toLowerCase(Locale.ROOT), encoding));
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	/** Whether the bytes are valid in the encoding ({@code String#valid_encoding?}). */
	public static boolean valid(byte[] bytes, Charset cs) {
		try {
			decoder(cs).decode(ByteBuffer.wrap(bytes));
			return true;
		} catch (CharacterCodingException e) {
			return false;
		}
	}

	private static java.nio.charset.CharsetDecoder decoder(Charset cs) {
		return cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
	}

	/** The text of the file in the encoding; {@link ImportFileException#encoding} when it is not valid. */
	public static String decode(byte[] bytes, String encoding) {
		String enc = encoding == null || encoding.isBlank() ? "UTF-8" : encoding;
		Charset cs = charset(enc);
		if (cs == null) {
			throw ImportFileException.encoding(enc);
		}
		int offset = 0;
		if (cs.equals(StandardCharsets.UTF_8) && bytes.length >= 3 && (bytes[0] & 0xff) == 0xef && (bytes[1] & 0xff) == 0xbb
				&& (bytes[2] & 0xff) == 0xbf) {
			offset = 3; // "bom|UTF-8"
		}
		try {
			return decoder(cs).decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset)).toString();
		} catch (CharacterCodingException e) {
			throw ImportFileException.encoding(enc);
		}
	}

	/**
	 * The rows of the text. {@code newline} "" finds the row separator (Ruby's {@code :auto}: the
	 * first "\r\n", "\n" or "\r"); {@code separator} and {@code wrapper} are used when they are one
	 * character (else "," and '"').
	 */
	public static List<List<String>> parse(String text, String separator, String wrapper, String newline) {
		char sep = separator != null && separator.length() == 1 ? separator.charAt(0) : ',';
		char quote = wrapper != null && wrapper.length() == 1 ? wrapper.charAt(0) : '"';
		String rowSep = newline != null && !newline.isEmpty() ? newline : autoRowSep(text);
		List<List<String>> rows = new ArrayList<>();
		int n = text.length();
		int i = 0;
		int line = 1;
		while (i < n) {
			// a line that is just the row separator: a row without fields
			if (text.startsWith(rowSep, i)) {
				rows.add(Collections.emptyList());
				i += rowSep.length();
				line++;
				continue;
			}
			List<String> row = new ArrayList<>();
			int rowLine = line;
			while (true) {
				String field;
				if (i < n && text.charAt(i) == quote) {
					StringBuilder sb = new StringBuilder();
					i++;
					while (true) {
						if (i >= n) {
							throw ImportFileException.csv("Unclosed quoted field in line " + rowLine + ".");
						}
						char c = text.charAt(i);
						if (c == quote) {
							if (i + 1 < n && text.charAt(i + 1) == quote) {
								sb.append(quote);
								i += 2;
								continue;
							}
							i++;
							break;
						}
						if (c == '\n') {
							line++;
						}
						sb.append(c);
						i++;
					}
					field = sb.toString();
					if (i < n && text.charAt(i) != sep && !text.startsWith(rowSep, i)) {
						throw ImportFileException.csv("Any value after quoted field isn't allowed in line " + rowLine + ".");
					}
				} else {
					int start = i;
					while (i < n && text.charAt(i) != sep && !text.startsWith(rowSep, i)) {
						char c = text.charAt(i);
						if (c == quote) {
							throw ImportFileException.csv("Illegal quoting in line " + rowLine + ".");
						}
						if (c == '\r' || c == '\n') {
							throw ImportFileException.csv("Unquoted fields do not allow new line <" + (c == '\r' ? "\"\\r\"" : "\"\\n\"")
									+ "> in line " + rowLine + ".");
						}
						i++;
					}
					field = i == start ? null : text.substring(start, i);
				}
				row.add(field);
				if (i < n && text.charAt(i) == sep) {
					i++;
					continue;
				}
				if (i < n) {
					i += rowSep.length(); // the row separator
				}
				line++;
				break;
			}
			rows.add(row);
		}
		return rows;
	}

	private static String autoRowSep(String text) {
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\n') {
				return "\n";
			}
			if (c == '\r') {
				return i + 1 < text.length() && text.charAt(i + 1) == '\n' ? "\r\n" : "\r";
			}
		}
		return "\n";
	}

	/** Rails' {@code blank?} of a string: empty or whitespace only. */
	public static boolean blank(String s) {
		if (s == null) {
			return true;
		}
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) {
				return false;
			}
		}
		return true;
	}

	/** The value of a field: null when blank ({@code presence}). */
	public static String presence(String s) {
		return blank(s) ? null : s;
	}
}
