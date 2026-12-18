/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.time.Clock;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.LockoutStore;
import org.tamacat.tickets.user.LoginPolicy;
import org.tamacat.tickets.user.LoginService;
import org.tamacat.tickets.user.PasswordService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-009 against Redmine 7.0.3: signing in and changing the password change the same rows.
 * The user {@code taro} / {@code Password123!} comes from docs/reference/sample-data.rb.
 */
class AuthenticationCompatTest {

	private static long taroId(UserRepository users) {
		return users.findByLogin("taro").orElseThrow().id();
	}

	/** Redmine's {@code User.try_to_login} vs LoginService: {@code last_login_on} is set. */
	@Test
	void signingIn() {
		Compat compat = Compat.require();
		Compat.Pair p = compat.pair("login");

		List<String> byRedmine = compat.redmine(p, """
				u = User.try_to_login("taro", "Password123!")
				raise "login failed" unless u
				""");
		List<String> byTickets = compat.tickets(p, db -> {
			LoginService login = new LoginService(new UserRepository(db.database()), new LockoutStore.Db(db.database()),
					LoginPolicy.DEFAULT, Clock.systemUTC(), db.writable());
			assertInstanceOf(LoginService.Result.Success.class, login.authenticate("taro", "Password123!", "192.0.2.1"));
		});
		assertFalse(byRedmine.isEmpty(), "Redmine changed nothing");
		assertEquals(byRedmine, byTickets);

		// a wrong password changes nothing in Redmine's tables (tamacat-tickets counts it in ttkt_*)
		assertEquals(List.of(), compat.redmine(p, "raise 'unexpected' if User.try_to_login('taro', 'wrong')"));
		assertEquals(List.of(), compat.tickets(p, db -> new LoginService(new UserRepository(db.database()),
				new LockoutStore.Db(db.database()), LoginPolicy.DEFAULT, Clock.systemUTC(), true)
				.authenticate("taro", "wrong", "192.0.2.1")));
	}

	/**
	 * Redmine's password change ({@code MyController#password} without the controller's own
	 * session handling: the model save) vs PasswordService: new salt and hash,
	 * {@code passwd_changed_on}, {@code must_change_passwd}, {@code updated_on}, and the deleted
	 * recovery / autologin / session tokens. Then Redmine accepts the password tamacat-tickets set.
	 */
	@Test
	void changingThePassword() {
		Compat compat = Compat.require();
		Compat.Pair p = compat.pair("password");
		compat.sqlOnBoth(p,
				"update users set must_change_passwd = 1 where login = 'taro'",
				"insert into tokens (user_id, action, value, created_on, updated_on) select id, 'session',"
						+ " '0123456789abcdef0123456789abcdef01234567', '2026-11-01 00:00:00', '2026-11-01 00:00:00' from users where login = 'taro'",
				"insert into tokens (user_id, action, value, created_on, updated_on) select id, 'autologin',"
						+ " '1123456789abcdef0123456789abcdef01234567', '2026-11-01 00:00:00', '2026-11-01 00:00:00' from users where login = 'taro'",
				"insert into tokens (user_id, action, value, created_on, updated_on) select id, 'api',"
						+ " '2123456789abcdef0123456789abcdef01234567', '2026-11-01 00:00:00', '2026-11-01 00:00:00' from users where login = 'taro'");

		List<String> byRedmine = compat.redmine(p, """
				u = User.find_by_login("taro")
				u.password, u.password_confirmation = "Changed-Pass2", "Changed-Pass2"
				u.must_change_passwd = false
				u.save!
				""");
		List<String> byTickets = compat.tickets(p, db -> {
			UserRepository users = new UserRepository(db.database());
			new PasswordService(db, users, new SettingsRepository(db.database()), Clock.systemUTC())
					.change(taroId(users), "Password123!", "Changed-Pass2", "Changed-Pass2");
		});
		assertFalse(byRedmine.isEmpty(), "Redmine changed nothing");
		assertEquals(byRedmine, byTickets);

		List<String> check = compat.runner.run(p.ticketsDb(), """
				u = User.try_to_login("taro", "Changed-Pass2")
				puts "OUT:#{!u.nil?} #{u&.must_change_password?}"
				puts "OUT:#{User.try_to_login("taro", "Password123!").nil?}"
				""");
		assertEquals(List.of("true false", "true"), check, "Redmine reads the password tamacat-tickets set");
	}

	/** Negative control: when the two sides do different things, the comparison says so. */
	@Test
	void theComparisonDetectsADifference() {
		Compat compat = Compat.require();
		Compat.Pair p = compat.pair("control");
		List<String> byRedmine = compat.redmine(p, "User.find_by_login('taro').update_column(:must_change_passwd, true)");
		List<String> byTickets = compat.tickets(p, db -> db.database().update(org.tamacat.dao.PreparedSql.of(
				"update users set must_change_passwd = ?, updated_on = ? where login = ?", true, java.time.Instant.now(), "taro")));
		org.junit.jupiter.api.Assertions.assertNotEquals(byRedmine, byTickets, "update_column does not touch updated_on");
		assertEquals(List.of("users update id=5: must_change_passwd 0 -> 1"), byRedmine);
	}

	/** The fixture itself: Redmine wrote the sample data on a database created by tamacat-tickets. */
	@Test
	void fixtureHasTheSampleData() {
		Compat compat = Compat.require();
		Compat.Pair p = compat.pair("fixture");
		try (var db = org.tamacat.tickets.store.schema.RedmineDatabase.open(compat.config(p.ticketsDb(), false))) {
			UserAccount taro = new UserRepository(db.database()).findByLogin("taro").orElseThrow();
			assertEquals("太郎 山田", taro.displayName(org.tamacat.tickets.user.UserNames.ofFormat("firstname_lastname")));
		}
	}
}
