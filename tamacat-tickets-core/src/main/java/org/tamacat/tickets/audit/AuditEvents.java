/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.audit;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The audit events of the current request (T-307): added where they happen, recorded by the web
 * layer at the end of the request with the result (success, failure, denied) its status gives,
 * unless an event carries its own result. As {@link org.tamacat.tickets.mail.MailEvents}.
 */
public final class AuditEvents {

	/**
	 * An event and, when known where it happens, its result and who: the user signed in by the
	 * request, or (userId null) the login given when nobody is signed in.
	 */
	public record Pending(AuditLog.Event event, AuditLog.Result result, Long userId, String login) {
	}

	private static final ThreadLocal<List<Pending>> EVENTS = new ThreadLocal<>();

	private AuditEvents() {
	}

	public static void begin() {
		EVENTS.set(new ArrayList<>());
	}

	/** The events added since {@link #begin()}; none are collected after this. */
	public static List<Pending> end() {
		List<Pending> l = EVENTS.get();
		EVENTS.remove();
		return l == null ? List.of() : l;
	}

	/** An event whose result is the request's. */
	public static void add(String category, String action, String targetType, Object targetId, Map<String, ?> detail) {
		add(new AuditLog.Event(category, action, targetType, targetId == null ? null : targetId.toString(), detail), null, null, null);
	}

	/** An event with its own result, by the user (when known) and the login given. */
	public static void add(AuditLog.Event event, AuditLog.Result result, Long userId, String login) {
		List<Pending> l = EVENTS.get();
		if (l != null) {
			l.add(new Pending(event, result, userId, login));
		}
	}
}
