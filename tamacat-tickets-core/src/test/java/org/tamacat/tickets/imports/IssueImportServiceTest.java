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

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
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
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/** The issue import on H2 (T-502). */
class IssueImportServiceTest {

	/** A clock that moves on with each reading (to interrupt a run). */
	private static final class TickingClock extends Clock {
		Instant now = Instant.parse("2026-12-11T10:00:00Z");
		long stepSeconds;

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
			Instant i = now;
			now = now.plusSeconds(stepSeconds);
			return i;
		}
	}

	private PooledDatabase pdb;
	private Database db;
	private TickingClock clock;
	private IssueImportService service;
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
		clock = new TickingClock();
		SettingsRepository settings = new SettingsRepository(db);
		service = new IssueImportService(db, settings, clock, new IssueEditService(db, settings, clock));
		sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type, mail_notification,"
				+ " must_change_passwd, twofa_required) values (10, 'bob', '', 'Bob', 'Smith', ?, 1, 'en', 'User', '', ?, ?),"
				+ " (11, 'nobody', '', 'No', 'Body', ?, 1, 'en', 'User', '', ?, ?)", false, false, false, false, false, false);
		sql("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members) values (1, 'P', 'p', ?, 1, 1, 2, ?)",
				false, false);
		sql("insert into enabled_modules (project_id, name) values (1, 'issue_tracking')");
		sql("insert into projects_trackers (project_id, tracker_id) values (1, 1), (1, 2)");
		sql("insert into members (id, user_id, project_id, created_on, mail_notification) values (1, 10, 1, ?, ?)", Instant.now(), false);
		sql("insert into member_roles (member_id, role_id) values (1, 4)"); // Developer: assignable
		sql("insert into custom_fields (id, type, name, field_format, possible_values, is_required, is_for_all, is_filter, position,"
				+ " searchable, editable, visible, multiple) values (1, 'IssueCustomField', 'Level', 'list', ?, false, true, false, 1, false,"
				+ " true, true, false)", "---\n- Alpha\n- Beta\n");
		sql("insert into custom_fields_trackers (custom_field_id, tracker_id) values (1, 1), (1, 2)");
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private UserAccount admin() {
		return new UserRepository(db).findByLogin("admin").orElseThrow();
	}

	private static byte[] csv(String s) {
		return s.getBytes(StandardCharsets.UTF_8);
	}

	private static ImportSettings settings(String... mapping) {
		ImportSettings s = new ImportSettings();
		s.dateFormat = "%m/%d/%Y";
		s.mapping.put("project_id", "1");
		for (int i = 0; i + 1 < mapping.length; i += 2) {
			s.mapping.put(mapping[i], mapping[i + 1]);
		}
		return s;
	}

	@Test
	void parsesAsRubyCsv() {
		List<List<String>> rows = CsvFile.parse("a,\"b,\"\"c\"\"\",\r\n\r\n,x\r\n", ",", "\"", "");
		assertEquals(List.of(Arrays.asList("a", "b,\"c\"", null), List.of(), Arrays.asList(null, "x")), rows);
		assertEquals(List.of(List.of("a", "b\nc")), CsvFile.parse("a;'b\nc'", ";", "'", ""));
		assertEquals("error.import.invalidCsv", assertThrows(ImportFileException.class, () -> CsvFile.parse("a,b\"c\n", ",", "\"", "")).key());
		assertEquals("Unclosed quoted field in line 1.",
				assertThrows(ImportFileException.class, () -> CsvFile.parse("\"a\n", ",", "\"", "")).value());
		assertThrows(ImportFileException.class, () -> CsvFile.parse("\"a\"b\n", ",", "\"", ""));
		// the byte order mark of UTF-8; CP932; bytes not valid in the encoding
		assertEquals("題名", CsvFile.decode(new byte[] { (byte) 0xef, (byte) 0xbb, (byte) 0xbf, (byte) 0xe9, (byte) 0xa1, (byte) 0x8c,
				(byte) 0xe5, (byte) 0x90, (byte) 0x8d }, "UTF-8"));
		assertEquals("題名", CsvFile.decode("題名".getBytes(Charset.forName("windows-31j")), "CP932"));
		assertEquals("error.import.invalidEncoding",
				assertThrows(ImportFileException.class, () -> CsvFile.decode("題名".getBytes(Charset.forName("windows-31j")), "UTF-8")).key());
		assertEquals(LocalDate.of(2026, 12, 1), IssueImportService.strptime("12/1/2026", "%m/%d/%Y"));
		assertNull(IssueImportService.strptime("2026-13-45", "%Y-%m-%d"));
	}

	@Test
	void guessesTheSettingsAndMapsColumnsByName() {
		UserAccount admin = admin();
		AccessControl access = AccessControl.forUser(db, admin);
		ImportSettings s = service.defaults(access, admin, csv("Subject;Tracker;Level\r\nx;Bug;Beta\r\n"), 1L);
		assertEquals(";", s.separator);
		assertEquals("\r\n", s.newline);
		assertEquals("UTF-8", s.encoding);
		assertEquals("%m/%d/%Y", s.dateFormat);
		assertEquals("1", s.mapping.get("project_id"));
		assertEquals("ISO-8859-1", service.defaults(access, admin, "été\n".getBytes(StandardCharsets.ISO_8859_1), null).encoding);

		IssueImportService.Mapping m = service.mapping(access, admin, csv("Subject;Tracker;Level\r\nx;Bug;Beta\r\n"), s, "en");
		assertEquals(1, m.total());
		assertEquals(List.of("Subject", "Tracker", "Level"), m.headers());
		assertEquals("0", s.mapping.get("subject"));
		assertEquals("1", s.mapping.get("tracker"));
		assertEquals("2", s.mapping.get("cf_1"));
		assertEquals(List.of("Bug", "Feature"), m.trackers().stream().map(o -> o.name()).toList());
		assertTrue(m.canCreateCategories());
		assertEquals("error.import.noData", assertThrows(ImportFileException.class,
				() -> service.mapping(access, admin, csv("Subject\n"), settings(), "en")).key());
	}

	@Test
	void importsRowsWithParentsRelationsAndErrors() {
		UserAccount admin = admin();
		AccessControl access = AccessControl.forUser(db, admin);
		String file = "subject,tracker,priority,assignee,start,private,parent,uid,follows,level,category,estimated\n"
				+ "Child,Bug,High,bob,12/01/2026,yes,p1,c1,,beta,NewCat,2.5\n"
				+ "Parent,feature,,Bob Smith,,,,p1,,,,\n"
				+ "Follower,Bug,,nobody,12/01/2026,,,f1,p1 2d,,,\n"
				+ "Bad,Bug,,,13/45/2026,,,b1,,,,\n"
				+ "NoTracker,Nope,,,,,,n1,,,,\n";
		ImportSettings s = settings("subject", "0", "tracker", "1", "priority", "2", "assigned_to", "3", "start_date", "4", "is_private", "5",
				"parent_issue_id", "6", "unique_id", "7", "relation_follows", "8", "cf_1", "9", "category", "10", "create_categories", "1",
				"estimated_hours", "11");
		MailEvents.begin();
		IssueImportService.Progress p = service.start(access, admin, csv(file), s, "en", text);
		assertTrue(MailEvents.end().isEmpty(), "no notifications");
		assertTrue(p.finished());
		assertEquals(5, p.total());

		IssueImportService.Result r = service.result(access, admin, p.id());
		assertEquals(List.of(1, 2, 3), r.saved().stream().map(x -> x.position()).toList());
		assertEquals(List.of(4, 5), r.failed().stream().map(x -> x.position()).toList());
		assertEquals("start_date error.notADate", r.failed().get(0).message());
		assertEquals("status error.blank\ntracker error.blank", r.failed().get(1).message());

		long child = r.saved().get(0).issueId();
		long parent = r.saved().get(1).issueId();
		long follower = r.saved().get(2).issueId();
		assertEquals(parent, one("select parent_id from issues where id = ?", child));
		assertEquals(3, one("select priority_id from issues where id = ?", child)); // High
		assertEquals(10, one("select assigned_to_id from issues where id = ?", child));
		assertEquals(1, one("select count(*) from issues where id = ? and is_private = ?", child, true));
		assertEquals(1, one("select count(*) from issues where id = ? and start_date = ?", child, LocalDate.of(2026, 12, 1)));
		assertEquals(1, one("select count(*) from custom_values where customized_id = ? and custom_field_id = 1 and `value` = 'Beta'", child));
		assertEquals(1, one("select count(*) from issue_categories c join issues i on i.category_id = c.id where i.id = ? and c.name = 'NewCat'",
				child));
		assertEquals(2, one("select tracker_id from issues where id = ?", parent)); // "feature"
		assertEquals(10, one("select assigned_to_id from issues where id = ?", parent)); // "Bob Smith"
		assertEquals(0, one("select count(*) from issues where id = ? and assigned_to_id is not null", follower)); // not assignable
		// "follows p1 2d": stored as Parent precedes Follower, delay 2; no journals on the relation
		assertEquals(2, one("select delay from issue_relations where issue_from_id = ? and issue_to_id = ? and relation_type = 'precedes'",
				parent, follower));
		assertEquals(0, one("select count(*) from journals j join journal_details d on d.journal_id = j.id where d.property = 'relation'"));
		// the child got its parent later, without a journal of its own
		assertEquals(0, one("select count(*) from journals where journalized_id = ?", child));
		assertEquals(5, one("select count(*) from import_items ii join imports i on i.id = ii.import_id where i.filename = ?", p.id()));
		assertEquals(1, one("select count(*) from import_items where unique_id = 'c1' and obj_id = ?", child));
		String yaml = db.queryOne(PreparedSql.of("select settings from imports where filename = ?", p.id()), x -> x.getString(1)).orElseThrow();
		assertTrue(yaml.startsWith("---\nseparator: \",\"\n"), yaml);
		assertTrue(yaml.contains("mapping:\n  project_id: '1'\n  subject: '0'\n"), yaml);
		assertEquals(1, one("select count(*) from imports where filename = ? and type = 'IssueImport' and finished = ? and total_items = 5",
				p.id(), true));
	}

	@Test
	void notifiesWhenAsked() {
		UserAccount admin = admin();
		ImportSettings s = settings("subject", "0", "tracker", "value:1");
		s.notifications = "1";
		MailEvents.begin();
		service.start(AccessControl.forUser(db, admin), admin, csv("subject\na\nb\n"), s, "en", text);
		assertEquals(2, MailEvents.end().stream().filter(e -> e instanceof MailEvents.IssueAdded).count());
	}

	@Test
	void runsAgainFromWhereItStopped() {
		UserAccount admin = admin();
		AccessControl access = AccessControl.forUser(db, admin);
		byte[] file = csv("subject\na\nb\nc\nd\n");
		clock.stepSeconds = 2; // each reading of the clock is 2 seconds later: the run stops after a few rows
		IssueImportService.Progress p = service.start(access, admin, file, settings("subject", "0", "tracker", "value:1"), "en", text);
		assertFalse(p.finished());
		assertTrue(p.current() < 4, String.valueOf(p.current()));
		assertEquals("error.import.otherFile", assertThrows(org.tamacat.tickets.common.ConflictException.class,
				() -> service.resume(access, admin, p.id(), csv("subject\nx\n"), "en", text)).messageKey());
		clock.stepSeconds = 0;
		IssueImportService.Progress q = service.resume(access, admin, p.id(), file, "en", text);
		assertTrue(q.finished());
		assertEquals(List.of("a", "b", "c", "d"), db.queryList(PreparedSql.of("select subject from issues order by id"), x -> x.getString(1)));
		assertEquals(4, one("select count(*) from import_items"));
	}

	@Test
	void needsImportIssues() {
		UserAccount bob = new UserRepository(db).findByLogin("bob").orElseThrow();
		AccessControl access = AccessControl.forUser(db, bob);
		assertFalse(IssueImportService.authorized(access));
		assertThrows(ForbiddenException.class, () -> service.start(access, bob, csv("subject\na\n"), settings("subject", "0"), "en", text));
		// another user's import is not found
		UserAccount admin = admin();
		IssueImportService.Progress p = service.start(AccessControl.forUser(db, admin), admin, csv("subject\na\n"),
				settings("subject", "0", "tracker", "value:1"), "en", text);
		sql("update roles set permissions = ? where id = 4", "---\n- :view_issues\n- :add_issues\n- :import_issues\n");
		AccessControl bobAccess = AccessControl.forUser(db, bob);
		assertTrue(IssueImportService.authorized(bobAccess));
		assertThrows(org.tamacat.tickets.common.NotFoundException.class, () -> service.result(bobAccess, bob, p.id()));
	}
}
