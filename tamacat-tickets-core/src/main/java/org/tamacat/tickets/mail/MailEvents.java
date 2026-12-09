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

	/** An event: a new issue, a new journal, a new or changed wiki content. */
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

	public static void add(Event e) {
		List<Event> l = CURRENT.get();
		if (l != null) {
			l.add(e);
		}
	}
}
