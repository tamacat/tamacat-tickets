/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.attachment;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Redmine::MimeType.of: Redmine's own table, then MiniMime. Both are in {@code mime-types.txt},
 * taken from Redmine 7.0.3 itself (one "extension type" per line).
 */
public final class MimeTypes {

	private static final Map<String, String> EXTENSIONS = load();

	private static Map<String, String> load() {
		Map<String, String> map = new HashMap<>();
		try (InputStream in = MimeTypes.class.getResourceAsStream("mime-types.txt");
				BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
			for (String line; (line = r.readLine()) != null;) {
				if (line.isBlank() || line.startsWith("#")) {
					continue;
				}
				int sp = line.indexOf(' ');
				map.put(line.substring(0, sp), line.substring(sp + 1).strip());
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return Map.copyOf(map);
	}

	private MimeTypes() {
	}

	/** The type of a file name by its extension, or null when unknown. */
	public static String of(String name) {
		String ext = AttachmentService.extname(name == null ? "" : name);
		if (ext.isEmpty()) {
			return null;
		}
		return EXTENSIONS.get(ext.substring(1).toLowerCase(Locale.ROOT));
	}

	/** Redmine::MimeType.is_type?: the main type ("text", "image", ...) of the name's type. */
	public static boolean isType(String type, String name) {
		String t = of(name);
		return t != null && t.substring(0, t.indexOf('/') < 0 ? t.length() : t.indexOf('/')).equals(type);
	}
}
