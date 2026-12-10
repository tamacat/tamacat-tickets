/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.web.session.SessionTokens;
import org.tamacat.tickets.web.session.SessionTokens.Entry;
import org.tamacat.tickets.web.session.SessionTokens.Flow;
import org.tamacat.tickets.web.session.SessionTokens.Session;

/**
 * The session of a request (DESIGN.md 1.5, 5.7), kept in signed cookies instead of server memory
 * (T-407, {@link SessionTokens}): the signed-in user id, the CSRF token, the language, Redmine's
 * sudo mode, plus the short-lived state of sign-in steps and the message for the next page. The
 * user row itself is read again on each request ({@link org.tamacat.tickets.web.filter.AuthFilter}),
 * so a user locked or changed in Redmine is affected at once.
 * <p>
 * {@link org.tamacat.tickets.web.filter.SessionFilter} binds the request; the cookies are read on
 * first use and every change is sent back at once as a Set-Cookie header (all changes happen
 * before the response body is written). The container's {@code HttpSession} is not used.
 */
public final class WebSession {

	/** Request attribute: the {@link UserAccount} set by AuthFilter. */
	public static final String CURRENT_USER = "ttkt.currentUser";
	/** Request attribute: the UI language set by LocaleFilter. */
	public static final String REQUEST_LOCALE = "ttkt.requestLocale";
	private static final String CONTEXT = "ttkt.session";

	/** UI languages (messages*.properties). */
	public static final Set<String> LOCALES = Set.of("en", "ja");

	/** Redmine's sudo mode: a password entered in the last 15 minutes (sudo_mode_timeout). */
	public static final Duration SUDO_TIMEOUT = Duration.ofMinutes(15);
	/** Redmine's twofa session: the code within 2 minutes of the password. */
	static final long TWOFA_SECONDS = 120;

	/** Purposes of a WebAuthn challenge (T-403). */
	public enum Ceremony {
		REGISTER, LOGIN, SECOND_STEP
	}

	private static final class Context {
		final HttpServletRequest req;
		final HttpServletResponse res;
		final SessionTokens tokens;
		final long now;
		boolean sessionLoaded;
		Session session;
		Flow flow;

		Context(HttpServletRequest req, HttpServletResponse res, SessionTokens tokens, long now) {
			this.req = req;
			this.res = res;
			this.tokens = tokens;
			this.now = now;
		}
	}

	private WebSession() {
	}

	/** Binds the request to the session tokens (SessionFilter). Nothing is read until first use. */
	public static void bind(HttpServletRequest req, HttpServletResponse res, SessionTokens tokens, long nowEpochSecond) {
		req.setAttribute(CONTEXT, new Context(req, res, tokens, nowEpochSecond));
	}

	private static Context context(HttpServletRequest req) {
		if (req.getAttribute(CONTEXT) instanceof Context c) {
			return c;
		}
		throw new IllegalStateException("request is not bound to a session (SessionFilter)");
	}

	private static Session session(Context c) {
		if (!c.sessionLoaded) {
			c.sessionLoaded = true;
			String token = cookie(c.req, SessionTokens.SESSION_COOKIE);
			c.session = c.tokens.readSession(token, c.now);
			if (c.session == null && token != null) {
				clearCookie(c, SessionTokens.SESSION_COOKIE); // expired, signed out elsewhere or tampered
			} else if (c.tokens.needsRefresh(c.session, c.now)) {
				saveSession(c); // sliding idle timeout
			}
		}
		return c.session;
	}

	/** The session, an anonymous one (new CSRF token) when there is none. */
	private static Session sessionOrAnonymous(Context c) {
		if (session(c) == null) {
			c.session = Session.anonymous(SessionTokens.newToken(), null, c.now);
		}
		return c.session;
	}

	private static Flow flow(Context c) {
		if (c.flow == null) {
			c.flow = c.tokens.readFlow(cookie(c.req, SessionTokens.FLOW_COOKIE), c.now);
		}
		return c.flow;
	}

