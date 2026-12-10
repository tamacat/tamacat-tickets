/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.security.RedminePassword;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.store.schema.RedmineDatabase;

class LoginServiceTest {

	/** A clock the test moves. */
	static final class TestClock extends Clock {
		Instant now = Instant.parse("2026-11-28T09:00:00Z");

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}

		void advance(Duration d) {
			now = now.plus(d);
		}
	}

	private final TestClock clock = new TestClock();
	private AppConfig config;
	private RedmineDatabase redmine;
	private Database db;
	private UserRepository users;

	static void insertUser(Database db, long id, String login, String password, int status, Long authSourceId, String twofa) {
		RedminePassword.Stored p = RedminePassword.create(password);
		db.update(PreparedSql.of("insert into users (id, login, hashed_password, salt, firstname, lastname, admin, status,"
				+ " language, type, mail_notification, must_change_passwd, twofa_required, auth_source_id, twofa_scheme)"
				+ " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", id, login, p.hashedPassword(), p.salt(), "Taro", "Yamada",
				false, status, "", "User", "only_my_events", false, false,
				authSourceId == null ? org.tamacat.dao.BindValue.ofNull(java.sql.Types.INTEGER) : authSourceId,
				twofa == null ? org.tamacat.dao.BindValue.ofNull(java.sql.Types.VARCHAR) : twofa));
	}

	@BeforeEach
	void setUp() {
		config = new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "db.user", "sa"));
		try (PooledDatabase p = DatabaseFactory.create(config, "db", "init")) {
			new DatabaseInitializer(p.database()).initialize("en", "Admin-Pass1");
			insertUser(p.database(), 5, "taro", "Password123!", UserAccount.STATUS_ACTIVE, null, null);
			insertUser(p.database(), 6, "locked", "Password123!", UserAccount.STATUS_LOCKED, null, null);
			insertUser(p.database(), 7, "pending", "Password123!", UserAccount.STATUS_REGISTERED, null, null);
			insertUser(p.database(), 8, "ldap", "Password123!", UserAccount.STATUS_ACTIVE, 1L, null);
			insertUser(p.database(), 9, "twofa", "Password123!", UserAccount.STATUS_ACTIVE, null, "totp");
		}
		redmine = RedmineDatabase.open(config);
		db = redmine.database();
		users = new UserRepository(db);
	}

	@AfterEach
	void tearDown() {
		redmine.close();
	}

	private LoginService service(LockoutStore store, boolean writable) {
		return new LoginService(users, store, LoginPolicy.DEFAULT, clock, writable);
	}

	private LoginService service() {
		return service(new LockoutStore.Db(db), true);
	}

	private Instant lastLoginOn(long id) {
		return db.queryList(PreparedSql.of("select last_login_on from users where id = ?", id), r -> r.getInstant("last_login_on"))
				.get(0);
	}

	private static String failure(LoginService.Result r) {
		return assertInstanceOf(LoginService.Result.Failure.class, r).messageKey();
	}

	@Test
	void signsInLikeRedmine() {
		LoginService s = service();
		LoginService.Result r = s.authenticate("  admin ", "Admin-Pass1", "192.0.2.1");
		UserAccount admin = assertInstanceOf(LoginService.Result.Success.class, r).user();
		assertEquals(1, admin.id());
		assertEquals(clock.now, lastLoginOn(1));
		// case-insensitive login, and last_login_on is not rewritten within a minute
		clock.advance(Duration.ofSeconds(30));
		assertInstanceOf(LoginService.Result.Success.class, s.authenticate("ADMIN", "Admin-Pass1", "192.0.2.1"));
		assertEquals(clock.now.minusSeconds(30), lastLoginOn(1));
		clock.advance(Duration.ofSeconds(31));
		s.authenticate("admin", "Admin-Pass1", "192.0.2.1");
		assertEquals(clock.now, lastLoginOn(1));
	}

	@Test
	void failuresDoNotTellWhetherTheLoginExists() {
		LoginService s = service();
		assertEquals("error.login.invalid", failure(s.authenticate("admin", "wrong", "192.0.2.1")));
		assertEquals("error.login.invalid", failure(s.authenticate("nobody", "Admin-Pass1", "192.0.2.1")));
		assertEquals("error.login.invalid", failure(s.authenticate("", "x", "192.0.2.1")));
		assertEquals("error.login.invalid", failure(s.authenticate("admin", "", "192.0.2.1")));
		// the account state is told only with the right password
		assertEquals("error.login.invalid", failure(s.authenticate("locked", "wrong", "192.0.2.1")));
		assertEquals("error.login.locked", failure(s.authenticate("locked", "Password123!", "192.0.2.1")));
		assertEquals("error.login.pending", failure(s.authenticate("pending", "Password123!", "192.0.2.1")));
		assertNull(lastLoginOn(6));
	}

	@Test
	void unsupportedMethodsAreRefusedNotBypassed() {
		LoginService s = service();
		// LDAP off (the default, T-404): the same answer as a wrong password, never the hashed_password column
		assertEquals("error.login.invalid", failure(s.authenticate("ldap", "Password123!", "192.0.2.1")));
		assertEquals("error.login.invalid", failure(s.authenticate("ldap", "wrong", "192.0.2.1")));
		assertNull(lastLoginOn(8));
		// two-factor users get the second step (T-112); last_login_on is updated first, as Redmine does
		assertInstanceOf(LoginService.Result.TwofaRequired.class, s.authenticate("twofa", "Password123!", "192.0.2.1"));
	}

	@Test
	void accountLockout() {
		for (LockoutStore store : new LockoutStore[] { new LockoutStore.Db(db), new LockoutStore.Memory() }) {
			LoginService s = service(store, true);
			for (int i = 0; i < 5; i++) {
				assertEquals("error.login.invalid", failure(s.authenticate("taro", "wrong" + i, "192.0.2." + i)));
			}
			// locked for 15 minutes, even with the right password
			assertEquals("error.login.tooManyAttempts", failure(s.authenticate("taro", "Password123!", "192.0.2.9")));
			clock.advance(Duration.ofMinutes(16));
			assertInstanceOf(LoginService.Result.Success.class, s.authenticate("taro", "Password123!", "192.0.2.9"));
			// a success clears the count
			for (int i = 0; i < 4; i++) {
				s.authenticate("taro", "wrong", "192.0.2.10");
			}
			assertInstanceOf(LoginService.Result.Success.class, s.authenticate("taro", "Password123!", "192.0.2.11"));
		}
	}

	@Test
	void clientAddressLockout() {
		LoginService s = service();
		for (int i = 0; i < 20; i++) {
			s.authenticate("user" + i, "x", "198.51.100.7");
		}
		assertEquals("error.login.tooManyAttempts", failure(s.authenticate("admin", "Admin-Pass1", "198.51.100.7")));
		assertInstanceOf(LoginService.Result.Success.class, s.authenticate("admin", "Admin-Pass1", "198.51.100.8"));
		clock.advance(Duration.ofMinutes(16));
		assertInstanceOf(LoginService.Result.Success.class, s.authenticate("admin", "Admin-Pass1", "198.51.100.7"));
	}

	@Test
	void readOnlyModeDoesNotWriteLastLoginOn() {
		LoginService s = service(new LockoutStore.Memory(), false);
		assertInstanceOf(LoginService.Result.Success.class, s.authenticate("taro", "Password123!", "192.0.2.1"));
		assertNull(lastLoginOn(5));
	}
}
