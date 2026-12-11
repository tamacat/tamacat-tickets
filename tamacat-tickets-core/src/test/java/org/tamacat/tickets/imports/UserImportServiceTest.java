/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.imports;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/** The user import on H2 (T-504). */
class UserImportServiceTest {

	private PooledDatabase pdb;
	private Database db;
	private UserImportService service;
	private final Function<Map<String, String>, String> text = e -> String.join("\n", e.keySet().stream()
			.map(k -> k + " " + e.get(k)).toList());

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "import");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		Clock clock = Clock.fixed(Instant.parse("2026-12-12T10:00:00Z"), ZoneOffset.UTC);
		service = new UserImportService(db, new SettingsRepository(db), clock, false);
		sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type, mail_notification,"
				+ " must_change_passwd, twofa_required) values (10, 'bob', '', 'Bob', 'Smith', ?, 1, 'ja', 'User', '', ?, ?)", false, false, false);
		sql("insert into custom_fields (id, type, name, field_format, possible_values, is_required, is_for_all, is_filter, position,"
				+ " searchable, editable, visible, multiple) values (3, 'UserCustomField', 'Team', 'list', ?, false, true, false, 1, false,"
				+ " true, true, false)", "---\n- Red\n- Blue\n");
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private UserAccount user(String login) {
		return new UserRepository(db).findByLogin(login).orElseThrow();
	}

	private static byte[] csv(String s) {
		return s.getBytes(StandardCharsets.UTF_8);
	}

	private static ImportSettings settings(String... mapping) {
		ImportSettings s = new ImportSettings();
		for (int i = 0; i + 1 < mapping.length; i += 2) {
			s.mapping.put(mapping[i], mapping[i + 1]);
		}
		return s;
	}

	@Test
	void administratorsOnly() {
		assertFalse(UserImportService.authorized(user("bob")));
		assertThrows(ForbiddenException.class, () -> service.defaults(user("bob"), csv("a\n1\n")));
		assertTrue(UserImportService.authorized(user("admin")));
	}

	@Test
	void mappingByLabelsOfTheLanguage() {
		UserImportService.Mapping m = service.mapping(user("admin"),
				csv("ログインID,名,姓,メールアドレス,言語,システム管理者,認証方式,パスワード,ステータス,Team\nx,X,Y,x@example.com,ja,1,,secret123,active,Red\n"),
				settings(), "ja");
		assertEquals(Map.of("login", "0", "firstname", "1", "lastname", "2", "mail", "3", "language", "4", "admin", "5", "password", "7",
				"status", "8", "cf_3", "9"), Map.copyOf(m.settings().mapping)); // no authentication mode without LDAP
		assertFalse(m.authSources());
		assertEquals(1, m.total());
	}

	@Test
	void importsRowsAsTheForm() {
		UserAccount admin = user("admin");
		String file = "Login,First,Last,Mail,Lang,Admin,Password,Must,Status,Team\n"
				+ "carl,Carl,Doe,carl@example.com,JA,yes,secret123,1,locked,red\n" // the language and the list value case ignored
				+ "dave,Dave,Roe,dave@example.com,xx,no,,yes,nonsense,\n" // unknown language: the default; no password
				+ "BOB,Bob,Two,bob2@example.com,,,,,,\n" // the login is taken (case ignored)
				+ "eve,,Eve,eve@example.com,,,short,,,\n"; // no first name, a short password
		ImportSupport.Progress p = service.start(admin, csv(file), settings("login", "0", "firstname", "1", "lastname", "2", "mail", "3",
				"language", "4", "admin", "5", "password", "6", "must_change_passwd", "7", "status", "8", "cf_3", "9"), "en", text);
		assertTrue(p.finished());
		UserImportService.Result r = service.result(admin, p.id());
		assertEquals(List.of("carl", "dave"), r.saved().stream().map(UserImportService.SavedUser::login).toList());
		UserImportService.SavedUser carl = r.saved().get(0);
		assertTrue(carl.admin());
		assertEquals(3, carl.status());
		assertEquals("carl@example.com", carl.mail());
		assertEquals("ja", db.queryOne(PreparedSql.of("select language from users where id = ?", carl.id()), x -> x.getString(1)).orElseThrow());
		assertTrue(db.queryOne(PreparedSql.of("select must_change_passwd from users where id = ?", carl.id()), x -> x.getBoolean(1)).orElseThrow());
		assertFalse(db.queryOne(PreparedSql.of("select hashed_password from users where id = ?", carl.id()), x -> x.getString(1)).orElseThrow()
				.isEmpty());
		assertEquals("Red", db.queryOne(PreparedSql.of("select `value` from custom_values where customized_type = 'Principal'"
				+ " and customized_id = ? and custom_field_id = 3", carl.id()), x -> x.getString(1)).orElseThrow());
		UserImportService.SavedUser dave = r.saved().get(1);
		assertFalse(dave.admin()); // "no"
		assertEquals(1, dave.status());
		assertEquals("en", db.queryOne(PreparedSql.of("select language from users where id = ?", dave.id()), x -> x.getString(1)).orElseThrow());
		assertTrue(db.queryOne(PreparedSql.of("select must_change_passwd from users where id = ?", dave.id()), x -> x.getBoolean(1))
				.orElseThrow()); // "yes": the importing user's (en) general_text_yes
		Map<Integer, String> failed = new java.util.HashMap<>();
		r.failed().forEach(f -> failed.put(f.position(), f.message()));
		assertEquals(2, failed.size());
		assertTrue(failed.get(3).contains("login error.taken"), failed.get(3));
		assertTrue(failed.get(4).contains("firstname error.blank"), failed.get(4));
		assertTrue(failed.get(4).contains("password"), failed.get(4));
	}

	@Test
	void yesOfTheImportingUsersLanguage() {
		sql("update users set admin = ? where id = 10", true);
		UserAccount bob = user("bob"); // ja
		ImportSupport.Progress p = service.start(bob, csv("l,f,n,m,a\nfay,Fay,Lee,fay@example.com,はい\ngus,Gus,Lee,gus@example.com,yes\n"),
				settings("login", "0", "firstname", "1", "lastname", "2", "mail", "3", "admin", "4"), "en", text);
		UserImportService.Result r = service.result(bob, p.id());
		assertEquals(List.of(true, false), r.saved().stream().map(UserImportService.SavedUser::admin).toList());
		assertThrows(org.tamacat.tickets.common.NotFoundException.class, () -> service.result(user("admin"), p.id()));
	}
}
