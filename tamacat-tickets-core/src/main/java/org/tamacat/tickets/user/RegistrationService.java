/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.admin.SettingAdmin;
import org.tamacat.tickets.admin.UserAdmin;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.setting.SettingsRepository;

/**
 * Self-registration and account activation (T-304, Redmine's {@code AccountController#register},
 * {@code #activate} and {@code #activation_email}). The setting {@code self_registration} says
 * how a new account becomes active: by a link mailed to the user, by an administrator (who gets
 * a mail), or at once.
 */
public final class RegistrationService {

	private static final Logger LOG = LoggerFactory.getLogger(RegistrationService.class);

	/** {@code Setting.self_registration}. */
	public enum Mode {
		/** "0": no registration. */
		DISABLED,
		/** "1": activation by the link mailed to the user. */
		EMAIL,
		/** "2" (default): activation by an administrator. */
		MANUAL,
		/** "3": active at once, signed in. */
		AUTOMATIC
	}

	/** A new account: its user, how it gets active and the address the mails go to. */
	public record Registered(long userId, Mode mode, String mail) {
	}

	private final Database db;
	private final SettingsRepository settings;
	private final UserAdmin users;
	private final Clock clock;

	public RegistrationService(Database db, SettingsRepository settings, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.users = new UserAdmin(db, settings, clock);
	}

	public Mode mode() {
		return switch (SettingAdmin.value(settings, "self_registration").strip()) {
			case "1" -> Mode.EMAIL;
			case "3" -> Mode.AUTOMATIC;
			case "0", "" -> Mode.DISABLED;
			default -> Mode.MANUAL; // Setting.self_registration? is any value but "0"
		};
	}

	/** {@code Setting.show_custom_fields_on_registration?}. */
	public boolean showCustomFields() {
		return "1".equals(SettingAdmin.value(settings, "show_custom_fields_on_registration").strip());
	}

	/** The user custom fields of the form. */
	public java.util.List<org.tamacat.tickets.master.Masters.CustomField> customFields() {
		return users.userFields();
	}

	private Instant now() {
		return clock.instant().truncatedTo(ChronoUnit.SECONDS);
	}

	/**
	 * {@code POST /account/register}: the user ({@code login}, names, {@code mail},
	 * {@code language}, {@code mail_notification}, {@code password},
	 * {@code password_confirmation}, {@code custom_field_values}) and the preferences.
	 *
	 * @throws ForbiddenException                                 when registration is off
	 * @throws org.tamacat.tickets.common.ValidationException the user's errors
	 */
	public Registered register(Map<String, ?> user, Map<String, Object> pref) {
		Mode mode = mode();
		if (mode == Mode.DISABLED) {
			throw new ForbiddenException();
		}
		long id = users.register(user, pref, mode == Mode.AUTOMATIC);
		switch (mode) {
			case EMAIL -> sendActivation(id);
			case MANUAL -> MailEvents.add(new MailEvents.ActivationRequest(id));
			default -> {
				// active and signed in
			}
		}
		LOG.info("User registered: id {} ({})", id, mode);
		return new Registered(id, mode, mail(id));
	}

	/**
	 * {@code GET /account/activate?token=}: a registered user with a valid token becomes active.
	 * False for anything else (Redmine goes to the home page).
	 */
	public boolean activate(String token) {
		if (mode() == Mode.DISABLED) {
			return false;
		}
		Optional<AccountTokens.Token> t = AccountTokens.find(db, AccountTokens.REGISTER, token);
		if (t.isEmpty() || t.get().expired(clock.instant())) {
			return false;
		}
		long userId = t.get().userId();
		boolean registered = db.queryOne(PreparedSql.of("select status from users where id = ?", userId), r -> r.getInt(1))
				.map(s -> s == UserAccount.STATUS_REGISTERED).orElse(false);
		if (!registered) {
			return false;
		}
		db.inTransaction(tx -> {
			tx.update(PreparedSql.of("update users set status = ?, updated_on = ? where id = ?", UserAccount.STATUS_ACTIVE, now(), userId));
			AccountTokens.delete(tx, t.get().id());
			return null;
		});
		LOG.info("User activated by the mailed link: id {}", userId);
		return true;
	}

	/**
	 * {@code GET /account/activation_email}: a new activation mail for a registered user (the one
	 * who just failed to sign in), when activation is by mail. The address, or empty.
	 */
	public Optional<String> resendActivation(long userId) {
		if (mode() != Mode.EMAIL) {
			return Optional.empty();
		}
		boolean registered = db.queryOne(PreparedSql.of("select status from users where id = ? and type = 'User'", userId), r -> r.getInt(1))
				.map(s -> s == UserAccount.STATUS_REGISTERED).orElse(false);
		if (!registered) {
			return Optional.empty();
		}
		sendActivation(userId);
		return Optional.ofNullable(mail(userId));
	}

	private void sendActivation(long userId) {
		String token = db.inTransaction(tx -> AccountTokens.create(tx, userId, AccountTokens.REGISTER, now()));
		MailEvents.add(new MailEvents.Register(userId, token));
	}

	private String mail(long userId) {
		return db.queryOne(PreparedSql.of("select address from email_addresses where user_id = ? and is_default = ? order by id", userId, true),
				r -> r.getString(1)).orElse(null);
	}

	/**
	 * The registration form after an LDAP sign-in (T-404): login and source from the sign-in, the
	 * rest from the form; active. ValidationException when not valid.
	 */
	public long registerFromAuthSource(long authSourceId, String login, Map<String, ?> user, Map<String, Object> pref) {
		return users.createFromAuthSource(login, authSourceId, user, pref, "");
	}
}
