/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.tickets.security.RedminePassword;

/**
 * Sign-in with a Redmine user (COMPATIBILITY.md 5.1), following Redmine's
 * {@code User.try_to_login!} and {@code AccountController#password_authentication}:
 * <ol>
 * <li>the login is stripped; an empty login or password fails</li>
 * <li>the user is found by login (exact match first, then case-insensitive)</li>
 * <li>the password is checked ({@code SHA1(salt + SHA1(password))})</li>
 * <li>only then the status is told: not activated (2) or locked (3) users cannot sign in</li>
 * <li>{@code last_login_on} is updated (at most once a minute; not in read-only mode)</li>
 * </ol>
 * Not supported yet, and refused rather than bypassed: users of an external authentication
 * source (LDAP, T-404). Users with two-factor authentication get {@link Result.TwofaRequired} (T-112).
 * <p>
 * Added to Redmine's behaviour: account and client-address lockout ({@link LoginPolicy}).
 */
public final class LoginService {

	private static final Logger LOG = LoggerFactory.getLogger(LoginService.class);
	/** Hashed when no user is found, so that the response time does not tell whether a login exists. */
	private static final String DUMMY_SALT = "00000000000000000000000000000000";

	/** The outcome; a failure carries a message key for the user. */
	public sealed interface Result {
		record Success(UserAccount user) implements Result {
		}

		/** {@code error.login.invalid} for an unknown login or wrong password (one message for both). */
		record Failure(String messageKey) implements Result {
		}

		/** The password is right; the user must now give a code ({@link TwofaService}, T-112). */
		record TwofaRequired(UserAccount user) implements Result {
		}
	}

	private final UserRepository users;
	private final LockoutStore lockout;
	private final LoginPolicy policy;
	private final Clock clock;
	private final boolean writable;
	private final TwofaService twofa;

	/**
	 * @param writable false in read-only mode: {@code last_login_on} is not updated
	 */
	public LoginService(UserRepository users, LockoutStore lockout, LoginPolicy policy, Clock clock, boolean writable) {
		this(users, lockout, policy, clock, writable, null);
	}

	/** With the second step (two-factor authentication). */
	public LoginService(UserRepository users, LockoutStore lockout, LoginPolicy policy, Clock clock, boolean writable, TwofaService twofa) {
		this.users = Objects.requireNonNull(users, "users");
		this.lockout = Objects.requireNonNull(lockout, "lockout");
		this.policy = Objects.requireNonNull(policy, "policy");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.writable = writable;
		this.twofa = twofa;
	}

	public Result authenticate(String login, String password, String clientIp) {
		Instant now = clock.instant();
		String l = login == null ? "" : login.strip();
		String p = password == null ? "" : password;
		if (l.isEmpty() || p.isEmpty()) {
			return new Result.Failure("error.login.invalid");
		}
		if (policy.ipMaxFailures() > 0 && lockout.failuresFromAddress(clientIp, now.minus(policy.ipWindow())) >= policy.ipMaxFailures()) {
			RedminePassword.hash(DUMMY_SALT, p);
			LOG.warn("Failed login for '{}' from {}: too many failures from the address", l, clientIp);
			return new Result.Failure("error.login.tooManyAttempts");
		}
		Optional<UserAccount> found = users.findByLogin(l);
		if (found.isEmpty()) {
			RedminePassword.hash(DUMMY_SALT, p);
			return fail(null, l, clientIp, now, "unknown login", "error.login.invalid");
		}
		UserAccount user = found.get();
		Instant lockedUntil = lockout.lockedUntil(user.id());
		if (lockedUntil != null && lockedUntil.isAfter(now)) {
			RedminePassword.hash(DUMMY_SALT, p);
			LOG.warn("Failed login for '{}' from {}: locked out until {}", l, clientIp, lockedUntil);
			return new Result.Failure("error.login.tooManyAttempts");
		}
		if (!user.changePasswordAllowed()) {
			LOG.warn("Failed login for '{}' from {}: external authentication source is not supported yet", l, clientIp);
			return new Result.Failure("error.login.authSourceNotSupported");
		}
		Optional<UserRepository.StoredPassword> stored = users.password(user.id());
		if (stored.isEmpty() || !RedminePassword.matches(stored.get().salt(), stored.get().hashedPassword(), p)) {
			return fail(user.id(), l, clientIp, now, "wrong password", "error.login.invalid");
		}
		// the password is right: now the account state may be told (as Redmine does)
		if (user.status() == UserAccount.STATUS_REGISTERED) {
			return new Result.Failure("error.login.pending");
		}
		if (!user.active()) {
			return new Result.Failure("error.login.locked");
		}
		// User.try_to_login updates last_login_on before the second step
		if (writable) {
			users.updateLastLoginOn(user.id(), now);
		}
		if (user.twofaActive()) {
			if (!TwofaService.SCHEMES.contains(user.twofaScheme())) {
				LOG.info("Login for '{}' refused: two-factor scheme {} is not supported", l, user.twofaScheme());
				return new Result.Failure("error.login.twofaNotSupported");
			}
			return new Result.TwofaRequired(user);
		}
		if (twofa != null && twofa.mustActivate(user)) {
			// Redmine makes the user set it up first; that page comes with P3
			LOG.info("Login for '{}' refused: two-factor authentication must be set up (in Redmine for now)", l);
			return new Result.Failure("error.login.twofaSetupRequired");
		}
		lockout.recordSuccess(user.id(), l, clientIp, now);
		LOG.info("Successful authentication for '{}' from {}", user.login(), clientIp);
		return new Result.Success(user);
	}

	/** The second step succeeded: the sign-in counts as a success (lockout). */
	public void twofaSucceeded(UserAccount user, String clientIp) {
		lockout.recordSuccess(user.id(), user.login(), clientIp, clock.instant());
		LOG.info("Successful two-factor authentication for '{}' from {}", user.login(), clientIp);
	}

	private Result fail(Long userId, String login, String clientIp, Instant now, String reason, String key) {
		lockout.recordFailure(userId, login, clientIp, now, policy);
		LOG.warn("Failed login for '{}' from {}: {}", login, clientIp, reason);
		return new Result.Failure(key);
	}
}
