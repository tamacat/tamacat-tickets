/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.session;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import jakarta.json.Json;
import jakarta.json.JsonNumber;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;

import org.tamacat.tickets.user.SessionKeys;

/**
 * Stateless sessions (T-407, DESIGN.md 5.7, from tamacat-monitor): the session is a signed token
 * (JWT, HS256) in a cookie, so any node can serve any request and nothing is kept per session in
 * memory or in the database.
 * <ul>
 * <li><b>Session cookie</b> ({@value #SESSION_COOKIE}): the user id, sign-in time, issue time, the
 * CSRF token, the time of the last password confirmation (Redmine's sudo mode), the chosen language
 * and the two-factor state at sign-in. Signed with a key derived from {@code session.secret} and the
 * user's session key ({@link SessionKeys}): replacing it (sign-out) makes every token of the user
 * invalid on every node. Before sign-in the cookie holds only a CSRF token and the language.</li>
 * <li><b>Idle timeout</b> {@code session.timeout-minutes}: a token is re-issued at most once a
 * minute while the user is active. <b>Absolute timeout</b> {@code session.absolute-timeout-hours}
 * after sign-in.</li>
 * <li><b>Flow cookie</b> ({@value #FLOW_COOKIE}): short-lived state between requests (the user
 * waiting for the second step, WebAuthn challenges, the message for the next page, the password
 * recovery token, the user who may ask for a new activation mail). Separate so that re-issuing the
 * session cookie in parallel requests cannot drop it. The recovery token is encrypted (AES-GCM),
 * the rest is only signed.</li>
 * </ul>
 * Without server state, a challenge cannot be marked as used: within its lifetime, a captured
 * (cookie, response) pair could be replayed (TLS is the protection, as for the session itself).
 */
public final class SessionTokens {

	public static final String SESSION_COOKIE = "TTKTSESSION";
	public static final String FLOW_COOKIE = "TTKTFLOW";
	/** A session token is re-issued (sliding idle timeout) when it is older than this. */
	static final long REFRESH_SECONDS = 60;
	/** Lifetime of the flow cookie and its entries, but those below. */
	public static final long FLOW_SECONDS = 300;
	/** Lifetime of the password recovery token and the registered user in the flow cookie (as Redmine's session). */
	public static final long FLOW_LONG_SECONDS = 1800;
	/** Allowed clock difference between nodes. */
	static final long SKEW_SECONDS = 60;

	/**
	 * Session cookie contents. {@code userId} is null before sign-in. {@code sudo}: epoch second
	 * of the last password confirmation (0: none). {@code locale}: chosen in the user menu (null:
	 * none). {@code twofa}: the two-factor scheme of the user at sign-in ("" none, null not known
	 * yet). {@code mustActivateTwofa}: Redmine's {@code session[:must_activate_twofa]}.
	 */
	public record Session(Long userId, String csrf, long authTime, long issuedAt, long sudo, String locale, String twofa,
			boolean mustActivateTwofa) {

		public boolean signedIn() {
			return userId != null;
		}

		public static Session anonymous(String csrf, String locale, long now) {
			return new Session(null, csrf, 0, now, 0, locale, null, false);
		}

		public Session withSudo(long t) {
			return new Session(userId, csrf, authTime, issuedAt, t, locale, twofa, mustActivateTwofa);
		}

		public Session withLocale(String l) {
			return new Session(userId, csrf, authTime, issuedAt, sudo, l, twofa, mustActivateTwofa);
		}

		public Session withTwofa(String scheme) {
			return new Session(userId, csrf, authTime, issuedAt, sudo, locale, scheme, mustActivateTwofa);
		}

		public Session withMustActivateTwofa(boolean must) {
			return new Session(userId, csrf, authTime, issuedAt, sudo, locale, twofa, must);
		}
	}

	/** A value kept in the flow cookie since an epoch second; {@code userId}: the signed-in user it was issued to, or null. */
	public record Entry(Long userId, String value, long since) {
	}

	/** Flow cookie contents (mutable, written back after each change). */
	public static final class Flow {
		/** The user whose password was right, waiting for the second step. */
		public Long twofaUser;
		public long twofaSince;
		public int twofaFailures;
		/** WebAuthn challenges (base64url) by purpose. */
		public final Map<String, Entry> challenges = new TreeMap<>();
		/** The message for the next page: type, key and parameters. */
		public String flashType;
		public String flashKey;
		public final Map<String, String> flashParams = new LinkedHashMap<>();
		/** The password recovery token (encrypted). */
		public Entry recovery;
		/** The registered user who may ask for a new activation mail. */
		public Entry registered;
		/** LDAP on-the-fly registration to complete (T-404): the auth source id and the login. */
		public Entry authSource;

