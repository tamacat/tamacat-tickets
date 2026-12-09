/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.mail;

import java.util.Map;

/**
 * The texts of the mails in the recipient's language ({@code en} or {@code ja}); the web module
 * gives its message bundle, so the mails use the same wording as the screens.
 */
@FunctionalInterface
public interface MailTexts {

	/** The message, or the key itself when there is none. */
	String get(String lang, String key);

	/** The message with {@code {name}} placeholders replaced. */
	default String format(String lang, String key, Map<String, String> args) {
		String s = get(lang, key);
		for (Map.Entry<String, String> e : args.entrySet()) {
			s = s.replace("{" + e.getKey() + "}", e.getValue() == null ? "" : e.getValue());
		}
		return s;
	}

	/** {@code en} or {@code ja} for a Redmine language code (empty: the default language). */
	static String lang(String userLanguage, String defaultLanguage) {
		String l = userLanguage == null || userLanguage.isBlank() ? defaultLanguage : userLanguage;
		return l != null && l.strip().toLowerCase(java.util.Locale.ROOT).startsWith("ja") ? "ja" : "en";
	}
}
