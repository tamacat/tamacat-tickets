/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.security.webauthn.WebAuthn;
import org.tamacat.tickets.security.webauthn.WebAuthnException;

/**
 * Passkeys (WebAuthn, T-403, DESIGN.md 5.7), from tamacat-monitor, in the extension tables
 * {@code ttkt_passkey_users} and {@code ttkt_user_passkeys} (migration V005). Used two ways:
 * <ul>
 * <li>Sign-in without login and password: a discoverable credential with user verification
 * (biometrics or PIN), so the passkey alone is a multi-factor sign-in (also for a user with
 * Redmine's two-factor authentication).</li>
 * <li>Second step after the password, as the code of an authenticator app (user verification not
 * required). A user with a passkey is asked for the second step even without Redmine's
 * two-factor authentication.</li>
 * </ul>
 * Redmine knows nothing of them: in Redmine the same user signs in with the password (and the
 * Redmine two-factor authentication, when set up).
 * <p>
 * The callers check the password (sudo mode) before a registration and audit the events. Failed
 * passwordless sign-ins count against the client address, as wrong passwords do.
 */
public final class PasskeyService {

	private static final Logger LOG = LoggerFactory.getLogger(PasskeyService.class);

	/** Longest passkey name. */
	public static final int MAX_NAME = 100;
	/** Most passkeys per user. */
	public static final int MAX_PER_USER = 20;

	public record Passkey(long id, String name, int algorithm, boolean backedUp, Instant createdAt, Instant lastUsedAt) {
	}

	/** Data for navigator.credentials.create (the challenge is kept by the caller until the response). */
	public record CreationOptions(byte[] challenge, byte[] userHandle, List<byte[]> excludeCredentials) {
	}

	/** Data for navigator.credentials.get. */
	public record RequestOptions(byte[] challenge, List<byte[]> allowCredentials) {
	}

	/** A response of navigator.credentials.get. */
	public record AssertionResponse(byte[] credentialId, byte[] clientDataJson, byte[] authenticatorData, byte[] signature,
			byte[] userHandle) {
	}

	/** The outcome of a sign-in with a passkey alone; a failure carries a message key and the reason for the log. */
	public sealed interface LoginResult {
		record Success(UserAccount user) implements LoginResult {
		}

		record Failure(String messageKey, Long userId, String login, String reason) implements LoginResult {
		}
	}

	private record Stored(long id, long userId, byte[] publicKey, long signCount) {
	}

	private final Database db;
	private final WebAuthn webauthn;
	private final UserRepository users;
	private final LockoutStore lockout;
	private final LoginPolicy policy;
	private final Clock clock;

