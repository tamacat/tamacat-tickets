/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.authsource;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.security.RedminePassword;

/** A user of an auth source with a password of its own as well (which must not be used). */
final class LoginServiceTestUsers {

	private LoginServiceTestUsers() {
	}

	static void insert(Database db, long id, String login, long authSourceId) {
		RedminePassword.Stored p = RedminePassword.create("Password123!");
		db.update(PreparedSql.of("insert into users (id, login, hashed_password, salt, firstname, lastname, admin, status, language, type,"
				+ " mail_notification, must_change_passwd, twofa_required, auth_source_id) values (?, ?, ?, ?, 'Taro', 'Yamada', false, 1, '',"
				+ " 'User', 'only_my_events', false, false, ?)", id, login, p.hashedPassword(), p.salt(), authSourceId));
	}
}