	// ---- the signed-in user ----

	/** The user loaded by AuthFilter for this request, or null. */
	public static UserAccount currentUser(HttpServletRequest req) {
		return req.getAttribute(CURRENT_USER) instanceof UserAccount u ? u : null;
	}

	/** The signed-in user id of the session cookie (not yet checked against the database), or null. */
	public static Long userId(HttpServletRequest req) {
		Session s = session(context(req));
		return s != null && s.signedIn() ? s.userId() : null;
	}

	/**
	 * Starts an authenticated session: new token (fixation protection) and new CSRF token; signing
	 * in activates sudo mode (Redmine). The language chosen before signing in is kept.
	 */
	public static void login(HttpServletRequest req, long userId) {
		Context c = context(req);
		c.tokens.keys().forSignIn(userId);
		String locale = session(c) == null ? null : c.session.locale();
		c.session = new Session(userId, SessionTokens.newToken(), c.now, c.now, c.now, locale, null, false);
		saveSession(c);
		Flow f = flow(c);
		f.twofaUser = null;
		f.challenges.clear();
		saveFlow(c);
	}

	/** Removes the session cookies of this browser (the caller replaces the session key to end the other sessions). */
	public static void logout(HttpServletRequest req) {
		Context c = context(req);
		session(c);
		c.session = null;
		c.flow = new Flow();
		clearCookie(c, SessionTokens.SESSION_COOKIE);
		clearCookie(c, SessionTokens.FLOW_COOKIE);
	}

	/**
	 * Whether the session must end because the user's credentials changed after it was signed in:
	 * Redmine deletes the session tokens (User#destroy_tokens) when the password changes or
	 * two-factor authentication is activated, which ends the other sessions; the session that made
	 * the change signs in again ({@link #login}). A locked user is handled by AuthFilter (T-309).
	 */
	public static boolean credentialsChanged(HttpServletRequest req, UserAccount user) {
		Context c = context(req);
		Session s = session(c);
		if (s == null || !s.signedIn()) {
			return false;
		}
		String scheme = user.twofaScheme() == null ? "" : user.twofaScheme();
		if (s.twofa() == null) {
			// the first request after signing in: remember the scheme the session started with
			c.session = s.withTwofa(scheme);
			saveSession(c);
		}
		return credentialsChanged(Instant.ofEpochSecond(s.authTime()), s.twofa() == null ? scheme : s.twofa(), user);
	}

	static boolean credentialsChanged(Instant signedInAt, String twofaAtSignIn, UserAccount user) {
		// passwd_changed_on has seconds: a change in the second of the sign-in counts as before it
		boolean password = signedInAt != null && user.passwdChangedOn() != null && user.passwdChangedOn().isAfter(signedInAt);
		boolean twofa = twofaAtSignIn.isEmpty() && user.twofaScheme() != null && !user.twofaScheme().isEmpty();
		return password || twofa;
	}

	// ---- Redmine's sudo mode ----

	public static boolean sudoActive(HttpServletRequest req, Instant now) {
		Session s = session(context(req));
		return s != null && s.signedIn() && s.sudo() > 0 && Instant.ofEpochSecond(s.sudo()).plus(SUDO_TIMEOUT).isAfter(now);
	}

	public static void sudo(HttpServletRequest req, Instant now) {
		Context c = context(req);
		Session s = session(c);
		if (s != null && s.signedIn()) {
			c.session = s.withSudo(now.getEpochSecond());
			saveSession(c);
		}
	}

	// ---- two-factor authentication (T-112, T-305) ----

	/**
	 * Redmine's {@code session[:must_activate_twofa]}: set at sign-in for a user who must set up
	 * two-factor authentication (T-305); the user reaches only that page until it is done.
	 */
	public static void setMustActivateTwofa(HttpServletRequest req, boolean must) {
		Context c = context(req);
		Session s = session(c);
		if (s != null && s.signedIn() && s.mustActivateTwofa() != must) {
			c.session = s.withMustActivateTwofa(must);
			saveSession(c);
		}
	}

