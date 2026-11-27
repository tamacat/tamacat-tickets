/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Redmine's password storage (COMPATIBILITY.md 5.1):
 * {@code hashed_password = SHA1_hex(salt + SHA1_hex(password))}, salt = 16 random bytes in hex.
 * <p>
 * This scheme is weak; it is kept so that Redmine and tamacat-tickets can share the users
 * table (ISSUES.md Q-07).
 */
public final class RedminePassword {

	private static final SecureRandom RANDOM = new SecureRandom();
	private static final HexFormat HEX = HexFormat.of();

	private RedminePassword() {
	}

	/** A stored password: the {@code users.salt} and {@code users.hashed_password} values. */
	public record Stored(String salt, String hashedPassword) {
	}

	/** Hashes a new password with a new random salt. */
	public static Stored create(String password) {
		byte[] salt = new byte[16];
		RANDOM.nextBytes(salt);
		String saltHex = HEX.formatHex(salt);
		return new Stored(saltHex, hash(saltHex, password));
	}

	public static String hash(String salt, String password) {
		Objects.requireNonNull(salt, "salt");
		Objects.requireNonNull(password, "password");
		return sha1Hex(salt + sha1Hex(password));
	}

	/** Compares in constant time. */
	public static boolean matches(String salt, String hashedPassword, String password) {
		if (salt == null || hashedPassword == null || password == null) {
			return false;
		}
		return MessageDigest.isEqual(hash(salt, password).getBytes(StandardCharsets.US_ASCII),
				hashedPassword.getBytes(StandardCharsets.US_ASCII));
	}

	static String sha1Hex(String s) {
		try {
			return HEX.formatHex(MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
