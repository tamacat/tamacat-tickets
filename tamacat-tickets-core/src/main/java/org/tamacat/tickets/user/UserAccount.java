/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import java.time.Duration;
import java.time.Instant;

/**
 * A row of Redmine's {@code users} table with {@code type = 'User'} (COMPATIBILITY.md 2.3), as
 * far as sign-in and the page shell need it. Groups and the built-in users are other types.
 *
 * @param status          1 active, 2 registered (not activated), 3 locked
 * @param language        {@code users.language}; empty means the default language
 * @param authSourceId    an external authentication source (LDAP), or null
 * @param passwdChangedOn when the password was last set, or null
 * @param twofaScheme     {@code totp} when two-factor authentication is set up, or null
 */
public record UserAccount(long id, String login, String firstname, String lastname, boolean admin, int status,
		String language, boolean mustChangePasswd, Long authSourceId, Instant passwdChangedOn, String twofaScheme) {

	public static final int STATUS_ACTIVE = 1;
	public static final int STATUS_REGISTERED = 2;
	public static final int STATUS_LOCKED = 3;

	/** A user with only the fields the page shell needs (tests). */
	public UserAccount(long id, String login, String firstname, String lastname, boolean admin, int status, String language,
			boolean mustChangePasswd) {
		this(id, login, firstname, lastname, admin, status, language, mustChangePasswd, null, null, null);
	}

	public boolean active() {
		return status == STATUS_ACTIVE;
	}

	/** Redmine's {@code change_password_allowed?}: the password is kept by Redmine, not by LDAP. */
	public boolean changePasswordAllowed() {
		return authSourceId == null;
	}

	public boolean twofaActive() {
		return twofaScheme != null && !twofaScheme.isEmpty();
	}

	/**
	 * Redmine's {@code must_change_password?}: {@code must_change_passwd}, or the password is older
	 * than {@code password_max_age} days (0: no limit); only when the password can be changed here.
	 */
	public boolean mustChangePassword(Instant now, int passwordMaxAgeDays) {
		boolean expired = passwordMaxAgeDays > 0
				&& (passwdChangedOn == null ? Instant.EPOCH : passwdChangedOn).isBefore(now.minus(Duration.ofDays(passwordMaxAgeDays)));
		return (mustChangePasswd || expired) && changePasswordAllowed();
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
