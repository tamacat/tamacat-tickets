/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.tamacat.tickets.user.UserAccount;

/**
 * Session and request attributes (prefix {@code ttkt.}, DESIGN.md 1.5): the signed-in user id,
 * the CSRF token and the language. The user row itself is read again on each request
 * ({@link org.tamacat.tickets.web.filter.AuthFilter}), so a user locked or changed in Redmine
 * is affected at once.
 */
public final class WebSession {

	static final String USER_ID = "ttkt.userId";
	static final String CSRF = "ttkt.csrf";
	static final String LOCALE = "ttkt.locale";
	static final String SUDO = "ttkt.sudo";
	/** When the session was signed in (the password must not have changed since). */
	static final String SIGNED_IN_AT = "ttkt.signedInAt";
	/** The two-factor scheme the session was first used with ("" for none). */
	static final String TWOFA = "ttkt.twofa";

	/** Redmine's sudo mode: a password entered in the last 15 minutes (sudo_mode_timeout). */
	public static final java.time.Duration SUDO_TIMEOUT = java.time.Duration.ofMinutes(15);

	public static boolean sudoActive(HttpServletRequest req, java.time.Instant now) {
		HttpSession s = req.getSession(false);
		return s != null && s.getAttribute(SUDO) instanceof java.time.Instant t && t.plus(SUDO_TIMEOUT).isAfter(now);
	}

	public static void sudo(HttpServletRequest req, java.time.Instant now) {
		req.getSession(true).setAttribute(SUDO, now);
	}

	static final String TWOFA_USER = "ttkt.twofa.user";
	static final String TWOFA_SINCE = "ttkt.twofa.since";
	static final String TWOFA_FAILURES = "ttkt.twofa.failures";

	/** The password was right; the user is not signed in until the second step. */
	/**
	 * Redmine's {@code session[:must_activate_twofa]}: set at sign-in for a user who must set up
	 * two-factor authentication (T-305); the user reaches only that page until it is done.
	 */
	public static void setMustActivateTwofa(HttpServletRequest req, boolean must) {
		HttpSession s = req.getSession(true);
		if (must) {
			s.setAttribute(MUST_ACTIVATE_TWOFA, Boolean.TRUE);
		} else {
			s.removeAttribute(MUST_ACTIVATE_TWOFA);
		}
	}

	public static boolean mustActivateTwofa(HttpServletRequest req) {
		HttpSession s = req.getSession(false);
		return s != null && Boolean.TRUE.equals(s.getAttribute(MUST_ACTIVATE_TWOFA));
	}

	private static final String MUST_ACTIVATE_TWOFA = "ttkt.mustActivateTwofa";

	public static void startTwofa(HttpServletRequest req, long userId, java.time.Instant now) {
		HttpSession s = req.getSession(true);
		s.setAttribute(TWOFA_USER, userId);
		s.setAttribute(TWOFA_SINCE, now);
		s.setAttribute(TWOFA_FAILURES, 0);
	}

	/** The user of the pending second step, when started in the last 2 minutes (Redmine's twofa session). */
	public static Long twofaUser(HttpServletRequest req, java.time.Instant now) {
		HttpSession s = req.getSession(false);
		if (s == null || !(s.getAttribute(TWOFA_USER) instanceof Long id) || !(s.getAttribute(TWOFA_SINCE) instanceof java.time.Instant t)) {
			return null;
		}
		if (t.plus(java.time.Duration.ofMinutes(2)).isBefore(now)) {
			endTwofa(req);
			return null;
		}
		return id;
	}

	/** Counts a wrong code; returns the number of wrong codes so far. */
	public static int twofaFailed(HttpServletRequest req) {
		HttpSession s = req.getSession(true);
		int n = (s.getAttribute(TWOFA_FAILURES) instanceof Integer i ? i : 0) + 1;
		s.setAttribute(TWOFA_FAILURES, n);
		return n;
	}