		public boolean isEmpty() {
			return twofaUser == null && challenges.isEmpty() && flashKey == null && recovery == null && registered == null && authSource == null;
		}

		boolean longLived() {
			return recovery != null || registered != null || authSource != null;
		}
	}

	private static final SecureRandom RANDOM = new SecureRandom();

	private final byte[] anonKey;
	private final byte[] userBase;
	private final byte[] flowKey;
	private final SecretKeySpec sealKey;
	private final SessionKeys keys;
	private final long idleSeconds;
	private final long absoluteSeconds;
	private final boolean cookieSecure;

	/**
	 * @param secret {@code session.secret}: the same value on every node (at least 32 bytes)
	 */
	public SessionTokens(byte[] secret, SessionKeys keys, Duration idle, Duration absolute, boolean cookieSecure) {
		Objects.requireNonNull(secret, "secret");
		this.anonKey = Jwt.hmac(secret, "ttkt.derive:session.anonymous");
		this.userBase = Jwt.hmac(secret, "ttkt.derive:session.user");
		this.flowKey = Jwt.hmac(secret, "ttkt.derive:session.flow");
		this.sealKey = new SecretKeySpec(Jwt.hmac(secret, "ttkt.derive:session.seal"), "AES");
		this.keys = Objects.requireNonNull(keys, "keys");
		this.idleSeconds = idle.toSeconds();
		this.absoluteSeconds = absolute.toSeconds();
		this.cookieSecure = cookieSecure;
	}

	/** Cookies get the Secure attribute (false only for plain-HTTP development). */
	public boolean cookieSecure() {
		return cookieSecure;
	}

	public SessionKeys keys() {
		return keys;
	}

	public long idleSeconds() {
		return idleSeconds;
	}

	public long absoluteSeconds() {
		return absoluteSeconds;
	}

	/** 32 random bytes, base64url (CSRF tokens). */
	public static String newToken() {
		byte[] b = new byte[32];
		RANDOM.nextBytes(b);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
	}

	// ---- session cookie ----

	/** The session of a cookie value, or null (none, bad signature, expired, session key replaced). */
	public Session readSession(String token, long now) {
		return Jwt.verify(token, c -> switch (str(c, "typ")) {
			case "user" -> userKey(num(c, "sub"));
			case "anon" -> anonKey;
			default -> null;
		}).map(c -> {
			long iat = num(c, "iat");
			if (num(c, "exp") <= now || iat > now + SKEW_SECONDS || str(c, "csrf").isEmpty()) {
				return null;
			}
			String locale = str(c, "loc").isEmpty() ? null : str(c, "loc");
			if ("user".equals(str(c, "typ"))) {
				long auth = num(c, "auth");
				if (now - auth >= absoluteSeconds) {
					return null;
				}
				return new Session(num(c, "sub"), str(c, "csrf"), auth, iat, num(c, "sudo"), locale,
						c.get("tfa") instanceof JsonString s ? s.getString() : null, c.getBoolean("mta", false));
			}
			return Session.anonymous(str(c, "csrf"), locale, iat);
		}).orElse(null);
	}

	/** A signed token for the session, issued now; null when the user has no session key (sign in again). */
	public String writeSession(Session s, long now) {
		JsonObjectBuilder c = Json.createObjectBuilder().add("iat", now).add("csrf", s.csrf());
		if (s.locale() != null) {
			c.add("loc", s.locale());
		}
		if (!s.signedIn()) {
			return Jwt.sign(c.add("typ", "anon").add("exp", now + absoluteSeconds).build(), anonKey);
		}
		byte[] key = userKey(s.userId());
		if (key == null) {
			return null;
		}
		if (s.sudo() > 0) {
			c.add("sudo", s.sudo());
		}
		if (s.twofa() != null) {
			c.add("tfa", s.twofa());
		}
		if (s.mustActivateTwofa()) {
			c.add("mta", true);
		}
		long exp = Math.min(now + idleSeconds, s.authTime() + absoluteSeconds);
		return Jwt.sign(c.add("typ", "user").add("sub", s.userId()).add("auth", s.authTime()).add("exp", exp).build(), key);
	}

	/** True when the signed-in session should get a fresh token (sliding idle timeout). */
	public boolean needsRefresh(Session s, long now) {
		return s != null && s.signedIn() && now - s.issuedAt() >= REFRESH_SECONDS;
	}

	private byte[] userKey(long userId) {
		if (userId <= 0) {
			return null;
		}
		return keys.find(userId).map(k -> Jwt.hmac(userBase, userId + ":" + Base64.getEncoder().encodeToString(k))).orElse(null);
	}

	// ---- flow cookie ----

