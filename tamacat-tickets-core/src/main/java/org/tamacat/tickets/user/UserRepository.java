/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.Row;
import org.tamacat.sql.SqlOperations;

/** Reads and updates users ({@code type = 'User'}) in Redmine's {@code users} table. */
public final class UserRepository {

	private static final String COLUMNS = "id, login, firstname, lastname, admin, status, language, must_change_passwd,"
			+ " auth_source_id, passwd_changed_on, twofa_scheme";

	private final Database db;

	public UserRepository(Database db) {
		this.db = Objects.requireNonNull(db, "db");
	}

	public Optional<UserAccount> findById(long id) {
		return db.queryOne(PreparedSql.of("select " + COLUMNS + " from users where id = ? and type = ?", id, "User"),
				UserRepository::map);
	}

	/**
	 * Redmine's {@code User.find_by_login}: an exact match first, then a case-insensitive one
	 * (MySQL compares logins case-insensitively; H2 does not, so both sides are lowered).
	 */
	public Optional<UserAccount> findByLogin(String login) {
		if (login == null || login.isEmpty()) {
			return Optional.empty();
		}
		List<UserAccount> candidates = db.queryList(PreparedSql.of("select " + COLUMNS
				+ " from users where lower(login) = lower(?) and type = ? order by id", login, "User"), UserRepository::map);
		return candidates.stream().filter(u -> u.login().equals(login)).findFirst()
				.or(() -> candidates.stream().filter(u -> u.login().equalsIgnoreCase(login)).findFirst());
	}

	/**
	 * Redmine's {@code User.find_by_api_key} ({@code Token.find_active_user('api', key)}): the
	 * active user whose API key this is. A key other than letters and digits finds nobody.
	 */
	public Optional<UserAccount> findByApiKey(String key) {
		if (key == null || !key.matches("[a-zA-Z0-9]+")) {
			return Optional.empty();
		}
		return db.queryOne(PreparedSql.of("select user_id from tokens where action = ? and `value` = ? order by id", "api", key),
				r -> r.getLong(1)).flatMap(this::findById).filter(UserAccount::active);
	}

	/** {@code SELECT ... FOR UPDATE}-free read of the stored password, for checking it. */
	public Optional<StoredPassword> password(long id) {
		return db.queryOne(PreparedSql.of("select salt, hashed_password from users where id = ? and type = ?", id, "User"),
				r -> new StoredPassword(r.getString("salt"), r.getString("hashed_password")));
	}

	/** The stored {@code salt} and {@code hashed_password}. */
	public record StoredPassword(String salt, String hashedPassword) {
	}

	/** The user's e-mail addresses ({@code email_addresses}), for the password complexity check. */
	public List<String> emailAddresses(long id) {
		return db.queryList(PreparedSql.of("select address from email_addresses where user_id = ? order by id", id),
				r -> r.getString(1));
	}

	/**
	 * Redmine's {@code update_last_login_on!}: only when it is unset or older than a minute,
	 * without touching {@code updated_on} ({@code update_column}).
	 */
	public void updateLastLoginOn(long id, Instant now) {
		Instant t = now.truncatedTo(ChronoUnit.SECONDS);
		db.update(PreparedSql.of("update users set last_login_on = ? where id = ?"
				+ " and (last_login_on is null or last_login_on < ?)", t, id, t.minusSeconds(60)));
	}

	/**
	 * A new password as Redmine saves it ({@code salt_password} + {@code must_change_passwd = false}
	 * + timestamps), then {@code delete_login_tokens}: the user's recovery, autologin and session
	 * tokens are deleted, which also ends the user's Redmine sessions.
	 */
	public void updatePassword(SqlOperations tx, long id, String salt, String hashedPassword, Instant now) {
		Instant t = now.truncatedTo(ChronoUnit.SECONDS);
		tx.update(PreparedSql.of("update users set salt = ?, hashed_password = ?, passwd_changed_on = ?,"
				+ " must_change_passwd = ?, updated_on = ? where id = ? and type = ?", salt, hashedPassword, t, false, t, id, "User"));
		tx.update(PreparedSql.of("delete from tokens where user_id = ? and action in (?, ?, ?)", id, "recovery", "autologin",
				"session"));
	}

	static UserAccount map(Row r) throws java.sql.SQLException {
		return new UserAccount(r.getLong("id"), r.getString("login"), nullToEmpty(r.getString("firstname")),
				nullToEmpty(r.getString("lastname")), r.getBoolean("admin"), r.getInt("status"),
				nullToEmpty(r.getString("language")), r.getBoolean("must_change_passwd"), r.getNullableLong("auth_source_id"),
				r.getInstant("passwd_changed_on"), r.getString("twofa_scheme"));
	}

	private static String nullToEmpty(String s) {
		return s == null ? "" : s;
	}
}