	public static void endTwofa(HttpServletRequest req) {
		HttpSession s = req.getSession(false);
		if (s != null) {
			s.removeAttribute(TWOFA_USER);
			s.removeAttribute(TWOFA_SINCE);
			s.removeAttribute(TWOFA_FAILURES);
		}
	}
	static final String FLASH = "ttkt.flash";
	static final String RECOVERY_TOKEN = "ttkt.recoveryToken";
	static final String REGISTERED_USER = "ttkt.registeredUserId";

	/**
	 * A message for the next page shown (Redmine's {@code flash}): {@code notice} or
	 * {@code error}, the message key and its {name} parameters.
	 */
	public record Flash(String type, String key, java.util.Map<String, String> params) implements java.io.Serializable {
		private static final long serialVersionUID = 1L;
	}

	public static void flash(HttpServletRequest req, String type, String key, java.util.Map<String, String> params) {
		req.getSession(true).setAttribute(FLASH, new Flash(type, key, new java.util.HashMap<>(params)));
	}

	/** The flash message, removed from the session (shown once), or null. */
	public static Flash takeFlash(HttpServletRequest req) {
		HttpSession s = req.getSession(false);
		if (s == null || !(s.getAttribute(FLASH) instanceof Flash f)) {
			return null;
		}
		s.removeAttribute(FLASH);
		return f;
	}

	/** {@code session[:password_recovery_token]}: kept out of the URL once the page is open. */
	public static void setRecoveryToken(HttpServletRequest req, String token) {
		if (token == null) {
			HttpSession s = req.getSession(false);
			if (s != null) {
				s.removeAttribute(RECOVERY_TOKEN);
			}
		} else {
			req.getSession(true).setAttribute(RECOVERY_TOKEN, token);
		}
	}

	public static String recoveryToken(HttpServletRequest req) {
		HttpSession s = req.getSession(false);
		return s != null && s.getAttribute(RECOVERY_TOKEN) instanceof String t ? t : null;
	}

	/** {@code session[:registered_user_id]}: the not yet activated user who may ask for a new activation mail. */
	public static void setRegisteredUser(HttpServletRequest req, long userId) {
		req.getSession(true).setAttribute(REGISTERED_USER, userId);
	}

	/** The registered user, removed from the session ({@code session.delete}), or null. */
	public static Long takeRegisteredUser(HttpServletRequest req) {
		HttpSession s = req.getSession(false);
		if (s == null || !(s.getAttribute(REGISTERED_USER) instanceof Long id)) {
			return null;
		}
		s.removeAttribute(REGISTERED_USER);
		return id;
	}

	/** Request attribute: the {@link UserAccount} set by AuthFilter. */
	public static final String CURRENT_USER = "ttkt.currentUser";
	/** Request attribute: the UI language set by LocaleFilter. */
	public static final String REQUEST_LOCALE = "ttkt.requestLocale";

	/** UI languages (messages*.properties). */
	public static final Set<String> LOCALES = Set.of("en", "ja");

	private static final SecureRandom RANDOM = new SecureRandom();

	private WebSession() {
	}

	/** The user loaded by AuthFilter for this request, or null. */
	public static UserAccount currentUser(HttpServletRequest req) {
		return req.getAttribute(CURRENT_USER) instanceof UserAccount u ? u : null;
	}

	public static Long userId(HttpSession session) {
		return session == null ? null : session.getAttribute(USER_ID) instanceof Long id ? id : null;
	}