	public static boolean mustActivateTwofa(HttpServletRequest req) {
		Session s = session(context(req));
		return s != null && s.signedIn() && s.mustActivateTwofa();
	}

	/** The password was right; the user is not signed in until the second step. */
	public static void startTwofa(HttpServletRequest req, long userId, Instant now) {
		Context c = context(req);
		Session s = session(c);
		if (s != null && s.signedIn()) {
			c.session = Session.anonymous(s.csrf(), s.locale(), c.now);
			saveSession(c);
		}
		Flow f = flow(c);
		f.twofaUser = userId;
		f.twofaSince = now.getEpochSecond();
		f.twofaFailures = 0;
		saveFlow(c);
	}

	/** The user of the pending second step, when started in the last 2 minutes (Redmine's twofa session). */
	public static Long twofaUser(HttpServletRequest req, Instant now) {
		Context c = context(req);
		Flow f = flow(c);
		if (f.twofaUser == null) {
			return null;
		}
		if (now.getEpochSecond() - f.twofaSince > TWOFA_SECONDS) {
			endTwofa(req);
			return null;
		}
		return f.twofaUser;
	}

	/** Counts a wrong code; returns the number of wrong codes so far. */
	public static int twofaFailed(HttpServletRequest req) {
		Context c = context(req);
		Flow f = flow(c);
		f.twofaFailures++;
		saveFlow(c);
		return f.twofaFailures;
	}

	public static void endTwofa(HttpServletRequest req) {
		Context c = context(req);
		Flow f = flow(c);
		if (f.twofaUser != null) {
			f.twofaUser = null;
			f.twofaFailures = 0;
			saveFlow(c);
		}
	}

	// ---- WebAuthn challenges (T-403): one per purpose, removed when used ----

	public static void setChallenge(HttpServletRequest req, Ceremony ceremony, byte[] challenge) {
		Context c = context(req);
		flow(c).challenges.put(ceremony.name(), new Entry(userId(req), Base64.getUrlEncoder().withoutPadding().encodeToString(challenge), c.now));
		saveFlow(c);
	}

