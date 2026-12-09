/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.mail;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Redmine's {@code Redmine::Acts::Mentionable}: the logins mentioned with {@code @login} in a
 * text, without quoted lines and preformatted blocks.
 */
public final class Mentions {

	private static final String PUNCT = "[\\p{Punct}\\p{IsPunctuation}]";

	/** {@code MENTION_PATTERN} (Ruby's {@code ^} and {@code $} are line anchors). */
	private static final Pattern MENTION = Pattern.compile("(?:^|\\W)@([A-Za-z0-9_\\-@.]*?)(?=(?=" + PUNCT + "[^A-Za-z0-9_/])|\\s|"
			+ PUNCT + "?$)", Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
	private static final Pattern QUOTED = Pattern.compile("\r\n(?:>\\s)+(.*?)\r\n", Pattern.DOTALL);
	private static final Pattern PRE_TEXTILE = Pattern.compile("<pre>(.*?)</pre>", Pattern.DOTALL);
	private static final Pattern PRE_MARKDOWN = Pattern.compile("(~~~|```)(.*?)(~~~|```)", Pattern.DOTALL);

	private Mentions() {
	}

	/** {@code scan_for_mentioned_users}: the mentioned logins in order (duplicates kept). */
	public static List<String> scan(String content, String textFormatting) {
		List<String> out = new ArrayList<>();
		if (content == null) {
			return out;
		}
		String c = QUOTED.matcher(content).replaceAll("");
		if ("textile".equals(textFormatting)) {
			c = PRE_TEXTILE.matcher(c).replaceAll("");
		} else if ("common_mark".equals(textFormatting)) {
			c = PRE_MARKDOWN.matcher(c).replaceAll("");
		}
		Matcher m = MENTION.matcher(c);
		while (m.find()) {
			out.add(m.group(1));
		}
		return out;
	}

	/** {@code get_mentioned_users}: the logins mentioned in the new text and not in the old one. */
	public static List<String> added(String oldContent, String newContent, String textFormatting) {
		List<String> previous = scan(oldContent, textFormatting);
		LinkedHashSet<String> out = new LinkedHashSet<>();
		for (String login : scan(newContent, textFormatting)) {
			if (!previous.contains(login)) {
				out.add(login);
			}
		}
		return List.copyOf(out);
	}
}
