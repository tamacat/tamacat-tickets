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
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * What kind of file an attachment is, as Redmine 7.0.3's {@code Attachment} predicates decide by
 * the file name, and which view its preview page ({@code AttachmentsController#show}) uses.
 */
public final class AttachmentKinds {

	/** The views of the preview page. */
	public enum View {
		DIFF, IMAGE, PDF, TEXT, VIDEO, AUDIO, OTHER;

		public String id() {
			return name().toLowerCase(java.util.Locale.ROOT);
		}
	}

	private static final Pattern IMAGE = Pattern.compile("\\.(avif|bmp|gif|jpg|jpe|jpeg|png|webp)$", Pattern.CASE_INSENSITIVE);
	private static final Pattern DIFF = Pattern.compile("\\.(patch|diff)$", Pattern.CASE_INSENSITIVE);
	private static final List<Pattern> ROUGE = rouge();

	private AttachmentKinds() {
	}

	/** Attachment#image?: an image file name that thumbnails are made of. */
	public static boolean image(String filename) {
		return filename != null && IMAGE.matcher(filename).find();
	}

	/** Attachment#is_text?: a text type, or a file name a syntax highlighter knows. */
	public static boolean text(String filename) {
		return MimeTypes.isType("text", filename) || highlightable(filename);
	}

	/** Attachment#is_image? (by the type: SVG too). */
	public static boolean imageType(String filename) {
		return MimeTypes.isType("image", filename);
	}

	public static boolean diff(String filename) {
		return filename != null && DIFF.matcher(filename).find();
	}

	public static boolean pdf(String filename) {
		return "application/pdf".equals(MimeTypes.of(filename));
	}

	public static boolean markdown(String filename) {
		return "text/markdown".equals(MimeTypes.of(filename));
	}

	public static boolean textile(String filename) {
		return "text/x-textile".equals(MimeTypes.of(filename));
	}

	/**
	 * The view of AttachmentsController#show: diff, image, PDF, text up to
	 * {@code file_max_size_displayed} KB, then (no Markdownizer) video, audio or "no preview".
	 */
	public static View view(String filename, long filesize, long maxDisplayedKb) {
		if (diff(filename)) {
			return View.DIFF;
		}
		if (imageType(filename)) {
			return View.IMAGE;
		}
		if (pdf(filename)) {
			return View.PDF;
		}
		if (text(filename) && filesize <= maxDisplayedKb * 1024) {
			return View.TEXT;
		}
		if (MimeTypes.isType("video", filename)) {
			return View.VIDEO;
		}
		if (MimeTypes.isType("audio", filename)) {
			return View.AUDIO;
		}
		return View.OTHER;
	}

	// ---- Rouge::Lexer.guesses(filename:) ---------------------------------------------------------

	/** Redmine::SyntaxHighlighting.filename_supported?: a lexer's glob matches the base name. */
	static boolean highlightable(String filename) {
		if (filename == null) {
			return false;
		}
		String base = filename.substring(Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\')) + 1);
		for (Pattern p : ROUGE) {
			if (p.matcher(base).matches()) {
				return true;
			}
		}
		return false;
	}

	private static List<Pattern> rouge() {
		List<Pattern> list = new ArrayList<>();
		try (InputStream in = AttachmentKinds.class.getResourceAsStream("rouge-filenames.txt");
				BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
			for (String line; (line = r.readLine()) != null;) {
				if (!line.isEmpty() && !line.startsWith("#")) {
					list.add(glob(line));
				}
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return List.copyOf(list);
	}

	/** File.fnmatch? with FNM_DOTMATCH | FNM_CASEFOLD (no FNM_PATHNAME, no braces). */
	static Pattern glob(String glob) {
		StringBuilder re = new StringBuilder();
		for (int i = 0; i < glob.length(); i++) {
			char c = glob.charAt(i);
			switch (c) {
			case '*' -> re.append(".*");
			case '?' -> re.append('.');
			case '\\' -> {
				if (i + 1 < glob.length()) {
					re.append(Pattern.quote(String.valueOf(glob.charAt(++i))));
				} else {
					re.append("\\\\");
				}
			}
			case '[' -> {
				int end = glob.indexOf(']', i + 2);
				if (end < 0) {
					re.append("\\[");
				} else {
					String set = glob.substring(i + 1, end);
					boolean negate = set.startsWith("!") || set.startsWith("^");
					if (negate) {
						set = set.substring(1);
					}
					re.append('[').append(negate ? "^" : "").append(set.replace("\\", "\\\\").replace("[", "\\[")).append(']');
					i = end;
				}
			}
			default -> re.append(Pattern.quote(String.valueOf(c)));
			}
		}
		return Pattern.compile(re.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL);
	}
}
