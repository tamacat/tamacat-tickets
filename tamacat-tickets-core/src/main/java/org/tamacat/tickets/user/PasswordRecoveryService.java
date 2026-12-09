/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.admin.SettingAdmin;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.security.RedminePassword;
import org.tamacat.tickets.setting.SettingsRepository;

/**
 * Password recovery (T-304, Redmine's {@code AccountController#lost_password}): a token sent to
 * the address the user gives, valid one day, then a new password. An unknown address is not
 * told apart from a known one (no address harvesting).
 */
public final class PasswordRecoveryService {

	private static final Logger LOG = LoggerFactory.getLogger(PasswordRecoveryService.class);

	/** What asking for a recovery mail gives. */
	public sealed interface Request {
		/** The mail is on its way, or the address is unknown: the same answer. */
		record Sent() implements Request {
		}

		/** The account is registered, not yet active ({@code account_pending}). */
		record Pending(long userId) implements Request {
		}

		/** The account is locked. */
		record Locked() implements Request {
		}
	}

	/** The state of a recovery token. */
	public sealed interface Recovery {
		record Valid(UserAccount user) implements Recovery {
		}

		/** Expired: ask again. */
		record Expired() implements Recovery {
		}

		/** Unknown, or the user is not active: Redmine goes to the home page. */
		record Invalid() implements Recovery {
		}
	}

	private final Database db;
	private final UserRepository users;
	private final PasswordService passwords;
	private final SettingsRepository settings;
	private final Clock clock;

	public PasswordRecoveryService(Database db, UserRepository users, PasswordService passwords, SettingsRepository settings, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.users = Objects.requireNonNull(users, "users");
		this.passwords = Objects.requireNonNull(passwords, "passwords");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	/** {@code Setting.lost_password?}. */
	public boolean enabled() {
		return "1".equals(SettingAdmin.value(settings, "lost_password").strip());
	}

	private Instant now() {
		return clock.instant().truncatedTo(ChronoUnit.SECONDS);
	}

	/**
	 * {@code POST /account/lost_password}: {@code User.find_by_mail} (any of the user's
	 * addresses, ignoring case); a new recovery token mailed to the address given.
	 *
	 * @throws ForbiddenException  when password recovery is off
	 * @throws ValidationException {@code mail: error.account.cannotChangePassword} for a user
	 *                             of an external authentication source
	 */
	public Request request(String mail) {
		requireEnabled();
		String email = mail == null ? "" : mail.strip();
		Optional<Long> userId = email.isEmpty() ? Optional.empty() : db.queryOne(PreparedSql.of("select u.id from users u join email_addresses e"
				+ " on e.user_id = u.id where u.type in ('User', 'AnonymousUser') and lower(e.address) = lower(?) order by u.id", email),
				r -> r.getLong(1));
		Optional<UserAccount> user = userId.flatMap(users::findById);
		if (user.isEmpty()) {
			LOG.info("Password recovery asked for an unknown address");
			return new Request.Sent();
		}
		UserAccount u = user.get();
		if (!u.active()) {
			return u.status() == UserAccount.STATUS_REGISTERED ? new Request.Pending(u.id()) : new Request.Locked();
		}
		if (!u.changePasswordAllowed()) {
			throw ValidationException.of("mail", "error.account.cannotChangePassword");
		}
		List<String> mails = users.emailAddresses(u.id());
		String recipient = mails.stream().filter(m -> m.equalsIgnoreCase(email)).findFirst()
				.orElseGet(() -> db.queryOne(PreparedSql.of("select address from email_addresses where user_id = ? and is_default = ? order by id",
						u.id(), true), r -> r.getString(1)).orElse(email));
		String token = db.inTransaction(tx -> AccountTokens.create(tx, u.id(), AccountTokens.RECOVERY, now()));
		MailEvents.add(new MailEvents.LostPassword(u.id(), token, recipient));
		LOG.info("Password recovery mail for '{}'", u.login());
		return new Request.Sent();
	}

	/** {@code GET /account/lost_password} with a token: whether it can still be used, and by whom. */
	public Recovery check(String token) {
		requireEnabled();
		Optional<AccountTokens.Token> t = AccountTokens.find(db, AccountTokens.RECOVERY, token);
		if (t.isEmpty()) {
			return new Recovery.Invalid();
		}
		if (t.get().expired(clock.instant())) {
			return new Recovery.Expired();
		}
		Optional<UserAccount> u = users.findById(t.get().userId());
		return u.isPresent() && u.get().active() ? new Recovery.Valid(u.get()) : new Recovery.Invalid();
	}

	/**
	 * {@code POST /account/lost_password} with a token: the new password (Redmine's validations;
	 * not the current one when it must be changed). The token and the user's sessions and
	 * autologin keys go; a security notification is mailed.
	 *
	 * @return the user, or empty when the token is no longer valid
	 * @throws ValidationException {@code newPassword} / {@code newPasswordConfirmation}
	 */
	public Optional<UserAccount> reset(String token, String newPassword, String confirmation, String remoteIp) {
		if (!(check(token) instanceof Recovery.Valid v)) {
			return Optional.empty();
		}
		UserAccount user = v.user();
		String pw = newPassword == null ? "" : newPassword;
		if (passwords.mustChange(user) && passwords.verify(user.id(), pw)) {
			throw ValidationException.of("newPassword", "error.password.mustBeDifferent");
		}
		List<String> errors = passwords.validate(user, pw);
		if (!errors.isEmpty()) {
			throw ValidationException.of("newPassword", errors.get(0));
		}
		if (!pw.equals(confirmation)) {
			throw ValidationException.of("newPasswordConfirmation", "error.password.confirmation");
		}
		RedminePassword.Stored next = RedminePassword.create(pw);
		// user.save: a user without preferences gets the row with the defaults (as UserAdmin#update)
		new AccountService(db, settings, clock).ensurePreferences(user.id());
		db.inTransaction(tx -> {
			users.updatePassword(tx, user.id(), next.salt(), next.hashedPassword(), clock.instant()); // the recovery token goes too
			return null;
		});
		MailEvents.add(new MailEvents.PasswordUpdated(user.id(), user.id(), remoteIp));
		LOG.info("Password reset for '{}' from {}", user.login(), remoteIp);
		return Optional.of(user);
	}

	private void requireEnabled() {
		if (!enabled()) {
			throw new ForbiddenException();
		}
	}
}
