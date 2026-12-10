/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.session;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Optional;
import java.util.function.Function;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import jakarta.json.Json;
import jakarta.json.JsonException;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;

/**
 * Minimal JSON Web Token (RFC 7519) with HS256 only (JWS compact serialization, RFC 7515).
 * <p>
 * The header is fixed: a token whose header is not exactly {@code {"alg":"HS256","typ":"JWT"}} is
 * rejected, so "alg":"none" and algorithm confusion are impossible. Claims are checked by the caller.
 */
public final class Jwt {

	private static final Base64.Encoder ENC = Base64.getUrlEncoder().withoutPadding();
	private static final Base64.Decoder DEC = Base64.getUrlDecoder();
	static final String HEADER = ENC.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.US_ASCII));
	/** Upper bound of an accepted token (cookie values are at most about 4 KB anyway). */
	static final int MAX_LENGTH = 4096;

	private Jwt() {
	}

	public static String sign(JsonObject claims, byte[] key) {
		String signingInput = HEADER + "." + ENC.encodeToString(claims.toString().getBytes(StandardCharsets.UTF_8));
		return signingInput + "." + ENC.encodeToString(hmac(key, signingInput));
	}

	/**
	 * The claims of a token with a valid signature, or empty. {@code keyFor} gets the claims (not yet
	 * verified) to choose the key, e.g. by the subject; it returns null when there is no key.
	 */
	public static Optional<JsonObject> verify(String token, Function<JsonObject, byte[]> keyFor) {
		if (token == null || token.length() > MAX_LENGTH) {
			return Optional.empty();
		}
		int a = token.indexOf('.');
		int b = token.indexOf('.', a + 1);
		if (a < 0 || b < 0 || token.indexOf('.', b + 1) >= 0 || !token.substring(0, a).equals(HEADER)) {
			return Optional.empty();
		}
		JsonObject claims;
		byte[] signature;
		try {
			try (JsonReader r = Json.createReader(new StringReader(new String(DEC.decode(token.substring(a + 1, b)), StandardCharsets.UTF_8)))) {
				claims = r.readObject();
			}
			signature = DEC.decode(token.substring(b + 1));
		} catch (IllegalArgumentException | JsonException | ClassCastException e) {
			return Optional.empty();
		}
		byte[] key = keyFor.apply(claims);
		if (key == null) {
			return Optional.empty();
		}
		byte[] expected = hmac(key, token.substring(0, b));
		return MessageDigest.isEqual(expected, signature) ? Optional.of(claims) : Optional.empty();
	}

	static byte[] hmac(byte[] key, String data) {
		return hmac(key, data.getBytes(StandardCharsets.UTF_8));
	}

	static byte[] hmac(byte[] key, byte[] data) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(key, "HmacSHA256"));
			return mac.doFinal(data);
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException("HMAC-SHA256 failed", e);
		}
	}
}
