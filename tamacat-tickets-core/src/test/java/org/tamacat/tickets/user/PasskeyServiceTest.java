/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.security.webauthn.CoseKey;
import org.tamacat.tickets.security.webauthn.SoftAuthenticator;
import org.tamacat.tickets.security.webauthn.WebAuthn;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.store.schema.RedmineDatabase;

class PasskeyServiceTest {

	static final String RP = "tickets.example.com";
	static final String ORIGIN = "https://tickets.example.com";

	private final LoginServiceTest.TestClock clock = new LoginServiceTest.TestClock();
	private RedmineDatabase redmine;
	private Database db;
	private UserRepository users;
	private PasskeyService passkeys;

	@BeforeEach
	void setUp() {
		AppConfig config = new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "db.user", "sa"));
		try (PooledDatabase p = DatabaseFactory.create(config, "db", "init")) {
			new DatabaseInitializer(p.database()).initialize("en", "Admin-Pass1");
			LoginServiceTest.insertUser(p.database(), 5, "taro", "Password123!", UserAccount.STATUS_ACTIVE, null, null);
			LoginServiceTest.insertUser(p.database(), 6, "hanako", "Password123!", UserAccount.STATUS_ACTIVE, null, null);
		}
		redmine = RedmineDatabase.open(config);
		db = redmine.database();
		users = new UserRepository(db);
		passkeys = new PasskeyService(db, new WebAuthn(new WebAuthn.RelyingParty(RP, "tamacat-tickets", Set.of(ORIGIN))), users,
				new LockoutStore.Db(db), new LoginPolicy(5, Duration.ofMinutes(15), 3, Duration.ofMinutes(15)), clock);
	}

	@AfterEach
	void tearDown() {
		redmine.close();
	}

	private UserAccount user(long id) {
		return users.findById(id).orElseThrow();
	}

	/** Registers a passkey of the authenticator for the user. */
	private PasskeyService.Passkey register(UserAccount u, SoftAuthenticator a, String name) {
		PasskeyService.CreationOptions o = passkeys.startRegistration(u);
		a.userHandle = o.userHandle();
		SoftAuthenticator.Created c = a.create(o.challenge());
		return passkeys.finishRegistration(u, o.challenge(), name, c.clientDataJson(), c.attestationObject(), "internal,hybrid");
	}

	private PasskeyService.AssertionResponse assertion(SoftAuthenticator a, byte[] challenge) {
		SoftAuthenticator.Asserted s = a.get(challenge);
		return new PasskeyService.AssertionResponse(s.credentialId(), s.clientDataJson(), s.authenticatorData(), s.signature(), a.userHandle);
	}

	@Test
	void registerAndSignInWithThePasskeyAlone() {
		UserAccount taro = user(5);
		assertFalse(passkeys.secondStep(taro));
		SoftAuthenticator a = new SoftAuthenticator(CoseKey.ES256, RP, ORIGIN);
		a.counter = 1; // a security key with a signature counter (synced passkeys always send 0)
		PasskeyService.Passkey p = register(taro, a, " MacBook ");
		assertEquals("MacBook", p.name());
		assertEquals(1, passkeys.count(5));
		assertTrue(passkeys.secondStep(taro));

		PasskeyService.RequestOptions o = passkeys.startLogin();
		assertTrue(o.allowCredentials().isEmpty(), "any discoverable passkey");
		var r = assertInstanceOf(PasskeyService.LoginResult.Success.class, passkeys.login(o.challenge(), assertion(a, o.challenge()), "192.0.2.1"));
		assertEquals(5, r.user().id());
		assertNotNull(passkeys.list(5).get(0).lastUsedAt());

		// the same response again: the challenge is the caller's, the counter must increase
		var replay = passkeys.login(o.challenge(), assertion(a, o.challenge()), "192.0.2.1");
		assertInstanceOf(PasskeyService.LoginResult.Success.class, replay, "a new counter value with the same challenge");
		a.counter = 1; // an older value: a cloned authenticator?
		var cloned = assertInstanceOf(PasskeyService.LoginResult.Failure.class, passkeys.login(o.challenge(), assertion(a, o.challenge()),
				"192.0.2.1"));
		assertEquals("error.passkey.failed", cloned.messageKey());
	}

	@Test
	void userVerificationIsRequiredWithoutPasswordButNotAsSecondStep() {
		UserAccount taro = user(5);
		SoftAuthenticator a = new SoftAuthenticator(CoseKey.EDDSA, RP, ORIGIN);
		register(taro, a, "key");
		a.userVerified = false;
		byte[] ch = passkeys.startLogin().challenge();
		assertInstanceOf(PasskeyService.LoginResult.Failure.class, passkeys.login(ch, assertion(a, ch), "192.0.2.1"));
		PasskeyService.RequestOptions second = passkeys.startSecondStep(5);
		assertEquals(1, second.allowCredentials().size());
		assertTrue(passkeys.verifySecondStep(taro, second.challenge(), assertion(a, second.challenge())));
		// not the passkey of another user
		assertFalse(passkeys.verifySecondStep(user(6), second.challenge(), assertion(a, second.challenge())));
		// a wrong challenge
		assertFalse(passkeys.verifySecondStep(taro, WebAuthn.newChallenge(), assertion(a, second.challenge())));
	}

	@Test
	void failuresCountAgainstTheAddressAndStatesAreToldAfterTheSignature() {
		UserAccount taro = user(5);
		SoftAuthenticator a = new SoftAuthenticator(CoseKey.RS256, RP, ORIGIN);
		register(taro, a, "key");
		SoftAuthenticator unknown = new SoftAuthenticator(CoseKey.ES256, RP, ORIGIN);
		for (int i = 0; i < 3; i++) {
			byte[] ch = passkeys.startLogin().challenge();
			assertEquals("error.passkey.failed", assertInstanceOf(PasskeyService.LoginResult.Failure.class,
					passkeys.login(ch, assertion(unknown, ch), "192.0.2.9")).messageKey());
		}
		byte[] ch = passkeys.startLogin().challenge();
		assertEquals("error.login.tooManyAttempts", assertInstanceOf(PasskeyService.LoginResult.Failure.class,
				passkeys.login(ch, assertion(a, ch), "192.0.2.9")).messageKey());
		// another address; the account itself is not locked by them
		assertInstanceOf(PasskeyService.LoginResult.Success.class, passkeys.login(ch, assertion(a, ch), "192.0.2.10"));

		db.update(PreparedSql.of("update users set status = 3 where id = 5"));
		ch = passkeys.startLogin().challenge();
		assertEquals("error.login.locked", assertInstanceOf(PasskeyService.LoginResult.Failure.class,
				passkeys.login(ch, assertion(a, ch), "192.0.2.10")).messageKey());

		// the user is gone: the passkey signs nobody in
		db.update(PreparedSql.of("update users set status = 1 where id = 5"));
		db.update(PreparedSql.of("delete from users where id = 5"));
		ch = passkeys.startLogin().challenge();
		assertEquals("error.passkey.failed", assertInstanceOf(PasskeyService.LoginResult.Failure.class,
				passkeys.login(ch, assertion(a, ch), "192.0.2.11")).messageKey());
	}

	@Test
	void manage() {
		UserAccount taro = user(5);
		SoftAuthenticator a = new SoftAuthenticator(CoseKey.ES256, RP, ORIGIN);
		PasskeyService.Passkey p = register(taro, a, "one");
		// the same authenticator again is in excludeCredentials; a duplicate credential id is refused
		assertEquals(1, passkeys.startRegistration(taro).excludeCredentials().size());
		assertThrows(ConflictException.class, () -> register(taro, a, "again"));
		assertThrows(ValidationException.class, () -> register(taro, new SoftAuthenticator(CoseKey.ES256, RP, ORIGIN), " "));
		SoftAuthenticator otherSite = new SoftAuthenticator(CoseKey.ES256, RP, "https://evil.example.com");
		assertThrows(ValidationException.class, () -> register(taro, otherSite, "evil"));

		passkeys.rename(taro, p.id(), "renamed");
		assertEquals("renamed", passkeys.list(5).get(0).name());
		assertThrows(NotFoundException.class, () -> passkeys.rename(user(6), p.id(), "x"), "not hanako's");
		assertThrows(NotFoundException.class, () -> passkeys.delete(user(6), p.id()));

		// the user handle stays the same for the user, and differs between users
		byte[] h1 = passkeys.startRegistration(taro).userHandle();
		assertEquals(UUID.nameUUIDFromBytes(h1), UUID.nameUUIDFromBytes(passkeys.startRegistration(taro).userHandle()));
		assertFalse(UUID.nameUUIDFromBytes(h1).equals(UUID.nameUUIDFromBytes(passkeys.startRegistration(user(6)).userHandle())));

		passkeys.delete(taro, p.id());
		assertEquals(0, passkeys.count(5));
		register(taro, new SoftAuthenticator(CoseKey.ES256, RP, ORIGIN), "a");
		register(taro, new SoftAuthenticator(CoseKey.ES256, RP, ORIGIN), "b");
		assertEquals(2, passkeys.deleteAll(5));
		assertEquals(0, passkeys.count(5));
	}

	@Test
	void off() {
		PasskeyService none = new PasskeyService(db, null, users, new LockoutStore.Memory(), LoginPolicy.DEFAULT, clock);
		assertFalse(none.enabled());
		assertEquals(0, none.count(5));
		assertFalse(none.secondStep(user(5)));
		assertThrows(ConflictException.class, none::startLogin);
	}
}