	/** The challenge of the ceremony, removed (null when none, expired or issued to another user). */
	public static byte[] takeChallenge(HttpServletRequest req, Ceremony ceremony) {
		Context c = context(req);
		Entry ch = flow(c).challenges.remove(ceremony.name());
		if (ch == null) {
			return null;
		}
		saveFlow(c);
		if (c.now - ch.since() > SessionTokens.FLOW_SECONDS || !Objects.equals(ch.userId(), userId(req))) {
			return null;
		}
		try {
			return Base64.getUrlDecoder().decode(ch.value());
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	// ---- the message for the next page, recovery and activation ----

	/**
	 * A message for the next page shown (Redmine's {@code flash}): {@code notice} or
	 * {@code error}, the message key and its {name} parameters.
	 */
	public record Flash(String type, String key, Map<String, String> params) {
	}

	public static void flash(HttpServletRequest req, String type, String key, Map<String, String> params) {
		Context c = context(req);
		Flow f = flow(c);
		f.flashType = type;
		f.flashKey = key;
		f.flashParams.clear();
		f.flashParams.putAll(params);
		saveFlow(c);
	}

	/** The flash message, removed (shown once), or null. */
	public static Flash takeFlash(HttpServletRequest req) {
		Context c = context(req);
		Flow f = flow(c);
		if (f.flashKey == null) {
			return null;
		}
		Flash flash = new Flash(f.flashType, f.flashKey, new java.util.HashMap<>(f.flashParams));
		f.flashType = null;
		f.flashKey = null;
		f.flashParams.clear();
		saveFlow(c);
		return flash;
	}

	/** {@code session[:password_recovery_token]}: kept out of the URL once the page is open (encrypted in the flow cookie). */
	public static void setRecoveryToken(HttpServletRequest req, String token) {
		Context c = context(req);
		Flow f = flow(c);
		f.recovery = token == null ? null : new Entry(null, c.tokens.seal(token, "recovery"), c.now);
		saveFlow(c);
	}

	public static String recoveryToken(HttpServletRequest req) {
		Context c = context(req);
		Entry e = flow(c).recovery;
		if (e == null || c.now - e.since() > SessionTokens.FLOW_LONG_SECONDS) {
			return null;
		}
		return c.tokens.open(e.value(), "recovery");
	}

	/** An LDAP user to register with the form (T-404): the source, the login and what the source gave. */
	public record AuthSourceRegistration(long authSourceId, String login, String firstname, String lastname, String mail) {
	}

	/** {@code session[:auth_source_registration]} (signed in the flow cookie, 30 minutes); null clears it. */
	public static void setAuthSourceRegistration(HttpServletRequest req, AuthSourceRegistration r) {
		Context c = context(req);
		String value = null;
		if (r != null) {
			jakarta.json.JsonObjectBuilder b = jakarta.json.Json.createObjectBuilder().add("id", r.authSourceId()).add("login", r.login());
			if (r.firstname() != null) {
				b.add("firstname", r.firstname());
			}
			if (r.lastname() != null) {
				b.add("lastname", r.lastname());
			}
			if (r.mail() != null) {
				b.add("mail", r.mail());
			}
			value = b.build().toString();
		}
		flow(c).authSource = value == null ? null : new Entry(null, value, c.now);
		saveFlow(c);
	}

	/** The LDAP registration in progress, or null. */
	public static AuthSourceRegistration authSourceRegistration(HttpServletRequest req) {
		Context c = context(req);
		Entry e = flow(c).authSource;
		if (e == null || c.now - e.since() > SessionTokens.FLOW_LONG_SECONDS) {
			return null;
		}
		try (jakarta.json.JsonReader r = jakarta.json.Json.createReader(new java.io.StringReader(e.value()))) {
			jakarta.json.JsonObject o = r.readObject();
			return new AuthSourceRegistration(o.getJsonNumber("id").longValue(), o.getString("login"), o.getString("firstname", null),
					o.getString("lastname", null), o.getString("mail", null));
		} catch (RuntimeException ex) {
			return null;
		}
	}

	/** {@code session[:registered_user_id]}: the not yet activated user who may ask for a new activation mail. */
	public static void setRegisteredUser(HttpServletRequest req, long userId) {
		Context c = context(req);
		flow(c).registered = new Entry(null, Long.toString(userId), c.now);
		saveFlow(c);
	}

	/** The registered user, removed ({@code session.delete}), or null. */
	public static Long takeRegisteredUser(HttpServletRequest req) {
		Context c = context(req);
		Flow f = flow(c);
		Entry e = f.registered;
		if (e == null) {
			return null;
		}
		f.registered = null;
		saveFlow(c);
		if (c.now - e.since() > SessionTokens.FLOW_LONG_SECONDS) {
			return null;
		}
		try {
			return Long.valueOf(e.value());
		} catch (NumberFormatException ex) {
			return null;
		}
	}

	// ---- CSRF ----

	/** The CSRF token of the session, created when missing (also for the anonymous login page). */
	public static String csrfToken(HttpServletRequest req) {
		Context c = context(req);
		if (session(c) == null) {
			sessionOrAnonymous(c);
			saveSession(c);
		}
		return c.session.csrf();
	}

	public static boolean csrfMatches(HttpServletRequest req, String presented) {
		Session s = session(context(req));
		if (s == null || presented == null) {
			return false;
		}
		return MessageDigest.isEqual(s.csrf().getBytes(StandardCharsets.US_ASCII), presented.getBytes(StandardCharsets.US_ASCII));
	}

	// ---- language ----

	/** Remembers the language chosen in the user menu for this session. */
	public static void setLocale(HttpServletRequest req, String locale) {
		if (!LOCALES.contains(locale)) {
			throw new IllegalArgumentException("unsupported locale");
		}
		Context c = context(req);
		c.session = sessionOrAnonymous(c).withLocale(locale);
		saveSession(c);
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
		Session s = req.getAttribute(CONTEXT) instanceof Context c ? session(c) : null;
		if (s != null && s.locale() != null && LOCALES.contains(s.locale())) {
			return s.locale();
		}
		UserAccount u = currentUser(req);
		if (u != null && !u.language().isEmpty()) {
			String lang = u.language().toLowerCase(Locale.ROOT);
			return lang.startsWith("ja") ? "ja" : "en";
		}
		Locale l = req.getLocale();
		return l != null && l.getLanguage().equals("ja") ? "ja" : "en";
	}

	// ---- cookies ----

	private static void saveSession(Context c) {
		String token = c.session == null ? null : c.tokens.writeSession(c.session, c.now);
		if (token == null) {
			c.session = null;
			clearCookie(c, SessionTokens.SESSION_COOKIE);
		} else {
			setCookie(c, SessionTokens.SESSION_COOKIE, token, -1);
		}
	}

	private static void saveFlow(Context c) {
		if (c.flow.isEmpty()) {
			if (cookie(c.req, SessionTokens.FLOW_COOKIE) != null) {
				clearCookie(c, SessionTokens.FLOW_COOKIE);
			}
		} else {
			setCookie(c, SessionTokens.FLOW_COOKIE, c.tokens.writeFlow(c.flow, c.now), SessionTokens.flowSeconds(c.flow));
		}
	}

	private static void clearCookie(Context c, String name) {
		setCookie(c, name, "", 0);
	}

	/**
	 * Set-Cookie with HttpOnly, SameSite=Lax (a link in a notification mail opens with the
	 * session; state changes need the CSRF token) and, unless disabled for plain-HTTP development,
	 * Secure. Not Redmine's session: each application signs in on its own (DESIGN.md 4.6).
	 */
	private static void setCookie(Context c, String name, String value, long maxAge) {
		String path = c.req.getContextPath() == null || c.req.getContextPath().isEmpty() ? "/" : c.req.getContextPath();
		StringBuilder sb = new StringBuilder(name).append('=').append(value).append("; Path=").append(path).append("; HttpOnly; SameSite=Lax");
		if (c.tokens.cookieSecure()) {
			sb.append("; Secure");
		}
		if (maxAge >= 0) {
			sb.append("; Max-Age=").append(maxAge);
		}
		c.res.addHeader("Set-Cookie", sb.toString());
	}

	private static String cookie(HttpServletRequest req, String name) {
		Cookie[] cookies = req.getCookies();
		String found = null;
		if (cookies != null) {
			for (Cookie k : cookies) {
				if (k.getName().equals(name) && !k.getValue().isEmpty()) {
					found = k.getValue();
				}
			}
		}
		return found;
	}

	// ---- client address ----

	/**
	 * Client address for the audit log and the per-address sign-in limit: the address that connected
	 * to tamacat-httpd, or behind trusted proxies ({@code security.trusted-proxies}) the client they
	 * report. See {@link ClientAddress}.
	 */
	public static String clientIp(HttpServletRequest req) {
		ClientAddress address = req.getServletContext() != null
				&& req.getServletContext().getAttribute(AppLifecycleListener.APP_CONTEXT) instanceof AppContext app
						? app.clientAddress() : NO_TRUSTED_PROXIES;
		return address.resolve(req.getRemoteAddr(), req.getHeader("X-Forwarded-For"), req.getHeader(ClientAddress.CHAIN_HEADER));
	}

	private static final ClientAddress NO_TRUSTED_PROXIES = ClientAddress.of("");
}
