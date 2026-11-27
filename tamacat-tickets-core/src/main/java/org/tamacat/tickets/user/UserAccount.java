/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

/**
 * A row of Redmine's {@code users} table with {@code type = 'User'} (COMPATIBILITY.md 2.3), as
 * far as sign-in and the page shell need it. Groups and the built-in users are other types.
 *
 * @param status   1 active, 2 registered (not activated), 3 locked
 * @param language {@code users.language}; empty means the default language
 */
public record UserAccount(long id, String login, String firstname, String lastname, boolean admin, int status,
		String language, boolean mustChangePassword) {

	public static final int STATUS_ACTIVE = 1;
	public static final int STATUS_REGISTERED = 2;
	public static final int STATUS_LOCKED = 3;

	public boolean active() {
		return status == STATUS_ACTIVE;
	}

	/**
	 * "Firstname Lastname", or the login when both are empty. Redmine's {@code user_format}
	 * setting selects other formats (COMPATIBILITY.md C-04, P1).
	 */
	public String displayName() {
		String name = (firstname + " " + lastname).strip();
		return name.isEmpty() ? login : name;
	}
}
