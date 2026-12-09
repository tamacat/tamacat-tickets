/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.SqlOperations;

/**
 * Redmine's {@code Token} for the account actions {@code recovery} and {@code register}: one per
 * user and action ({@code max_instances: 1}), valid one day ({@code Token.validity_time}), the
 * value 40 hexadecimal characters ({@code Redmine::Utils.random_hex(20)}).
 */
public final class AccountTokens {

	public static final String RECOVERY = "recovery";
	public static final String REGISTER = "register";
	/** {@code Token.validity_time}. */
	public static final Duration VALIDITY = Duration.ofDays(1);
	private static final Pattern KEY = Pattern.compile("\\A[a-zA-Z0-9]+\\z");
	private static final SecureRandom RANDOM = new SecureRandom();

	/** A token found by its value. */
	public record Token(long id, long userId, String action, String value, Instant createdOn) {

		/** {@code Token#expired?}: created before now minus the validity time. */
		public boolean expired(Instant now) {
			return createdOn != null && createdOn.isBefore(now.minus(VALIDITY));
		}
	}

	private AccountTokens() {
	}

	/** {@code Token.create}: the user's previous tokens of the action go ({@code delete_previous_tokens}). */
	public static String create(SqlOperations tx, long userId, String action, Instant now) {
		tx.update(PreparedSql.of("delete from tokens where user_id = ? and action = ?", userId, action));
		byte[] b = new byte[20];
		RANDOM.nextBytes(b);
		String value = HexFormat.of().formatHex(b);
		tx.insertAndGetKey(PreparedSql.of("insert into tokens (user_id, action, `value`, created_on, updated_on) values (?, ?, ?, ?, ?)", userId,
				action, value, now, now));
		return value;
	}

	/**
	 * {@code Token.find_token}: the token of the action with this value (letters and digits
	 * only, compared in constant time), when its user exists.
	 */
	public static Optional<Token> find(SqlOperations q, String action, String key) {
		if (key == null || !KEY.matcher(key).matches()) {
			return Optional.empty();
		}
		return q.queryOne(PreparedSql.of("select t.id, t.user_id, t.action, t.`value`, t.created_on from tokens t join users u on u.id = t.user_id"
				+ " where t.action = ? and t.`value` = ? and u.type in ('User', 'AnonymousUser') order by t.id", action, key),
				r -> new Token(r.getLong("id"), r.getLong("user_id"), r.getString("action"), r.getString("value"), r.getInstant("created_on")))
				.filter(t -> action.equals(t.action()) && MessageDigest.isEqual(t.value().getBytes(StandardCharsets.UTF_8),
						key.getBytes(StandardCharsets.UTF_8)));
	}

	public static void delete(SqlOperations tx, long tokenId) {
		tx.update(PreparedSql.of("delete from tokens where id = ?", tokenId));
	}
}