	/**
	 * @param db null, or webauthn null: passkeys are off (no extension tables, or no RP ID) and
	 *            every operation but {@link #enabled()} and {@link #count(long)} is refused
	 */
	public PasskeyService(Database db, WebAuthn webauthn, UserRepository users, LockoutStore lockout, LoginPolicy policy, Clock clock) {
		this.db = db;
		this.webauthn = webauthn;
		this.users = Objects.requireNonNull(users, "users");
		this.lockout = Objects.requireNonNull(lockout, "lockout");
		this.policy = Objects.requireNonNull(policy, "policy");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	public boolean enabled() {
		return db != null && webauthn != null;
	}

	public WebAuthn.RelyingParty relyingParty() {
		return rp().relyingParty();
	}

	public List<Passkey> list(long userId) {
		rp();
		return db.queryList(PreparedSql.of("select id, name, algorithm, backed_up, created_at, last_used_at from ttkt_user_passkeys"
				+ " where user_id = ? order by created_at, id", userId),
				r -> new Passkey(r.getLong("id"), r.getString("name"), r.getInt("algorithm"), r.getBoolean("backed_up"),
						r.getInstant("created_at"), r.getInstant("last_used_at")));
	}

	/** The user's passkeys (0 when passkeys are off). */
	public int count(long userId) {
		if (!enabled()) {
			return 0;
		}
		return db.queryOne(PreparedSql.of("select count(*) from ttkt_user_passkeys where user_id = ?", userId), r -> r.getInt(1)).orElse(0);
	}

	/** After the password: the second step is needed because the user has a passkey. */
	public boolean secondStep(UserAccount user) {
		return count(user.id()) > 0;
	}

	// ---- registration (my account, after the password) ----

	/** The creation options; the user handle is created on first use. */
	public CreationOptions startRegistration(UserAccount user) {
		rp();
		return db.inTransaction(tx -> {
			byte[] handle = tx.queryOne(PreparedSql.of("select user_handle from ttkt_passkey_users where user_id = ?", user.id()),
					r -> r.getBytes(1)).orElse(null);
			if (handle == null) {
				handle = WebAuthn.newChallenge(); // 32 random bytes
				tx.update(PreparedSql.of("insert into ttkt_passkey_users (user_id, user_handle, created_at) values (?, ?, ?)", user.id(),
						handle, clock.instant()));
			}
			List<byte[]> exclude = tx.queryList(PreparedSql.of("select credential_id from ttkt_user_passkeys where user_id = ?", user.id()),
					r -> r.getBytes(1));
			if (exclude.size() >= MAX_PER_USER) {
				throw new ConflictException("error.passkey.tooMany");
			}
			return new CreationOptions(WebAuthn.newChallenge(), handle, exclude);
		});
	}

	/** Verifies the authenticator's response to {@link #startRegistration} and stores the passkey. */
	public Passkey finishRegistration(UserAccount user, byte[] challenge, String name, byte[] clientDataJson, byte[] attestationObject,
			String transports) {
		String n = validName(name);
		WebAuthn.NewCredential c;
		try {
			c = rp().verifyRegistration(clientDataJson, attestationObject, challenge, true);
		} catch (WebAuthnException e) {
			LOG.warn("Passkey of '{}' not registered: {}", user.login(), e.getMessage());
			throw ValidationException.of("credential", "error.passkey.invalid");
		}
		Instant now = clock.instant();
		String tr = transports == null || transports.isBlank() ? null : transports.strip();
		if (tr != null && (tr.length() > 200 || !tr.matches("[a-z0-9,-]+"))) {
			tr = null;
		}
		String transportList = tr;
		long id = db.inTransaction(tx -> {
			if (tx.queryOne(PreparedSql.of("select 1 from ttkt_user_passkeys where credential_id = ?", c.credentialId()), r -> 1).isPresent()) {
				throw new ConflictException("error.passkey.duplicate");
			}
			if (tx.queryOne(PreparedSql.of("select count(*) from ttkt_user_passkeys where user_id = ?", user.id()), r -> r.getInt(1))
					.orElse(0) >= MAX_PER_USER) {
				throw new ConflictException("error.passkey.tooMany");
			}
			tx.update(PreparedSql.of("insert into ttkt_user_passkeys (user_id, credential_id, public_key, algorithm, sign_count, name,"
					+ " transports, backup_eligible, backed_up, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", user.id(),
					c.credentialId(), c.publicKey(), c.algorithm(), c.signCount(), n,
					transportList == null ? BindValue.ofNull(Types.VARCHAR) : transportList, c.backupEligible(), c.backedUp(), now));
			return tx.queryOne(PreparedSql.of("select id from ttkt_user_passkeys where credential_id = ?", c.credentialId()),
					r -> r.getLong(1)).orElseThrow();
		});
		LOG.info("Passkey '{}' registered for '{}'", n, user.login());
		return new Passkey(id, n, c.algorithm(), c.backedUp(), now, null);
	}

	public void rename(UserAccount user, long passkeyId, String name) {
		String n = validName(name);
		rp();
		if (db.update(PreparedSql.of("update ttkt_user_passkeys set name = ? where id = ? and user_id = ?", n, passkeyId, user.id())) != 1) {
			throw new NotFoundException("passkey " + passkeyId);
		}
	}

	/** Deletes one of the user's own passkeys (the caller checks the password). */
	public void delete(UserAccount user, long passkeyId) {
		rp();
		if (db.update(PreparedSql.of("delete from ttkt_user_passkeys where id = ? and user_id = ?", passkeyId, user.id())) != 1) {
			throw new NotFoundException("passkey " + passkeyId);
		}
	}

	/** An administrator removes all passkeys of a user, or the user is deleted: how many there were. */
	public int deleteAll(long userId) {
		if (db == null) {
			return 0;
		}
		return db.inTransaction(tx -> deleteAll(tx, userId));
	}

	/** {@link #deleteAll(long)} in the caller's transaction (only when the extension tables are there). */
	public static int deleteAll(SqlOperations tx, long userId) {
		int n = tx.update(PreparedSql.of("delete from ttkt_user_passkeys where user_id = ?", userId));
		tx.update(PreparedSql.of("delete from ttkt_passkey_users where user_id = ?", userId));
		return n;
	}

	// ---- sign-in ----

	/** Options for sign-in without a login: any discoverable passkey of this RP. */
	public RequestOptions startLogin() {
		rp();
		return new RequestOptions(WebAuthn.newChallenge(), List.of());
	}

	/**
	 * Sign-in with a passkey alone (user verification required). The user's state (not activated,
	 * locked) is told only after the passkey is verified, as Redmine does after the password;
	 * everything else is {@code error.passkey.failed}.
	 */
	public LoginResult login(byte[] challenge, AssertionResponse a, String clientIp) {
		rp();
		Instant now = clock.instant();
		if (policy.ipMaxFailures() > 0 && lockout.failuresFromAddress(clientIp, now.minus(policy.ipWindow())) >= policy.ipMaxFailures()) {
			return new LoginResult.Failure("error.login.tooManyAttempts", null, "", "too many failures from the address");
		}
		Optional<Stored> stored = find(a.credentialId());
		UserAccount user = stored.flatMap(s -> users.findById(s.userId())).orElse(null);
		if (user == null) {
			return failed(null, "", clientIp, now, "unknown passkey");
		}
		Stored s = stored.get();
		if (a.userHandle() != null && a.userHandle().length > 0) {
			byte[] handle = db.queryOne(PreparedSql.of("select user_handle from ttkt_passkey_users where user_id = ?", user.id()),
					r -> r.getBytes(1)).orElse(null);
			if (handle == null || !Arrays.equals(handle, a.userHandle())) {
				return failed(null, user.login(), clientIp, now, "user handle mismatch");
			}
		}
		WebAuthn.Assertion ok;
		try {
			ok = rp().verifyAssertion(a.clientDataJson(), a.authenticatorData(), a.signature(), challenge, s.publicKey(), s.signCount(), true);
		} catch (WebAuthnException e) {
			return failed(null, user.login(), clientIp, now, "passkey: " + e.getMessage());
		}
		Instant lockedUntil = lockout.lockedUntil(user.id());
		if (lockedUntil != null && lockedUntil.isAfter(now)) {
			return new LoginResult.Failure("error.login.tooManyAttempts", user.id(), user.login(), "locked out until " + lockedUntil);
		}
		if (user.status() == UserAccount.STATUS_REGISTERED) {
			return new LoginResult.Failure("error.login.pending", user.id(), user.login(), "not activated");
		}
		if (!user.active()) {
			return new LoginResult.Failure("error.login.locked", user.id(), user.login(), "locked");
		}
		used(s, ok, now);
		users.updateLastLoginOn(user.id(), now); // as a sign-in with the password (User.try_to_login)
		lockout.recordSuccess(user.id(), user.login(), clientIp, now);
		LOG.info("Successful authentication with a passkey for '{}' from {}", user.login(), clientIp);
		return new LoginResult.Success(user);
	}

	/** Options for the second step: the user's own passkeys. */
	public RequestOptions startSecondStep(long userId) {
		rp();
		return new RequestOptions(WebAuthn.newChallenge(),
				db.queryList(PreparedSql.of("select credential_id from ttkt_user_passkeys where user_id = ?", userId), r -> r.getBytes(1)));
	}

	/**
	 * Second step after the password: true when one of the user's passkeys signed the challenge. A
	 * failure counts as a wrong code (three tries in the second step, the caller's).
	 */
	public boolean verifySecondStep(UserAccount user, byte[] challenge, AssertionResponse a) {
		rp();
		Optional<Stored> stored = find(a.credentialId()).filter(s -> s.userId() == user.id());
		if (stored.isEmpty()) {
			LOG.warn("Second step of '{}' failed: not a passkey of the user", user.login());
			return false;
		}
		try {
			WebAuthn.Assertion ok = rp().verifyAssertion(a.clientDataJson(), a.authenticatorData(), a.signature(), challenge,
					stored.get().publicKey(), stored.get().signCount(), false);
			used(stored.get(), ok, clock.instant());
			return true;
		} catch (WebAuthnException e) {
			LOG.warn("Second step of '{}' failed: passkey: {}", user.login(), e.getMessage());
			return false;
		}
	}

	// ---- parts ----

	private WebAuthn rp() {
		if (!enabled()) {
			throw new ConflictException("error.passkey.disabled");
		}
		return webauthn;
	}

	private Optional<Stored> find(byte[] credentialId) {
		if (credentialId == null || credentialId.length == 0 || credentialId.length > 1023) {
			return Optional.empty();
		}
		return db.queryOne(PreparedSql.of("select id, user_id, public_key, sign_count from ttkt_user_passkeys where credential_id = ?",
				credentialId), r -> new Stored(r.getLong(1), r.getLong(2), r.getBytes(3), r.getLong(4)));
	}

	private void used(Stored s, WebAuthn.Assertion a, Instant now) {
		db.update(PreparedSql.of("update ttkt_user_passkeys set sign_count = ?, backed_up = ?, last_used_at = ? where id = ?", a.signCount(),
				a.backedUp(), now, s.id()));
	}

	/** Counted against the client address only (no account lock: anyone can present any credential id). */
	private LoginResult failed(Long userId, String login, String clientIp, Instant now, String reason) {
		lockout.recordFailure(null, login, clientIp, now, policy);
		LOG.warn("Failed login with a passkey for '{}' from {}: {}", login, clientIp, reason);
		return new LoginResult.Failure("error.passkey.failed", userId, login, reason);
	}

	private static String validName(String name) {
		String n = name == null ? "" : name.strip();
		if (n.isEmpty() || n.length() > MAX_NAME || n.chars().anyMatch(Character::isISOControl)) {
			throw ValidationException.of("name", "error.passkey.name");
		}
		return n;
	}
}
