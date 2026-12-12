/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.gantt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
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
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.AccountService;
import org.tamacat.tickets.user.UserRepository;

/** The Gantt chart on H2 (T-606). */
class GanttServiceTest {

	private static final LocalDate TODAY = LocalDate.of(2026, 12, 12);

	private PooledDatabase pdb;
	private Database db;
	private SettingsRepository settings;
	private GanttService service;

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "gantt");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		settings = new SettingsRepository(db);
		service = new GanttService(db, settings, Clock.systemUTC());
		// a public project, its subproject and a private project
		sql("insert into projects (id, name, identifier, is_public, status, lft, rgt, parent_id, inherit_members) values"
				+ " (1, 'P', 'p', ?, 1, 1, 4, null, ?), (2, 'Sub', 'sub', ?, 1, 2, 3, 1, ?), (3, 'Q', 'q', ?, 1, 5, 6, null, ?)",
				true, false, true, false, false, false);
		for (int p = 1; p <= 3; p++) {
			sql("insert into enabled_modules (project_id, name) values (?, 'issue_tracking'), (?, 'gantt')", p, p);
			sql("insert into projects_trackers (project_id, tracker_id) values (?, 1)", p);
		}
		Instant now = Instant.now();
		sql("insert into versions (id, project_id, name, effective_date, status, sharing, created_on, updated_on) values"
				+ " (1, 1, 'v1', ?, 'open', 'none', ?, ?)", LocalDate.of(2026, 12, 20), now, now);
		// id, project, start, due, done, version, parent, root, lft, rgt
		Object[][] issues = { { 1, 1, "2026-11-20", "2026-12-05", 30, null, null, 1, 1, 2 },
				{ 2, 1, "2026-12-01", "2026-12-31", 0, null, null, 2, 1, 4 }, { 3, 1, "2026-11-25", "2026-12-10", 0, null, 2, 2, 2, 3 },
				{ 4, 1, "2026-12-10", null, 0, 1, null, 4, 1, 2 }, { 5, 2, "2026-12-01", "2026-12-03", 0, null, null, 5, 1, 2 },
				{ 6, 3, "2026-12-01", "2026-12-03", 0, null, null, 6, 1, 2 }, { 7, 1, null, null, 0, null, null, 7, 1, 2 } };
		for (Object[] i : issues) {
			sql("insert into issues (id, tracker_id, project_id, subject, status_id, priority_id, author_id, start_date, due_date,"
					+ " created_on, updated_on, lock_version, done_ratio, fixed_version_id, parent_id, root_id, lft, rgt, is_private)"
					+ " values (?, 1, ?, ?, 1, 2, 1, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?)", i[0], i[1], "Issue " + i[0], date(i[2]), date(i[3]),
					now, now, i[4], id(i[5]), id(i[6]), i[7], i[8], i[9], false);
		}
		sql("insert into issue_relations (issue_from_id, issue_to_id, relation_type) values (1, 4, 'precedes'), (1, 2, 'relates'),"
				+ " (1, 6, 'blocks')");
	}

	private static Object date(Object s) {
		return s == null ? BindValue.ofNull(java.sql.Types.DATE) : LocalDate.parse((String) s);
	}

	private static Object id(Object v) {
		return v == null ? BindValue.ofNull(java.sql.Types.BIGINT) : v;
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private static QueryContext ctx() {
		return new QueryContext(null, List.of(), ZoneOffset.UTC, TODAY, 7);
	}

	@Test
	void windowFromTheParametersThenThePreferences() {
		// this month, 6 months, zoom 2
		GanttService.Window w = service.window(null, null, null, null, null, TODAY);
		assertEquals(new GanttService.Window(2026, 12, 6, 2, LocalDate.of(2026, 12, 1), LocalDate.of(2027, 5, 31)), w);
		// a year without a valid month starts in January; zoom 1..4 and months up to gantt_months_limit
		w = service.window("2027", "13", "5", "25", null, TODAY);
		assertEquals(new GanttService.Window(2027, 1, 6, 2, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 6, 30)), w);
		w = service.window("2026", "11", "4", "24", null, TODAY);
		assertEquals(LocalDate.of(2028, 10, 31), w.dateTo());
		assertEquals(16, w.dayWidth());
		// a signed-in user's zoom and months are kept, and used without parameters
		long admin = new UserRepository(db).findByLogin("admin").orElseThrow().id();
		service.window(null, null, "3", "4", admin, TODAY);
		Map<Object, Object> prefs = new AccountService(db, settings, Clock.systemUTC()).preferenceOthers(admin);
		assertTrue(prefs.toString().contains("gantt_zoom=3"), prefs.toString());
		w = service.window(null, null, null, null, admin, TODAY);
		assertEquals(3, w.zoom());
		assertEquals(4, w.months());
	}

	@Test
	void coordinatesInPixels() {
		GanttService.Window w = service.window("2026", "11", "2", "3", null, TODAY);
		// 2026-11-20 .. 12-05 at 30%: the progress date 11-24.8; late to the due date (it has passed)
		assertEquals(new GanttService.Coords(76, 140, 76, 140, 95, 140),
				GanttService.coordinates(w, LocalDate.of(2026, 11, 20), LocalDate.of(2026, 12, 5), 30.0, TODAY));
		// starting before the window, ending after it: no markers; late until today
		assertEquals(new GanttService.Coords(null, null, 0, 368, null, 168),
				GanttService.coordinates(w, LocalDate.of(2026, 10, 1), LocalDate.of(2027, 3, 1), 20.0, TODAY));
		// outside the window, or without a start date
		assertEquals(new GanttService.Coords(null, null, null, null, null, null),
				GanttService.coordinates(w, LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 2), 0.0, TODAY));
		assertEquals(new GanttService.Coords(null, null, null, null, null, null),
				GanttService.coordinates(w, null, LocalDate.of(2026, 12, 2), 0.0, TODAY));
		// behind_schedule?: the done ratio's date has come
		assertTrue(GanttService.behindSchedule(LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 10), 100, TODAY));
		assertFalse(GanttService.behindSchedule(LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 20), 50, TODAY));
	}

	@Test
	void rowsAsATree() {
		GanttService.Window w = service.window("2026", "11", "2", "3", null, TODAY);
		IssueQuery q = new IssueQuery(1L, IssueQuery.DEFAULT_FILTERS, List.of(), 1, 1);
		GanttService.Chart chart = service.chart(q, AccessControl.anonymous(db), ctx(), w, 1L);
		// the project, its issues without a version (sorted by start dates, children under parents), the
		// version and its issues, then the subproject
		assertEquals(List.of("project 1 0", "issue 7 1", "issue 1 1", "issue 2 1", "issue 3 2", "version 1 1", "issue 4 2", "project 2 1",
				"issue 5 2"), chart.rows().stream().map(r -> r.kind() + " " + r.id() + " " + r.level()).toList());
		assertFalse(chart.truncated());
		GanttService.Row issue1 = chart.rows().get(2);
		assertEquals(Map.of("precedes", List.of(4L)), issue1.relations());
		assertEquals("New 30%", issue1.label());
		assertTrue(issue1.classes().contains("overdue"));
		// no due date: no line; the version's date stands in for a due date
		assertEquals(null, chart.rows().get(1).label());
		assertEquals(LocalDate.of(2026, 12, 20).toEpochDay() - LocalDate.of(2026, 11, 1).toEpochDay() + 1,
				chart.rows().get(6).coords().end() / 4);
		assertTrue(chart.rows().get(3).hasChildren());
		assertEquals("v1 0%", chart.rows().get(5).label());
		assertEquals("P - v1", chart.rows().get(5).name());

		// gantt_items_limit
		sql("insert into settings (name, `value`) values ('gantt_items_limit', '3')");
		chart = new GanttService(db, new SettingsRepository(db), Clock.systemUTC()).chart(q, AccessControl.anonymous(db), ctx(), w, 1L);
		assertEquals(3, chart.rows().size());
		assertTrue(chart.truncated());
	}
}
