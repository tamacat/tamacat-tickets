/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;

/**
 * The per-user part of the signing key of session tokens (T-407, DESIGN.md 5.7). Every node reads
 * the same value, so a token signed on one node is valid on all of them.
 */
public interface SessionKeys {

	/** The user's key, or empty (no such user, or not signed in since the key was replaced). */
	Optional<byte[]> find(long userId);

	/** The user's key for a new sign-in, created when missing. */
	byte[] forSignIn(long userId);

	/**
	 * Replaces the user's key: every token of the user stops being valid, on every node. False when
	 * this store cannot do it (the tokens stay valid until they expire).
	 */
	boolean replace(long userId);

	/** In the extension table {@code ttkt_session_keys} (migration V004): 32 random bytes per user. */
	final class Db implements SessionKeys {
		private static final SecureRandom RANDOM = new SecureRandom();
		private final Database db;
		private final Clock clock;

		public Db(Database db, Clock clock) {
			this.db = Objects.requireNonNull(db, "db");
			this.clock = Objects.requireNonNull(clock, "clock");
		}

		@Override
		public Optional<byte[]> find(long userId) {
			return db.queryOne(PreparedSql.of("select session_key from ttkt_session_keys where user_id = ?", userId), r -> r.getBytes(1));
		}

		@Override
		public byte[] forSignIn(long userId) {
			return find(userId).orElseGet(() -> {
				byte[] key = random();
				try {
					db.update(PreparedSql.of("insert into ttkt_session_keys (user_id, session_key, updated_at) values (?, ?, ?)", userId, key,
							clock.instant()));
					return key;
				} catch (RuntimeException e) {
					// another node signed the user in at the same moment: use its key
					return find(userId).orElseThrow(() -> e);
				}
			});
		}

		@Override
		public boolean replace(long userId) {
			db.update(PreparedSql.of("update ttkt_session_keys set session_key = ?, updated_at = ? where user_id = ?", random(), clock.instant(),
					userId));
			return true;
		}

		private static byte[] random() {
			byte[] key = new byte[32];
			RANDOM.nextBytes(key);
			return key;
		}
	}

	/**
	 * Without the extension tables (pure compatibility or read-only mode): derived from the user's
	 * Redmine password hash and salt, so a new password (in either application) ends the sessions.
	 * Signing out cannot end the other sessions of the user.
	 */
	final class Derived implements SessionKeys {
		private final UserRepository users;

		public Derived(UserRepository users) {
			this.users = Objects.requireNonNull(users, "users");
		}

		@Override
		public Optional<byte[]> find(long userId) {
			return users.password(userId).map(p -> sha256(userId + ":" + Objects.toString(p.salt(), "") + ":"
					+ Objects.toString(p.hashedPassword(), "")));
		}

		@Override
		public byte[] forSignIn(long userId) {
			return find(userId).orElseThrow(() -> new IllegalStateException("no user " + userId));
		}

		@Override
		public boolean replace(long userId) {
			return false;
		}

		private static byte[] sha256(String s) {
			try {
				return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
			} catch (NoSuchAlgorithmException e) {
				throw new IllegalStateException(e);
			}
		}
	}
}
