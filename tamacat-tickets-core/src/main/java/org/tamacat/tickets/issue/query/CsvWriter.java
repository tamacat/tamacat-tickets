/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.query;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Redmine's {@code Redmine::Export::CSV} (Ruby's CSV): a field is quoted when it contains the
 * separator, a quote or a line break, and an empty string is quoted ({@code ""}) while a missing
 * value (null) is not; rows end with "\n". UTF-8 starts with a BOM; another encoding replaces the
 * characters it cannot encode with "?" ({@code Redmine::CodesetUtil.from_utf8}).
 */
public final class CsvWriter {

	private final StringBuilder out = new StringBuilder();
	private final String separator;
	private final Charset charset;

	/**
	 * @param encoding  "UTF-8", "CP932" (Shift_JIS for Windows) or "ISO-8859-1"; an unknown one is UTF-8
	 * @param separator "," or ";"
	 */
	public CsvWriter(String encoding, String separator) {
		this.separator = separator == null || separator.isEmpty() ? "," : separator;
		this.charset = charset(encoding);
	}

	/** The Java charset of a Ruby encoding name. */
	public static Charset charset(String encoding) {
		if (encoding == null) {
			return StandardCharsets.UTF_8;
		}
		return switch (encoding.strip().toUpperCase(java.util.Locale.ROOT)) {
			case "CP932", "WINDOWS-31J", "SHIFT_JIS" -> Charset.forName("windows-31j");
			case "ISO-8859-1" -> StandardCharsets.ISO_8859_1;
			default -> StandardCharsets.UTF_8;
		};
	}

	public CsvWriter row(List<String> fields) {
		for (int i = 0; i < fields.size(); i++) {
			if (i > 0) {
				out.append(separator);
			}
			String f = fields.get(i);
			if (f == null) {
				continue;
			}
			if (f.isEmpty() || f.contains(separator) || f.indexOf('"') >= 0 || f.indexOf('\r') >= 0 || f.indexOf('\n') >= 0) {
				out.append('"').append(f.replace("\"", "\"\"")).append('"');
			} else {
				out.append(f);
			}
		}
		out.append('\n');
		return this;
	}

	public byte[] toBytes() {
		if (charset.equals(StandardCharsets.UTF_8)) {
			byte[] body = out.toString().getBytes(StandardCharsets.UTF_8);
			byte[] all = new byte[body.length + 3];
			all[0] = (byte) 0xEF;
			all[1] = (byte) 0xBB;
			all[2] = (byte) 0xBF;
			System.arraycopy(body, 0, all, 3, body.length);
			return all;
		}
		CharsetEncoder enc = charset.newEncoder().onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)
				.replaceWith(new byte[] { '?' });
		try {
			ByteBuffer b = enc.encode(CharBuffer.wrap(out));
			ByteArrayOutputStream o = new ByteArrayOutputStream(b.remaining());
			o.write(b.array(), b.arrayOffset() + b.position(), b.remaining());
			return o.toByteArray();
		} catch (CharacterCodingException e) {
			throw new IllegalStateException(e);
		}
	}

	public Charset charset() {
		return charset;
	}
}
