/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.security.RedminePassword;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;

/**
 * Changing one's own password, with Redmine's rules ({@code MyController#password} and the
 * {@code User} validations):
 * <ul>
 * <li>the current password must be right, and the new one different from it</li>
 * <li>confirmation, {@code password_min_length}, {@code password_required_char_classes}</li>
 * <li>not the login, first name, last name or one of the user's e-mail addresses (ignoring case)</li>
 * </ul>
 * Saving clears {@code must_change_passwd} and deletes the user's recovery, autologin and session
 * tokens ({@link UserRepository#updatePassword}). Redmine also mails a security notification;
 * mail comes with P3 (ISSUES.md Q-10).
 */
public final class PasswordService {

	private static final Logger LOG = LoggerFactory.getLogger(PasswordService.class);

	/** Redmine's {@code Setting::PASSWORD_CHAR_CLASSES}. */
	static final List<String> CHAR_CLASSES = List.of("uppercase", "lowercase", "digits", "special_chars");
	private static final Pattern UPPERCASE = Pattern.compile("[A-Z]");
	private static final Pattern LOWERCASE = Pattern.compile("[a-z]");
	private static final Pattern DIGITS = Pattern.compile("[0-9]");
	/** ASCII, graphic and not alphanumeric. */
	private static final Pattern SPECIAL = Pattern.compile("[\\x21-\\x2F\\x3A-\\x40\\x5B-\\x60\\x7B-\\x7E]");

	private final RedmineDatabase redmine;
	private final UserRepository users;
	private final SettingsRepository settings;
	private final Clock clock;

	public PasswordService(RedmineDatabase redmine, UserRepository users, SettingsRepository settings, Clock clock) {
		this.redmine = Objects.requireNonNull(redmine, "redmine");
		this.users = Objects.requireNonNull(users, "users");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	/** Whether the user must change the password before anything else. */
	public boolean mustChange(UserAccount user) {
		return user.mustChangePassword(clock.instant(), settings.passwordMaxAge());
	}

	/** The rules to show on the form: minimum length and required character classes. */
	public record Rules(int minLength, List<String> requiredCharClasses) {
	}

	public Rules rules() {
		return new Rules(settings.passwordMinLength(), settings.passwordRequiredCharClasses());
	}

	/**
	 * @throws ValidationException with field keys {@code password}, {@code newPassword},
	 *                             {@code newPasswordConfirmation}
	 */
	/** The user's password is this one (sudo mode). */
	public boolean verify(long userId, String password) {
		if (password == null || password.isEmpty()) {
			return false;
		}
		java.util.Optional<UserAccount> user = users.findById(userId);
		if (user.isPresent() && user.get().authSourceId() != null) {
			// check_password?: an LDAP user's password is the directory's (T-404)
			return ldap != null && ldap.check(user.get(), password);
		}
		return users.password(userId).map(s -> RedminePassword.matches(s.salt(), s.hashedPassword(), password)).orElse(false);
	}

	private org.tamacat.tickets.authsource.LdapAuthentication ldap;

	/** The LDAP sources for {@link #verify} of their users (sudo mode); set once at start. */
	public PasswordService withLdap(org.tamacat.tickets.authsource.LdapAuthentication ldap) {
		this.ldap = ldap;
		return this;
	}

	public void change(long userId, String current, String newPassword, String confirmation) {
		change(userId, current, newPassword, confirmation, null);
	}

	/** {@code MyController#password}: also mails the security notification (T-304), with the remote address. */
	public void change(long userId, String current, String newPassword, String confirmation, String remoteIp) {
		redmine.requireWritable();
		UserAccount user = users.findById(userId).orElseThrow(() -> new NotFoundException("user " + userId));
		if (!user.changePasswordAllowed()) {
			throw new ForbiddenException();
		}
		UserRepository.StoredPassword stored = users.password(userId).orElseThrow();
		if (current == null || !RedminePassword.matches(stored.salt(), stored.hashedPassword(), current)) {
			throw ValidationException.of("password", "error.password.wrong");
		}
		if (current.equals(newPassword)) {
			throw ValidationException.of("newPassword", "error.password.mustBeDifferent");
		}
		List<String> errors = validate(user, newPassword == null ? "" : newPassword);
		if (!errors.isEmpty()) {
			throw ValidationException.of("newPassword", errors.get(0));
		}
		if (!newPassword.equals(confirmation)) {
			throw ValidationException.of("newPasswordConfirmation", "error.password.confirmation");
		}
		RedminePassword.Stored next = RedminePassword.create(newPassword);
		Database db = redmine.database();
		db.inTransaction(tx -> {
			users.updatePassword(tx, userId, next.salt(), next.hashedPassword(), clock.instant());
			return null;
		});
		org.tamacat.tickets.mail.MailEvents.add(new org.tamacat.tickets.mail.MailEvents.PasswordUpdated(userId, userId, remoteIp));
		LOG.info("Password changed for '{}'", user.login());
	}

	/** Redmine's password validations, as message keys (first one first). */
	List<String> validate(UserAccount user, String password) {
		List<String> errors = new ArrayList<>();
		int min = settings.passwordMinLength();
		if (password.codePointCount(0, password.length()) < min) {
			errors.add("error.password.tooShort");
		}
		for (String c : settings.passwordRequiredCharClasses()) {
			Pattern p = switch (c) {
				case "uppercase" -> UPPERCASE;
				case "lowercase" -> LOWERCASE;
				case "digits" -> DIGITS;
				case "special_chars" -> SPECIAL;
				default -> null;
			};
			if (p != null && !p.matcher(password).find()) {
				errors.add("error.password.mustContain." + c);
			}
		}
		List<String> bad = new ArrayList<>(List.of(user.login(), user.firstname(), user.lastname()));
		bad.addAll(users.emailAddresses(user.id()));
		if (bad.stream().anyMatch(password::equalsIgnoreCase)) {
			errors.add("error.password.tooSimple");
		}
		return errors;
	}
}
