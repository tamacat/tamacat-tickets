/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.attachment;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Redmine::MimeType.of: Redmine's own table first, then common types (Redmine asks MiniMime;
 * the most frequent ones are listed here).
 */
public final class MimeTypes {

	private static final Map<String, String> EXTENSIONS = new HashMap<>();

	private static void add(String type, String exts) {
		for (String e : exts.split(",")) {
			EXTENSIONS.putIfAbsent(e.strip(), type);
		}
	}

	static {
		// Redmine::MimeType::MIME_TYPES
		add("text/plain", "txt,tpl,properties,patch,diff,ini,readme,install,upgrade,sql");
		add("text/css", "css");
		add("text/html", "html,htm,xhtml");
		add("text/jsp", "jsp");
		add("text/x-c", "c,cpp,cc,h,hh");
		add("text/x-csharp", "cs");
		add("text/x-java", "java");
		add("text/x-html-template", "rhtml");
		add("text/x-perl", "pl,pm");
		add("text/x-php", "php,php3,php4,php5");
		add("text/x-python", "py");
		add("text/x-ruby", "rb,rbw,ruby,rake,erb");
		add("text/x-csh", "csh");
		add("text/x-sh", "sh");
		add("text/x-textile", "textile");
		add("text/xml", "xml,xsd,mxml");
		add("text/yaml", "yml,yaml");
		add("text/csv", "csv");
		add("text/x-po", "po");
		add("image/avif", "avif");
		add("image/gif", "gif");
		add("image/jpeg", "jpg,jpeg,jpe");
		add("image/png", "png");
		add("image/tiff", "tiff,tif");
		add("image/webp", "webp");
		add("image/x-ms-bmp", "bmp");
		add("application/illustrator", "ai");
		add("application/javascript", "js");
		add("application/pdf", "pdf");
		add("video/mp4", "mp4");
		add("video/webm", "webm");
		// MiniMime (common ones)
		add("text/markdown", "md,markdown");
		add("application/json", "json");
		add("application/zip", "zip");
		add("application/gzip", "gz");
		add("application/x-tar", "tar");
		add("application/msword", "doc");
		add("application/vnd.ms-excel", "xls");
		add("application/vnd.ms-powerpoint", "ppt");
		add("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "docx");
		add("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx");
		add("application/vnd.openxmlformats-officedocument.presentationml.presentation", "pptx");
		add("image/svg+xml", "svg");
		add("audio/mpeg", "mp3");
		add("audio/wav", "wav");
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
}
