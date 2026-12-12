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
import org.tamacat.tickets.common.LogText;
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

		/**
		 * An unknown login found in an LDAP source whose attributes do not make a valid user
		 * (T-404): Redmine's {@code onthefly_creation_failed}, the registration form.
		 */
		record RegistrationRequired(org.tamacat.tickets.authsource.LdapClient.UserAttributes attributes, java.util.Map<String, String> errors)
				implements Result {
		}
	}

	private final UserRepository users;
	private final LockoutStore lockout;
	private final LoginPolicy policy;
	private final Clock clock;
	private final boolean writable;
	private final TwofaService twofa;
	private final org.tamacat.tickets.authsource.LdapAuthentication ldap;

	/**
	 * @param writable false in read-only mode: {@code last_login_on} is not updated
	 */
	public LoginService(UserRepository users, LockoutStore lockout, LoginPolicy policy, Clock clock, boolean writable) {
		this(users, lockout, policy, clock, writable, null);
	}

	/** With the second step (two-factor authentication). */
	public LoginService(UserRepository users, LockoutStore lockout, LoginPolicy policy, Clock clock, boolean writable, TwofaService twofa) {
		this(users, lockout, policy, clock, writable, twofa, null);
	}

	/** With LDAP sources (T-404); ldap null: users of an auth source cannot sign in. */
	public LoginService(UserRepository users, LockoutStore lockout, LoginPolicy policy, Clock clock, boolean writable, TwofaService twofa,
			org.tamacat.tickets.authsource.LdapAuthentication ldap) {
		this.ldap = ldap;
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
			LOG.warn("Failed login for '{}' from {}: too many failures from the address", LogText.of(l), LogText.of(clientIp));
			return new Result.Failure("error.login.tooManyAttempts");
		}
		Optional<UserAccount> found = users.findByLogin(l);
		boolean created = false;
		if (found.isEmpty() && ldap != null && writable) {
			// not yet registered: try the sources with on-the-fly registration (T-404)
			switch (ldap.register(l, p)) {
				case org.tamacat.tickets.authsource.LdapAuthentication.Onthefly.Created c -> {
					found = users.findById(c.userId());
					created = true;
				}
				case org.tamacat.tickets.authsource.LdapAuthentication.Onthefly.Incomplete i -> {
					return new Result.RegistrationRequired(i.attributes(), i.errors());
				}
				case org.tamacat.tickets.authsource.LdapAuthentication.Onthefly.None n -> {
				}
			}
		}
		if (found.isEmpty()) {
			RedminePassword.hash(DUMMY_SALT, p);
			return fail(null, l, clientIp, now, "unknown login", "error.login.invalid");
		}
		UserAccount user = found.get();
		Instant lockedUntil = lockout.lockedUntil(user.id());
		if (lockedUntil != null && lockedUntil.isAfter(now)) {
			RedminePassword.hash(DUMMY_SALT, p);
			LOG.warn("Failed login for '{}' from {}: locked out until {}", LogText.of(l), LogText.of(clientIp), lockedUntil);
			return new Result.Failure("error.login.tooManyAttempts");
		}
		if (user.authSourceId() != null) {
			// LDAP (T-404): the source checks the password; a source that cannot be reached is a failure
			if (ldap == null) {
				// LDAP off (the default): the same answer as a wrong password, whatever the password (the user is not told apart)
				RedminePassword.hash(DUMMY_SALT, p);
				return fail(user.id(), l, clientIp, now, "LDAP authentication is off", "error.login.invalid");
			}
			if (!created && !ldap.check(user, p)) {
				return fail(user.id(), l, clientIp, now, "wrong password (LDAP)", "error.login.invalid");
			}
		} else {
			Optional<UserRepository.StoredPassword> stored = users.password(user.id());
			if (stored.isEmpty() || !RedminePassword.matches(stored.get().salt(), stored.get().hashedPassword(), p)) {
				return fail(user.id(), l, clientIp, now, "wrong password", "error.login.invalid");
			}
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
				LOG.info("Login for '{}' refused: two-factor scheme {} is not supported", LogText.of(l), LogText.of(user.twofaScheme()));
				return new Result.Failure("error.login.twofaNotSupported");
			}
			return new Result.TwofaRequired(user);
		}
		// a user who must set up two-factor authentication is signed in and sent to that page (T-305)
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
		LOG.warn("Failed login for '{}' from {}: {}", LogText.of(login), LogText.of(clientIp), reason);
		return new Result.Failure(key);
	}
}
