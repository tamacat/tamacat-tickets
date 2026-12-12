/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.calendar;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.issue.query.IssueQuery;
import org.tamacat.tickets.issue.query.IssueQuery.Filter;
import org.tamacat.tickets.issue.query.IssueQueryService;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserRepository;

/** The calendar on H2 (T-605). */
class CalendarServiceTest {

	private static final LocalDate TODAY = LocalDate.of(2026, 12, 12);

	private PooledDatabase pdb;
	private Database db;
	private SettingsRepository settings;
	private CalendarService service;

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "calendar");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		settings = new SettingsRepository(db);
		service = new CalendarService(db, settings);
		// a public project, its subproject and a private project
		sql("insert into projects (id, name, identifier, is_public, status, lft, rgt, parent_id, inherit_members) values"
				+ " (1, 'P', 'p', ?, 1, 1, 4, null, ?), (2, 'Sub', 'sub', ?, 1, 2, 3, 1, ?), (3, 'Q', 'q', ?, 1, 5, 6, null, ?)",
				true, false, true, false, false, false);
		for (int p = 1; p <= 3; p++) {
			sql("insert into enabled_modules (project_id, name) values (?, 'issue_tracking'), (?, 'calendar')", p, p);
			sql("insert into projects_trackers (project_id, tracker_id) values (?, 1)", p);
		}
		// id, project, status, start, due
		Object[][] issues = { { 1, 1, 1, "2026-11-30", "2026-12-05" }, { 2, 1, 1, null, "2026-12-31" }, { 3, 1, 5, "2026-12-01", null },
				{ 4, 1, 1, "2026-10-01", "2027-01-31" }, { 5, 2, 1, "2027-01-02", null }, { 6, 3, 1, "2026-12-10", null },
				{ 7, 1, 1, "2027-01-04", null } };
		for (Object[] i : issues) {
			sql("insert into issues (id, tracker_id, project_id, subject, status_id, priority_id, author_id, start_date, due_date,"
					+ " created_on, updated_on, lock_version, done_ratio, root_id, lft, rgt, is_private)"
					+ " values (?, 1, ?, ?, ?, 2, 1, ?, ?, ?, ?, 0, 0, ?, 1, 2, ?)", i[0], i[1], "Issue " + i[0], i[2],
					date(i[3]), date(i[4]), Instant.now(), Instant.now(), i[0], false);
		}
		Instant now = Instant.now();
		sql("insert into versions (id, project_id, name, effective_date, status, sharing, created_on, updated_on) values"
				+ " (1, 1, 'v1', ?, 'open', 'none', ?, ?), (2, 2, 'sub v', ?, 'open', 'none', ?, ?), (3, 3, 'private v', ?, 'open', 'none', ?, ?),"
				+ " (4, 1, 'later', ?, 'open', 'none', ?, ?)",
				LocalDate.of(2026, 12, 20), now, now, LocalDate.of(2026, 12, 21), now, now, LocalDate.of(2026, 12, 22), now, now,
				LocalDate.of(2027, 2, 1), now, now);
	}

	private static Object date(Object s) {
		return s == null ? BindValue.ofNull(java.sql.Types.DATE) : LocalDate.parse((String) s);
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private AccessControl anonymous() {
		return AccessControl.anonymous(db);
	}

	private AccessControl admin() {
		return AccessControl.forUser(db, new UserRepository(db).findByLogin("admin").orElseThrow());
	}

	private static QueryContext ctx() {
		return new QueryContext(null, List.of(), ZoneOffset.UTC, TODAY, 7);
	}

	@Test
	void monthFromSundayToSaturday() {
		CalendarService.Month m = service.month(null, null, TODAY);
		assertEquals(new CalendarService.Month(2026, 12, LocalDate.of(2026, 11, 29), LocalDate.of(2027, 1, 2), 7), m);
		// year > 1900 and month 1..12, else today's; the month alone is ignored
		assertEquals(2, service.month("2027", "2", TODAY).month());
		assertEquals(12, service.month("2027", "13", TODAY).month());
		assertEquals(2027, service.month("2027x", "3abc", TODAY).year());
		assertEquals(3, service.month("2027x", "3abc", TODAY).month());
		assertEquals(2026, service.month("1900", "3", TODAY).year());
		assertEquals(12, service.month(null, "3", TODAY).month());
		// start_of_week: only 1, 6 and 7 count
		sql("insert into settings (name, `value`) values ('start_of_week', '1')");
		assertEquals(new CalendarService.Month(2026, 12, LocalDate.of(2026, 11, 30), LocalDate.of(2027, 1, 3), 1),
				new CalendarService(db, new SettingsRepository(db)).month(null, null, TODAY));
		sql("update settings set `value` = '3' where name = 'start_of_week'");
		assertEquals(7, new CalendarService(db, new SettingsRepository(db)).firstWday());
	}

	@Test
	void issuesAndVersionsOfTheMonth() {
		CalendarService.Month m = service.month(null, null, TODAY);
		// the open issues starting or due in 2026-11-29 .. 2027-01-02, newest first; subprojects included
		IssueQuery inP = new IssueQuery(1L, IssueQuery.DEFAULT_FILTERS, List.of(), 1, 1);
		assertEquals(List.of(5L, 2L, 1L), service.issues(inP, anonymous(), ctx(), m).stream().map(IssueQueryService.Row::id).toList());
		IssueQuery all = new IssueQuery(1L, List.of(new Filter("status_id", "*", List.of(""))), List.of(), 1, 1);
		assertEquals(List.of(5L, 3L, 2L, 1L), service.issues(all, anonymous(), ctx(), m).stream().map(IssueQueryService.Row::id).toList());
		// the visible versions of the query's projects dated in the month
		assertEquals(List.of("v1", "sub v"), service.versions(inP, anonymous(), m).stream().map(CalendarService.Version::name).toList());
		IssueQuery mainOnly = new IssueQuery(1L, List.of(new Filter("subproject_id", "!*", List.of(""))), List.of(), 1, 1);
		assertEquals(List.of("v1"), service.versions(mainOnly, anonymous(), m).stream().map(CalendarService.Version::name).toList());
		// all projects: the private project's only for those who see it
		IssueQuery global = new IssueQuery(null, IssueQuery.DEFAULT_FILTERS, List.of(), 1, 1);
		assertEquals(List.of("v1", "sub v"), service.versions(global, anonymous(), m).stream().map(CalendarService.Version::name).toList());
		assertEquals(List.of("v1", "sub v", "private v"), service.versions(global, admin(), m).stream().map(CalendarService.Version::name).toList());
		assertEquals(List.of(6L, 5L, 2L, 1L), service.issues(global, admin(), ctx(), m).stream().map(IssueQueryService.Row::id).toList());
	}
}
