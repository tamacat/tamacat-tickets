/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.mail;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One notification mail for one recipient, as Redmine's Mailer builds it (one mail per user).
 *
 * @param event   what the mail is about: {@code issue_add}, {@code issue_edit},
 *                {@code wiki_content_added}, {@code wiki_content_updated}, {@code test_email}
 * @param userId  the recipient user, or null
 * @param to      the recipient's addresses (the default address and those with {@code notify})
 * @param from    the {@code From} header, unencoded ({@code "Name" <address>})
 * @param subject the subject, unencoded
 * @param headers the other header fields in order ({@code Message-ID}, {@code References},
 *                {@code X-Redmine-*}, {@code List-Id}, ...), unencoded
 * @param text    the plain text body
 * @param html    the HTML body, or null for a plain text mail ({@code plain_text_mail})
 */
public record MailMessage(String event, Long userId, List<String> to, String from, String subject, Map<String, String> headers,
		String text, String html) {

	public MailMessage {
		Objects.requireNonNull(event, "event");
		to = List.copyOf(to);
		Objects.requireNonNull(from, "from");
		Objects.requireNonNull(subject, "subject");
		headers = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(headers));
		Objects.requireNonNull(text, "text");
	}

	/** A header field's value, or null. */
	public String header(String name) {
		for (Map.Entry<String, String> e : headers.entrySet()) {
			if (e.getKey().equalsIgnoreCase(name)) {
				return e.getValue();
			}
		}
		return null;
	}
}
