/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.mail;

import java.util.ArrayList;
import java.util.List;

/**
 * What happened in the current unit of work that may need a notification mail (Redmine's
 * {@code after_create_commit} / {@code after_update_commit} callbacks). The services record the
 * events as they write; the caller opens a scope with {@link #begin()}, runs the work and, when
 * it succeeded, hands {@link #end()} to the {@link Notifier}. Outside a scope nothing is kept.
 */
public final class MailEvents {

	/** An event: a new issue, a new journal, a new or changed wiki content, an account mail. */
	public sealed interface Event {
	}

	public record IssueAdded(long issueId) implements Event {
	}

	public record JournalAdded(long journalId) implements Event {
	}

	/** A new wiki page's content. */
	public record WikiContentAdded(long contentId) implements Event {
	}

	/** A wiki page's text changed; {@code oldText} is the text before. */
	public record WikiContentUpdated(long contentId, String oldText) implements Event {
	}

	/** A news added (T-601, {@code news_added}). */
	public record NewsAdded(long newsId) implements Event {
	}

	/** A comment on a news (T-601, {@code news_comment_added}). */
	public record NewsCommentAdded(long commentId) implements Event {
	}

	/** A forum message posted: a topic or a reply (T-602, {@code message_posted}). */
	public record MessagePosted(long messageId) implements Event {
	}

	/** A document was added (T-603); the author is the user who added it ({@code User.current}). */
	public record DocumentAdded(long documentId, long authorId) implements Event {
	}

	/** Files were added to a document (T-603, {@code Mailer.deliver_attachments_added}). */
	public record AttachmentsAdded(java.util.List<Long> attachmentIds) implements Event {
	}

	/** {@code Mailer.deliver_lost_password}: the recovery token, to the address the user gave. */
	public record LostPassword(long userId, String token, String recipient) implements Event {
	}

	/** {@code Mailer.deliver_register}: the activation token of a self-registered user. */
	public record Register(long userId, String token) implements Event {
	}

	/** {@code Mailer.deliver_account_activation_request}: to the active administrators. */
	public record ActivationRequest(long newUserId) implements Event {
	}

	/** {@code Mailer.deliver_account_activated}: an administrator activated a registered user. */
	public record AccountActivated(long userId) implements Event {
	}

	/** {@code Mailer.deliver_password_updated} (a security notification). */
	public record PasswordUpdated(long userId, long senderId, String remoteIp) implements Event {
	}

	/**
	 * A two-factor authentication security notification ({@code Redmine::Twofa::Base}): paired,
	 * unpaired, new backup codes, a backup code used. {@code senderId} is Redmine's
	 * {@code User.current}: null when signing in (the anonymous user).
	 */
	/** {@code Mailer.deliver_settings_updated}: settings with security notifications changed (by {@code senderId}). */
	public record SettingsUpdated(Long senderId, java.util.List<String> names, String remoteIp) implements Event {
	}

	public record Twofa(long userId, Long senderId, String kind, String remoteIp) implements Event {
		public static final String PAIRED = "paired";
		public static final String UNPAIRED = "unpaired";
		public static final String BACKUP_CODES_GENERATED = "backupCodesGenerated";
		public static final String BACKUP_CODE_USED = "backupCodeUsed";
	}

	private static final ThreadLocal<List<Event>> CURRENT = new ThreadLocal<>();

	private MailEvents() {
	}

	public static void begin() {
		CURRENT.set(new ArrayList<>());
	}

	/** The events since {@link #begin()}, in order; the scope is closed. */
	public static List<Event> end() {
		List<Event> l = CURRENT.get();
		CURRENT.remove();
		return l == null ? List.of() : List.copyOf(l);
	}

	/**
	 * Runs the work without collecting its events ({@code issue.notify = false} of an import, T-502):
	 * the request's events so far are kept.
	 */
	public static <T> T without(java.util.function.Supplier<T> work) {
		List<Event> l = CURRENT.get();
		CURRENT.remove();
		try {
			return work.get();
		} finally {
			if (l != null) {
				CURRENT.set(l);
			}
		}
	}

	public static void add(Event e) {
		List<Event> l = CURRENT.get();
		if (l != null) {
			l.add(e);
		}
	}
}
