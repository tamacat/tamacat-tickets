/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.security.RedminePassword;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.store.schema.RedmineDatabase.ReadOnlyException;
import org.tamacat.tickets.user.LoginServiceTest.TestClock;

class PasswordServiceTest {

	private final TestClock clock = new TestClock();
	private AppConfig config;
	private RedmineDatabase redmine;
	private Database db;
	private PasswordService service;

	@BeforeEach
	void setUp() {
		config = new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "db.user", "sa"));
		try (PooledDatabase p = DatabaseFactory.create(config, "db", "init")) {
			new DatabaseInitializer(p.database()).initialize("en", "admin");
			LoginServiceTest.insertUser(p.database(), 5, "taro", "Password123!", UserAccount.STATUS_ACTIVE, null, null);
			p.database().update(PreparedSql.of("insert into email_addresses (user_id, address, is_default, notify, created_on,"
					+ " updated_on) values (?, ?, ?, ?, ?, ?)", 5, "taro@example.com", true, true, clock.now, clock.now));
			for (String action : List.of("session", "autologin", "recovery", "api", "feeds")) {
				p.database().update(PreparedSql.of("insert into tokens (user_id, action, `value`, created_on, updated_on)"
						+ " values (?, ?, ?, ?, ?)", 5, action, UUID.randomUUID().toString(), clock.now, clock.now));
			}
		}
		open();
	}

	private void open() {
		if (redmine != null) {
			redmine.close();
		}
		redmine = RedmineDatabase.open(config);
		db = redmine.database();
		service = new PasswordService(redmine, new UserRepository(db), new SettingsRepository(db), clock);
	}

	@AfterEach
	void tearDown() {
		redmine.close();
	}

	private String fieldError(Runnable r) {
		ValidationException e = assertThrows(ValidationException.class, r::run);
		return e.fieldErrors().entrySet().iterator().next().toString();
	}

	@Test
	void changesThePasswordAsRedmineDoes() {
		db.update(PreparedSql.of("update users set must_change_passwd = ? where id = ?", true, 5));
		clock.advance(Duration.ofSeconds(1));
		service.change(5, "Password123!", "Another-Pass9", "Another-Pass9");

		var row = db.queryOne(PreparedSql.of("select salt, hashed_password, must_change_passwd, passwd_changed_on, updated_on"
				+ " from users where id = ?", 5), r -> new Object[] { r.getString("salt"), r.getString("hashed_password"),
						r.getBoolean("must_change_passwd"), r.getInstant("passwd_changed_on"), r.getInstant("updated_on") }).orElseThrow();
		assertTrue(RedminePassword.matches((String) row[0], (String) row[1], "Another-Pass9"));
		assertFalse(RedminePassword.matches((String) row[0], (String) row[1], "Password123!"));
		assertEquals(false, row[2]);
		assertEquals(clock.now, row[3]);
		assertEquals(clock.now, row[4]);
		// login tokens are gone (this also ends the user's Redmine sessions); API and feed keys stay
		assertEquals(List.of("api", "feeds"), db.queryList(PreparedSql.of("select action from tokens where user_id = ?"
				+ " order by action", 5), r -> r.getString(1)));
	}

	@Test
	void redmineValidations() {
		assertEquals("password=error.password.wrong", fieldError(() -> service.change(5, "wrong", "Another-Pass9", "Another-Pass9")));
		assertEquals("newPassword=error.password.mustBeDifferent",
				fieldError(() -> service.change(5, "Password123!", "Password123!", "Password123!")));
		assertEquals("newPassword=error.password.tooShort", fieldError(() -> service.change(5, "Password123!", "short", "short")));
		assertEquals("newPassword=error.password.tooSimple",
				fieldError(() -> service.change(5, "Password123!", "TARO@example.com", "TARO@example.com")));
		assertEquals("newPassword=error.password.tooShort",
				fieldError(() -> service.change(5, "Password123!", "Yamada", "Yamada")), "too short is reported first");
		db.update(PreparedSql.of("update users set lastname = ? where id = ?", "yamada-taro", 5));
		assertEquals("newPassword=error.password.tooSimple",
				fieldError(() -> service.change(5, "Password123!", "YAMADA-TARO", "YAMADA-TARO")));
		assertEquals("newPasswordConfirmation=error.password.confirmation",
				fieldError(() -> service.change(5, "Password123!", "Another-Pass9", "Another-Pass8")));
	}

	@Test
	void settingsControlLengthAndCharacterClasses() {
		db.update(PreparedSql.of("insert into settings (name, `value`, updated_on) values (?, ?, ?), (?, ?, ?)",
				"password_min_length", "12", clock.now,
				"password_required_char_classes", "---\n- uppercase\n- digits\n- special_chars\n", clock.now));
		assertEquals(new PasswordService.Rules(12, List.of("uppercase", "digits", "special_chars")), service.rules());
		assertEquals("newPassword=error.password.tooShort",
				fieldError(() -> service.change(5, "Password123!", "Abcdef-12", "Abcdef-12")));
		assertEquals("newPassword=error.password.mustContain.uppercase",
				fieldError(() -> service.change(5, "Password123!", "abcdefgh-123", "abcdefgh-123")));
		assertEquals("newPassword=error.password.mustContain.special_chars",
				fieldError(() -> service.change(5, "Password123!", "Abcdefgh1234", "Abcdefgh1234")));
		service.change(5, "Password123!", "Abcdefgh-123", "Abcdefgh-123");
	}

	@Test
	void passwordMaxAgeForcesAChange() {
		UserAccount taro = new UserRepository(db).findById(5).orElseThrow();
		assertFalse(service.mustChange(taro), "no limit by default; passwd_changed_on is null");
		db.update(PreparedSql.of("insert into settings (name, `value`, updated_on) values (?, ?, ?)", "password_max_age", "30", clock.now));
		assertTrue(service.mustChange(taro), "never changed, with a limit");
		service.change(5, "Password123!", "Another-Pass9", "Another-Pass9");
		taro = new UserRepository(db).findById(5).orElseThrow();
		assertFalse(service.mustChange(taro));
		clock.advance(Duration.ofDays(31));
		assertTrue(service.mustChange(taro));
	}

	@Test
	void readOnlyModeRefusesTheChange() {
		db.update(PreparedSql.of("insert into schema_migrations (version) values (?)", "1-some_plugin"));
		open();
		assertThrows(ReadOnlyException.class, () -> service.change(5, "Password123!", "Another-Pass9", "Another-Pass9"));
	}
}
