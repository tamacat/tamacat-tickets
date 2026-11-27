/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import java.util.Objects;
import java.util.Optional;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.Row;

/** Reads users ({@code type = 'User'}) from Redmine's {@code users} table. */
public final class UserRepository {

	private static final String COLUMNS = "id, login, firstname, lastname, admin, status, language, must_change_passwd";

	private final Database db;

	public UserRepository(Database db) {
		this.db = Objects.requireNonNull(db, "db");
	}

	public Optional<UserAccount> findById(long id) {
		return db.queryOne(PreparedSql.of("select " + COLUMNS + " from users where id = ? and type = ?", id, "User"),
				UserRepository::map);
	}

	static UserAccount map(Row r) throws java.sql.SQLException {
		return new UserAccount(r.getLong("id"), r.getString("login"), nullToEmpty(r.getString("firstname")),
				nullToEmpty(r.getString("lastname")), r.getBoolean("admin"), r.getInt("status"),
				nullToEmpty(r.getString("language")), r.getBoolean("must_change_passwd"));
	}

	private static String nullToEmpty(String s) {
		return s == null ? "" : s;
	}
}
