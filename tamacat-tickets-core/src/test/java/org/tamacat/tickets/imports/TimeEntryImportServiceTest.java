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
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/** The time entry import on H2 (T-503). */
class TimeEntryImportServiceTest {

	private PooledDatabase pdb;
	private Database db;
	private TimeEntryImportService service;
	private final Function<Map<String, String>, String> text = e -> String.join("\n", e.keySet().stream().sorted()
			.map(k -> k + " " + e.get(k)).toList());

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	private long one(String s, Object... args) {
		return db.queryOne(PreparedSql.of(s, args), r -> r.getLong(1)).orElseThrow();
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "import");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		Clock clock = Clock.fixed(Instant.parse("2026-12-11T10:00:00Z"), ZoneOffset.UTC);
		service = new TimeEntryImportService(db, new SettingsRepository(db), clock);
		sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type, mail_notification,"
				+ " must_change_passwd, twofa_required) values (10, 'bob', '', 'Bob', 'Smith', ?, 1, 'en', 'User', '', ?, ?),"
				+ " (11, 'nobody', '', 'No', 'Body', ?, 1, 'en', 'User', '', ?, ?)", false, false, false, false, false, false);
		sql("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members) values (1, 'P', 'p', ?, 1, 1, 2, ?)",
				false, false);
		sql("insert into enabled_modules (project_id, name) values (1, 'issue_tracking'), (1, 'time_tracking')");
		sql("insert into projects_trackers (project_id, tracker_id) values (1, 1)");
		sql("insert into members (id, user_id, project_id, created_on, mail_notification) values (1, 10, 1, ?, ?)", Instant.now(), false);
		sql("insert into member_roles (member_id, role_id) values (1, 4)"); // Developer: log_time
		sql("insert into issues (id, tracker_id, project_id, subject, status_id, priority_id, author_id, lock_version, done_ratio, root_id,"
				+ " lft, rgt, is_private, created_on, updated_on) values (5, 1, 1, 'Five', 1, 2, 1, 0, 0, 5, 1, 2, ?, ?, ?)", false, Instant.now(),
				Instant.now());
		sql("insert into custom_fields (id, type, name, field_format, possible_values, is_required, is_for_all, is_filter, position,"
				+ " searchable, editable, visible, multiple) values (3, 'TimeEntryCustomField', 'Kind', 'list', ?, false, true, false, 1, false,"
				+ " true, true, false)", "---\n- Meeting\n- Work\n");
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
		s.dateFormat = "%Y-%m-%d";
		s.mapping.put("project_id", "1");
		for (int i = 0; i + 1 < mapping.length; i += 2) {
			s.mapping.put(mapping[i], mapping[i + 1]);
		}
		return s;
	}

	@Test
	void authorizedWithImportAndLogTime() {
		UserAccount bob = user("bob");
		assertFalse(TimeEntryImportService.authorized(AccessControl.forUser(db, bob))); // Developer: log_time only
		assertThrows(ForbiddenException.class, () -> service.defaults(AccessControl.forUser(db, bob), bob, csv("a\n1\n"), null));
		sql("update roles set permissions = CONCAT(permissions, ?) where id = 4", "- :import_time_entries\n");
		assertTrue(TimeEntryImportService.authorized(AccessControl.forUser(db, bob)));
		UserAccount nobody = user("nobody");
		assertFalse(TimeEntryImportService.authorized(AccessControl.forUser(db, nobody)));
		assertTrue(TimeEntryImportService.authorized(AccessControl.forUser(db, user("admin"))));
	}

	@Test
	void mappingByLabelsOfTheLanguage() {
		UserAccount admin = user("admin");
		AccessControl access = AccessControl.forUser(db, admin);
		ImportSettings s = settings();
		s.mapping.remove("project_id");
		TimeEntryImportService.Mapping m = service.mapping(access, admin, csv("日付,作業分類,時間,ユーザー,チケット,コメント,Kind\n2026-12-01,設計,1,bob,5,x,Work\n"),
				s, "ja");
		assertEquals(Map.of("spent_on", "0", "activity", "1", "hours", "2", "user", "3", "issue_id", "4", "comments", "5", "cf_3", "6"),
				Map.copyOf(m.settings().mapping));
		assertEquals(1L, m.projectId());
		assertEquals(List.of("8", "9"), m.activities().stream().map(o -> o.id()).toList());
		assertTrue(m.otherUsers());
		assertEquals(List.of("10", "1"), m.users().stream().map(o -> o.id()).toList()); // the members who may log time, then the user
		assertEquals(1, m.total());
	}

	@Test
	void importsRowsAsTheForm() {
		UserAccount admin = user("admin");
		AccessControl access = AccessControl.forUser(db, admin);
		String file = "Date,Activity,Hours,User,Issue,Comment,Kind\n"
				+ "2026-12-01,design,1:30,bob,5,first,Work\n" // the issue's project, the user by login, the hours as text
				+ "2026-12-02,Development,2,,,second,meeting\n" // no user: blank
				+ "2026-12-03,Testing,1,bob,,third,\n" // no such activity
				+ "12/04/2026,Design,x,nobody,,fourth,\n" // not a date, not hours, not a member
				+ "2026-12-05,Design,0.5,Bob Smith,99,fifth,\n"; // no such issue
		ImportSupport.Progress p = service.start(access, admin, csv(file), settings("spent_on", "0", "activity", "1", "hours", "2", "user", "3",
				"issue_id", "4", "comments", "5", "cf_3", "6"), "en", text);
		assertTrue(p.finished());
		assertEquals(5, p.total());
		TimeEntryImportService.Result r = service.result(access, admin, p.id());
		assertEquals(1, r.saved().size());
		TimeEntryImportService.SavedEntry e = r.saved().get(0);
		assertEquals(10L, e.userId());
		assertEquals(5L, e.issueId());
		assertEquals("2026-12-01", e.spentOn());
		assertEquals(1.5, e.hours());
		assertEquals("Work", db.queryOne(PreparedSql.of("select `value` from custom_values where customized_type = 'TimeEntry' and customized_id = ?"
				+ " and custom_field_id = 3", e.id()), x -> x.getString(1)).orElseThrow());
		assertEquals(1L, one("select author_id from time_entries where id = ?", e.id()));
		Map<Integer, String> failed = new java.util.HashMap<>();
		r.failed().forEach(f -> failed.put(f.position(), f.message()));
		assertEquals("user_id error.blank", failed.get(2));
		assertEquals("activity_id error.blank", failed.get(3));
		assertEquals("hours error.invalid\nspent_on error.notADate\nuser_id error.blank", failed.get(4));
		assertEquals("issue_id error.invalid\nproject_id error.blank\nproject_id#2 error.invalid\nuser_id error.invalid", failed.get(5));
		assertEquals("TimeEntryImport", db.queryOne(PreparedSql.of("select type from imports where filename = ?", p.id()), x -> x.getString(1))
				.orElseThrow());
	}

	@Test
	void ownTimeWithoutLogTimeForOthers() {
		sql("update roles set permissions = CONCAT(permissions, ?) where id = 4", "- :import_time_entries\n");
		UserAccount bob = user("bob");
		AccessControl access = AccessControl.forUser(db, bob);
		TimeEntryImportService.Mapping m = service.mapping(access, bob, csv("Date,Hours,User\n2026-12-01,1,admin\n"), settings(), "en");
		assertFalse(m.otherUsers());
		assertTrue(m.users().isEmpty());
		ImportSupport.Progress p = service.start(access, bob, csv("Date,Hours,User\n2026-12-01,1,admin\n"),
				settings("spent_on", "0", "hours", "1", "user", "2", "activity", "value:9"), "en", text);
		TimeEntryImportService.Result r = service.result(access, bob, p.id());
		assertEquals(List.of(), r.failed());
		assertEquals(10L, r.saved().get(0).userId()); // the column is not read
		assertEquals("Development", r.saved().get(0).activity());
		// another user's import is not found; an issue import is not a time entry import
		UserAccount admin = user("admin");
		assertThrows(org.tamacat.tickets.common.NotFoundException.class, () -> service.result(AccessControl.forUser(db, admin), admin, p.id()));
		assertEquals("TimeEntryImport", new ImportSupport(db, new SettingsRepository(db), Clock.systemUTC()).type(bob, p.id()).orElseThrow());
		assertNull(new ImportSupport(db, new SettingsRepository(db), Clock.systemUTC()).type(admin, p.id()).orElse(null));
	}
}
