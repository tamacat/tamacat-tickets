/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.authsource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.admin.AuthSourceAdmin;
import org.tamacat.tickets.admin.UserAdmin;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.RedmineCiphering;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.LockoutStore;
import org.tamacat.tickets.user.LoginPolicy;
import org.tamacat.tickets.user.LoginService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * The LDAP sources of the administration and the sign-in with them (T-404). The sign-in tests run
 * against the directory of {@code TTKT_TEST_LDAP} (see {@link LdapClientTest}).
 */
class AuthSourceAdminTest {

	private static final String KEY = "test-cipher-key";

	private static final java.time.Instant NOW = java.time.Instant.parse("2026-12-11T01:02:03Z");
	private final java.time.Clock clock = java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC);
	private RedmineDatabase redmine;
	private Database db;
	private AuthSourceRepository repo;
	private AuthSourceAdmin admin;

	@BeforeEach
	void setUp() {
		AppConfig config = new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "db.user", "sa"));
		try (PooledDatabase p = DatabaseFactory.create(config, "db", "init")) {
			new DatabaseInitializer(p.database()).initialize("en", "Admin-Pass1");
		}
		redmine = RedmineDatabase.open(config);
		db = redmine.database();
		repo = new AuthSourceRepository(db, KEY);
		admin = new AuthSourceAdmin(db, repo);
	}

	@AfterEach
	void tearDown() {
		redmine.close();
	}

	private static Map<String, Object> params(String host, int port, String account, String password, boolean onthefly) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("name", "Directory");
		m.put("host", host);
		m.put("port", String.valueOf(port));
		m.put("ldap_mode", "ldap");
		m.put("account", account);
		if (password != null) {
			m.put("account_password", password);
		}
		m.put("base_dn", "ou=people,dc=example,dc=org");
		m.put("attr_login", " uid ");
		m.put("attr_firstname", "givenName");
		m.put("attr_lastname", "sn");
		m.put("attr_mail", "mail");
		m.put("onthefly_register", onthefly ? "1" : "0");
		m.put("timeout", "5");
		return m;
	}

	private String storedPassword(long id) {
		return db.queryOne(PreparedSql.of("select account_password from auth_sources where id = ?", id), r -> r.getString(1)).orElseThrow();
	}

	@Test
	void validatesAsRedmine() {
		Map<String, Object> p = new HashMap<>();
		p.put("name", "");
		p.put("host", "");
		p.put("port", "x");
		p.put("attr_login", "");
		p.put("attr_mail", "a".repeat(31));
		p.put("timeout", "1.5");
		p.put("filter", "(uid=a");
		Map<String, String> e = assertThrows(ValidationException.class, () -> admin.create(p)).fieldErrors();
		assertEquals("error.blank", e.get("name"));
		assertEquals("error.blank", e.get("host"));
		assertEquals("error.notANumber", e.get("port"));
		assertEquals("error.blank", e.get("attr_login"));
		assertEquals("error.tooLong", e.get("attr_mail"));
		assertEquals("error.notANumber", e.get("timeout"));
		assertEquals("error.invalid", e.get("filter"));

		admin.create(params("ldap.example.org", 389, "cn=reader", "secret", false));
		assertEquals("error.taken", assertThrows(ValidationException.class,
				() -> admin.create(params("ldap.example.org", 389, null, null, false))).fieldErrors().get("name"));
		Map<String, Object> other = params("ldap.example.org", 389, null, null, false);
		other.put("name", "directory"); // case sensitive, as Redmine's validates_uniqueness_of
		admin.create(other);
	}

	@Test
	void thePasswordIsCipheredAndKeptWhenNotGiven() {
		long id = admin.create(params("ldap.example.org", 636, "cn=reader", "secret", true));
		assertTrue(RedmineCiphering.isCiphered(storedPassword(id)));
		AuthSource a = admin.find(id);
		assertEquals("secret", a.accountPassword());
		assertEquals("uid", a.attrLogin(), "attributes are stripped");
		assertEquals("ldap", a.ldapMode());

		Map<String, Object> p = params("ldap2.example.org", 636, "cn=reader", null, true);
		p.put("ldap_mode", "ldaps_verify_peer");
		admin.update(id, p);
		a = admin.find(id);
		assertEquals("secret", a.accountPassword(), "not given: kept");
		assertEquals("ldap2.example.org", a.host());
		assertEquals("ldaps_verify_peer", a.ldapMode());
		assertTrue(a.tls() && a.verifyPeer());

		p.put("account_password", "");
		admin.update(id, p);
		assertEquals("", storedPassword(id), "cleared");
	}

	@Test
	void aSourceInUseCannotBeDeleted() {
		long id = admin.create(params("ldap.example.org", 389, null, null, false));
		db.update(PreparedSql.of("update users set auth_source_id = ? where login = 'admin'", id));
		assertEquals("error.authSource.inUse", assertThrows(ConflictException.class, () -> admin.delete(id)).getMessage());
		db.update(PreparedSql.of("update users set auth_source_id = null where login = 'admin'"));
		admin.delete(id);
		assertTrue(repo.find(id).isEmpty());
	}

	// ---- sign-in, against a directory ----

	private LoginService login(boolean onthefly) {
		String hp = System.getenv("TTKT_TEST_LDAP");
		assumeTrue(hp != null && !hp.isBlank(), "TTKT_TEST_LDAP not set");
		String host = hp.substring(0, hp.lastIndexOf(':'));
		int port = Integer.parseInt(hp.substring(hp.lastIndexOf(':') + 1));
		admin.create(params(host, port, "cn=reader,dc=example,dc=org", "Reader-Pass1", onthefly));
		SettingsRepository settings = new SettingsRepository(db);
		UserAdmin users = new UserAdmin(db, settings, clock);
		LdapAuthentication ldap = new LdapAuthentication(repo, a -> users.createFromAuthSource(a.login(), a.authSourceId(),
				Map.of("firstname", a.firstname() == null ? "" : a.firstname(), "lastname", a.lastname() == null ? "" : a.lastname(),
						"mail", a.mail() == null ? "" : a.mail()), new LinkedHashMap<>(), null));
		return new LoginService(new UserRepository(db), new LockoutStore.Memory(), LoginPolicy.DEFAULT, clock, true, null, ldap);
	}

	@Test
	void ontheflyRegistration() {
		LoginService s = login(true);
		UserAccount u = assertInstanceOf(LoginService.Result.Success.class, s.authenticate("lduser1", "Ldap-Pass1", "192.0.2.1")).user();
		assertEquals("lduser1", u.login());
		assertEquals(UserAccount.STATUS_ACTIVE, u.status());
		assertFalse(u.changePasswordAllowed());
		assertEquals("lduser1@example.org", db.queryOne(PreparedSql.of("select address from email_addresses where user_id = ?", u.id()),
				r -> r.getString(1)).orElseThrow());
		assertEquals(NOW, db.queryOne(PreparedSql.of("select last_login_on from users where id = ?", u.id()),
				r -> r.getInstant("last_login_on")).orElseThrow());
		assertNull(db.queryOne(PreparedSql.of("select hashed_password from users where id = ?", u.id()), r -> r.getString(1))
				.filter(h -> !h.isEmpty()).orElse(null), "no password of its own");
		// then signs in with the directory's password
		assertInstanceOf(LoginService.Result.Success.class, s.authenticate("LDUSER1", "Ldap-Pass1", "192.0.2.1"));
		assertEquals("error.login.invalid", assertInstanceOf(LoginService.Result.Failure.class,
				s.authenticate("lduser1", "wrong", "192.0.2.1")).messageKey());
		// unknown in the directory too
		assertInstanceOf(LoginService.Result.Failure.class, s.authenticate("nobody", "Ldap-Pass1", "192.0.2.1"));
	}

	@Test
	void withoutAMailTheRegistrationFormIsShown() {
		LoginService s = login(true);
		LoginService.Result.RegistrationRequired r = assertInstanceOf(LoginService.Result.RegistrationRequired.class,
				s.authenticate("lduser2", "Ldap-Pass2", "192.0.2.1"));
		assertEquals("lduser2", r.attributes().login());
		assertTrue(r.errors().containsKey("mail") || r.errors().containsKey("email_address.address"), r.errors().toString());
		assertTrue(new UserRepository(db).findByLogin("lduser2").isEmpty());
		// a wrong password does not lead to the form
		assertInstanceOf(LoginService.Result.Failure.class, s.authenticate("lduser2", "wrong", "192.0.2.1"));
	}

	@Test
	void withoutOntheflyRegistrationOnlyExistingUsers() {
		LoginService s = login(false);
		assertInstanceOf(LoginService.Result.Failure.class, s.authenticate("lduser1", "Ldap-Pass1", "192.0.2.1"));
		long id = repo.list().get(0).id();
		LoginServiceTestUsers.insert(db, 20, "yamada", id);
		assertInstanceOf(LoginService.Result.Success.class, s.authenticate("yamada", "Ldap-Pass3", "192.0.2.1"));
		assertInstanceOf(LoginService.Result.Failure.class, s.authenticate("yamada", "Password123!", "192.0.2.1"),
				"the hashed_password column is not used");
	}
}