	/** Starts an authenticated session: new session id (fixation protection) and new CSRF token. */
	public static void login(HttpServletRequest req, long userId) {
		HttpSession s = req.getSession(true);
		req.changeSessionId();
		s.setAttribute(USER_ID, userId);
		s.setAttribute(CSRF, newToken());
		s.setAttribute(SUDO, java.time.Instant.now()); // signing in activates sudo mode (Redmine)
		s.setAttribute(SIGNED_IN_AT, java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
		s.removeAttribute(TWOFA);
	}

	/**
	 * Whether the session must end because the user's credentials changed after it was signed in:
	 * Redmine deletes the session tokens (User#destroy_tokens) when the password changes or
	 * two-factor authentication is activated, which ends the other sessions; the session that made
	 * the change signs in again ({@link #login}). A locked user is handled by AuthFilter (T-309).
	 */
	public static boolean credentialsChanged(HttpServletRequest req, UserAccount user) {
		HttpSession s = req.getSession(false);
		if (s == null) {
			return false;
		}
		String scheme = user.twofaScheme() == null ? "" : user.twofaScheme();
		String atSignIn;
		if (s.getAttribute(TWOFA) instanceof String a) {
			atSignIn = a;
		} else {
			s.setAttribute(TWOFA, scheme);
			atSignIn = scheme;
		}
		return credentialsChanged(s.getAttribute(SIGNED_IN_AT) instanceof java.time.Instant t ? t : null, atSignIn, user);
	}

	static boolean credentialsChanged(java.time.Instant signedInAt, String twofaAtSignIn, UserAccount user) {
		// passwd_changed_on has seconds: a change in the second of the sign-in counts as before it
		boolean password = signedInAt != null && user.passwdChangedOn() != null && user.passwdChangedOn().isAfter(signedInAt);
		boolean twofa = twofaAtSignIn.isEmpty() && user.twofaScheme() != null && !user.twofaScheme().isEmpty();
		return password || twofa;
	}

	public static void logout(HttpServletRequest req) {
		HttpSession s = req.getSession(false);
		if (s != null) {
			s.invalidate();
		}
	}

	/** The CSRF token of the session, created when missing (also for the anonymous login page). */
	public static String csrfToken(HttpServletRequest req) {
		HttpSession s = req.getSession(true);
		if (!(s.getAttribute(CSRF) instanceof String t)) {
			String token = newToken();
			s.setAttribute(CSRF, token);
			return token;
		}
		return t;
	}

	public static boolean csrfMatches(HttpServletRequest req, String presented) {
		HttpSession s = req.getSession(false);
		if (s == null || presented == null || !(s.getAttribute(CSRF) instanceof String expected)) {
			return false;
		}
		return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
				presented.getBytes(StandardCharsets.US_ASCII));
	}

	private static String newToken() {
		byte[] b = new byte[32];
		RANDOM.nextBytes(b);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
	}

	/** Remembers the language chosen in the user menu for this session. */
	public static void setLocale(HttpServletRequest req, String locale) {
		if (!LOCALES.contains(locale)) {
			throw new IllegalArgumentException("unsupported locale");
		}
		req.getSession(true).setAttribute(LOCALE, locale);
	}

	/** The UI language of this request (set by LocaleFilter; English before it ran). */
	public static String locale(HttpServletRequest req) {
		return req.getAttribute(REQUEST_LOCALE) instanceof String l ? l : "en";
	}

	/**
	 * The language chosen in this session, then the user's {@code users.language}, then
	 * Accept-Language, then English. Redmine languages other than en / ja fall back to English.
	 */
	public static String resolveLocale(HttpServletRequest req) {
		HttpSession s = req.getSession(false);
		if (s != null && s.getAttribute(LOCALE) instanceof String l && LOCALES.contains(l)) {
			return l;
		}
		UserAccount u = currentUser(req);
		if (u != null && !u.language().isEmpty()) {
			String lang = u.language().toLowerCase(Locale.ROOT);
			return lang.startsWith("ja") ? "ja" : "en";
		}
		Locale l = req.getLocale();
		return l != null && l.getLanguage().equals("ja") ? "ja" : "en";
	}

	/**
	 * Client address. X-Forwarded-For is trusted only from a loopback peer (a reverse proxy on the
	 * same host), and only its last entry: proxies append the address they saw, so earlier entries
	 * come from the client and could be forged.
	 */
	public static String clientIp(HttpServletRequest req) {
		String remote = req.getRemoteAddr();
		if (remote != null && (remote.equals("127.0.0.1") || remote.equals("::1") || remote.equals("0:0:0:0:0:0:0:1"))) {
			String xff = req.getHeader("X-Forwarded-For");
			if (xff != null && !xff.isBlank()) {
				String[] hops = xff.split(",");
				String last = hops[hops.length - 1].strip();
				if (last.length() <= 45 && last.matches("[0-9A-Fa-f:.]+")) {
					return last;
				}
			}
		}
		return remote;
	}
}