	public Flow readFlow(String token, long now) {
		Flow f = new Flow();
		Jwt.verify(token, c -> "flow".equals(str(c, "typ")) ? flowKey : null).filter(c -> num(c, "exp") > now).ifPresent(c -> {
			if (c.get("tfa") instanceof JsonObject m) {
				f.twofaUser = num(m, "uid");
				f.twofaSince = num(m, "since");
				f.twofaFailures = (int) num(m, "n");
			}
			if (c.get("chal") instanceof JsonObject ch) {
				ch.forEach((purpose, v) -> {
					if (v instanceof JsonObject o) {
						f.challenges.put(purpose, entry(o));
					}
				});
			}
			if (c.get("flash") instanceof JsonObject fl) {
				f.flashType = str(fl, "type");
				f.flashKey = str(fl, "key");
				if (fl.get("params") instanceof JsonObject ps) {
					ps.forEach((k, v) -> f.flashParams.put(k, v instanceof JsonString s ? s.getString() : v.toString()));
				}
			}
			if (c.get("rec") instanceof JsonObject r) {
				f.recovery = entry(r);
			}
			if (c.get("asr") instanceof JsonObject r) {
				f.authSource = entry(r);
			}
			if (c.get("reg") instanceof JsonObject r) {
				f.registered = entry(r);
			}
		});
		return f;
	}

	public String writeFlow(Flow f, long now) {
		JsonObjectBuilder c = Json.createObjectBuilder().add("typ", "flow").add("exp", now + flowSeconds(f));
		if (f.twofaUser != null) {
			c.add("tfa", Json.createObjectBuilder().add("uid", f.twofaUser).add("since", f.twofaSince).add("n", f.twofaFailures));
		}
		if (!f.challenges.isEmpty()) {
			JsonObjectBuilder ch = Json.createObjectBuilder();
			f.challenges.forEach((purpose, v) -> ch.add(purpose, entry(v)));
			c.add("chal", ch);
		}
		if (f.flashKey != null) {
			JsonObjectBuilder ps = Json.createObjectBuilder();
			f.flashParams.forEach(ps::add);
			c.add("flash", Json.createObjectBuilder().add("type", f.flashType).add("key", f.flashKey).add("params", ps));
		}
		if (f.recovery != null) {
			c.add("rec", entry(f.recovery));
		}
		if (f.authSource != null) {
			c.add("asr", entry(f.authSource));
		}
		if (f.registered != null) {
			c.add("reg", entry(f.registered));
		}
		return Jwt.sign(c.build(), flowKey);
	}

	/** How long the flow cookie lives (the longest of its entries). */
	public static long flowSeconds(Flow f) {
		return f.longLived() ? FLOW_LONG_SECONDS : FLOW_SECONDS;
	}

	private static Entry entry(JsonObject o) {
		long uid = num(o, "uid");
		return new Entry(uid > 0 ? uid : null, str(o, "v"), num(o, "t"));
	}

	private static JsonObjectBuilder entry(Entry e) {
		return Json.createObjectBuilder().add("uid", e.userId() == null ? 0 : e.userId()).add("v", e.value()).add("t", e.since());
	}

	// ---- encryption of secrets in the flow cookie (AES-256-GCM, bound to a purpose) ----

	public String seal(String value, String purpose) {
		try {
			byte[] iv = new byte[12];
			RANDOM.nextBytes(iv);
			Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
			c.init(Cipher.ENCRYPT_MODE, sealKey, new GCMParameterSpec(128, iv));
			c.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
			byte[] ct = c.doFinal(value.getBytes(StandardCharsets.UTF_8));
			return Base64.getUrlEncoder().withoutPadding().encodeToString(ByteBuffer.allocate(iv.length + ct.length).put(iv).put(ct).array());
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException("AES-GCM failed", e);
		}
	}

	/** The sealed value, or null when it was not sealed for this purpose with this secret. */
	public String open(String sealed, String purpose) {
		try {
			byte[] b = Base64.getUrlDecoder().decode(sealed);
			if (b.length < 12 + 16) {
				return null;
			}
			Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
			c.init(Cipher.DECRYPT_MODE, sealKey, new GCMParameterSpec(128, b, 0, 12));
			c.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
			return new String(c.doFinal(b, 12, b.length - 12), StandardCharsets.UTF_8);
		} catch (GeneralSecurityException | IllegalArgumentException e) {
			return null;
		}
	}

	// ---- claims ----

	private static String str(JsonObject o, String name) {
		return o.get(name) instanceof JsonString s ? s.getString() : "";
	}

	private static long num(JsonObject o, String name) {
		JsonValue v = o.get(name);
		return v instanceof JsonNumber n && n.isIntegral() ? n.longValue() : 0;
	}
}
