/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import jakarta.json.Json;

import org.junit.jupiter.api.Test;
import org.tamacat.tickets.user.SessionKeys;
import org.tamacat.tickets.web.session.SessionTokens.Entry;
import org.tamacat.tickets.web.session.SessionTokens.Flow;
import org.tamacat.tickets.web.session.SessionTokens.Session;

class SessionTokensTest {

	static final long NOW = 1_800_000_000L;
	static final byte[] SECRET = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII);

	/** Session keys as the extension table keeps them. */
	static final class Keys implements SessionKeys {
		final Map<Long, byte[]> keys = new HashMap<>();
		private int next = 1;

		@Override
		public Optional<byte[]> find(long userId) {
			return Optional.ofNullable(keys.get(userId));
		}

		@Override
		public byte[] forSignIn(long userId) {
			if (!keys.containsKey(userId)) {
				replace(userId);
			}
			return keys.get(userId);
		}

		@Override
		public boolean replace(long userId) {
			byte[] k = new byte[32];
			k[0] = (byte) next++;
			k[1] = (byte) userId;
			keys.put(userId, k);
			return true;
		}
	}

	private final Keys keys = new Keys();
	/** Two nodes sharing session.secret and the database, as behind a load balancer. */
	private final SessionTokens nodeA = new SessionTokens(SECRET, keys, Duration.ofMinutes(30), Duration.ofHours(12), true);
	private final SessionTokens nodeB = new SessionTokens(SECRET, keys, Duration.ofMinutes(30), Duration.ofHours(12), true);

	private String signIn(long userId) {
		keys.forSignIn(userId);
		return nodeA.writeSession(new Session(userId, "csrf-" + userId, NOW, NOW, NOW, "ja", "", false), NOW);
	}

	@Test
	void anyNodeAcceptsTheTokenOfAnother() {
		Session s = nodeB.readSession(signIn(7), NOW + 10);
		assertNotNull(s);
		assertEquals(7L, s.userId());
		assertEquals("csrf-7", s.csrf());
		assertEquals(NOW, s.authTime());
		assertEquals(NOW, s.sudo());
		assertEquals("ja", s.locale());
		assertEquals("", s.twofa());
		assertFalse(s.mustActivateTwofa());
	}

	@Test
	void replacingTheSessionKeySignsOutEveryTokenOfThatUserOnly() {
		String a1 = signIn(7);
		String a2 = signIn(7); // a second browser
		String other = signIn(8);
		keys.replace(7);
		assertNull(nodeB.readSession(a1, NOW + 1));
		assertNull(nodeB.readSession(a2, NOW + 1));
		assertNotNull(nodeB.readSession(other, NOW + 1));
		assertNull(nodeA.writeSession(new Session(9L, "x", NOW, NOW, 0, null, null, false), NOW), "no key: sign in again");
	}

	@Test
	void timeouts() {
		String t = signIn(7);
		assertNotNull(nodeA.readSession(t, NOW + 29 * 60));
		assertNull(nodeA.readSession(t, NOW + 30 * 60), "idle");
		assertFalse(nodeA.needsRefresh(nodeA.readSession(t, NOW + 59), NOW + 59));
		assertTrue(nodeA.needsRefresh(nodeA.readSession(t, NOW + 60), NOW + 60));
		// re-issued while active, but never beyond 12 hours after sign-in
		Session s = nodeA.readSession(t, NOW + 60);
		long now = NOW + 60;
		while (now < NOW + 12 * 3600 - 600) {
			now += 600;
			s = nodeA.readSession(nodeA.writeSession(s, now - 600), now);
			assertNotNull(s, "active at " + (now - NOW));
		}
		assertNull(nodeA.readSession(nodeA.writeSession(s, now), NOW + 12 * 3600));
		assertNull(nodeA.readSession(nodeA.writeSession(new Session(7L, "c", NOW, NOW + 7200, 0, null, null, false), NOW + 7200), NOW),
				"issued in the future");
	}

	@Test
	void forgedTokensAreRefused() {
		String t = signIn(7);
		String[] parts = t.split("\\.");
		Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
		// another user id with the same signature
		String claims = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8).replace("\"sub\":7", "\"sub\":1");
		assertNull(nodeA.readSession(parts[0] + "." + enc.encodeToString(claims.getBytes(StandardCharsets.UTF_8)) + "." + parts[2], NOW));
		// alg none, another header
		String none = enc.encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.US_ASCII));
		assertNull(nodeA.readSession(none + "." + parts[1] + ".", NOW));
		assertNull(nodeA.readSession(none + "." + parts[1] + "." + parts[2], NOW));
		// signed with another secret
		SessionTokens other = new SessionTokens("another-secret-another-secret-xx".getBytes(StandardCharsets.US_ASCII), keys,
				Duration.ofMinutes(30), Duration.ofHours(12), true);
		assertNull(nodeA.readSession(other.writeSession(new Session(7L, "c", NOW, NOW, 0, null, null, false), NOW), NOW));
		// an anonymous token cannot become a user's: "typ" chooses the key
		String anon = nodeA.writeSession(Session.anonymous("c", null, NOW), NOW);
		String[] ap = anon.split("\\.");
		String forged = new String(Base64.getUrlDecoder().decode(ap[1]), StandardCharsets.UTF_8).replace("\"typ\":\"anon\"",
				"\"typ\":\"user\",\"sub\":7,\"auth\":" + NOW);
		assertNull(nodeA.readSession(ap[0] + "." + enc.encodeToString(forged.getBytes(StandardCharsets.UTF_8)) + "." + ap[2], NOW));
		Session a = nodeA.readSession(anon, NOW);
		assertFalse(a.signedIn());
		// a flow token is not a session token, nor the other way round
		assertNull(nodeA.readSession(nodeA.writeFlow(flowWithTwofa(), NOW), NOW));
		assertNull(nodeA.readFlow(t, NOW).twofaUser);
		assertNull(nodeA.readSession("garbage", NOW));
		assertNull(nodeA.readSession("a.b.c.d", NOW));
		assertNull(nodeA.readSession(Jwt.sign(Json.createObjectBuilder().add("typ", "user").add("sub", 7).build(), SECRET), NOW));
	}

	private static Flow flowWithTwofa() {
		Flow f = new Flow();
		f.twofaUser = 7L;
		f.twofaSince = NOW;
		f.twofaFailures = 2;
		return f;
	}

	@Test
	void flow() {
		Flow f = flowWithTwofa();
		f.challenges.put("LOGIN", new Entry(null, "abc", NOW));
		f.flashType = "notice";
		f.flashKey = "account.activated";
		f.flashParams.put("login", "taro");
		String sealed = nodeA.seal("secret-token", "recovery");
		f.recovery = new Entry(null, sealed, NOW);
		String token = nodeA.writeFlow(f, NOW);
		Flow g = nodeB.readFlow(token, NOW + 10);
		assertEquals(7L, g.twofaUser);
		assertEquals(2, g.twofaFailures);
		assertEquals("abc", g.challenges.get("LOGIN").value());
		assertEquals("account.activated", g.flashKey);
		assertEquals(Map.of("login", "taro"), g.flashParams);
		assertEquals("secret-token", nodeB.open(g.recovery.value(), "recovery"));
		assertFalse(token.contains("secret-token"));
		assertNull(nodeB.open(sealed, "other purpose"));
		// the recovery token keeps the flow for 30 minutes; without it 5 minutes
		assertNotNull(nodeA.readFlow(token, NOW + 1700).twofaUser);
		f.recovery = null;
		assertNull(nodeA.readFlow(nodeA.writeFlow(f, NOW), NOW + 300).twofaUser);
		assertTrue(nodeA.readFlow(null, NOW).isEmpty());
	}
}
