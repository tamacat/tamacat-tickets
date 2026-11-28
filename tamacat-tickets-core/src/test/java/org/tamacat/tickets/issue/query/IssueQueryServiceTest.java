/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
import org.tamacat.tickets.issue.query.IssueQuery.Filter;
import org.tamacat.tickets.issue.query.IssueQuery.Sort;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserRepository;

/** The issue query on H2 (compared with Redmine in IssueQueryCompatTest and SavedQueryCompatTest). */
class IssueQueryServiceTest {

	private static final LocalDate TODAY = LocalDate.of(2026, 11, 25); // a Wednesday

	private PooledDatabase pdb;
	private Database db;
	private SettingsRepository settings;
	private IssueQueryService service;

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "query");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		settings = new SettingsRepository(db);
		service = new IssueQueryService(db, settings);
		sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type, mail_notification,"
				+ " must_change_passwd, twofa_required) values (10, 'bob', '', 'Bob', 'B', ?, 1, '', 'User', '', ?, ?)", false, false, false);
		sql("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members) values (1, 'P', 'p', ?, 1, 1, 2, ?)",
				true, false);
		sql("insert into enabled_modules (project_id, name) values (1, 'issue_tracking')");
		sql("insert into projects_trackers (project_id, tracker_id) values (1, 1), (1, 2)");
		// id, tracker, status, subject, assigned_to, due_date, created_on
		Object[][] issues = {
				{ 1, 1, 1, "Login fails with 100% CPU", 10, TODAY, "2026-11-25T03:00:00Z" },
				{ 2, 2, 1, "Add login history", null, TODAY.plusDays(3), "2026-11-20T03:00:00Z" },
				{ 3, 1, 5, "Crash on export", 10, null, "2026-10-01T03:00:00Z" },
				{ 4, 2, 2, "Export to CSV", 1, TODAY.minusDays(1), "2026-11-24T23:30:00Z" } };
		for (Object[] i : issues) {
			sql("insert into issues (id, tracker_id, project_id, subject, status_id, priority_id, author_id, assigned_to_id, due_date,"
					+ " created_on, updated_on, lock_version, done_ratio, root_id, lft, rgt, is_private)"
					+ " values (?, ?, 1, ?, ?, 2, 1, ?, ?, ?, ?, 0, 0, ?, 1, 2, ?)", i[0], i[1], i[3], i[2],
					i[4] == null ? BindValue.ofNull(java.sql.Types.INTEGER) : i[4],
					i[5] == null ? BindValue.ofNull(java.sql.Types.DATE) : i[5], Instant.parse((String) i[6]), Instant.parse((String) i[6]),
					i[0], false);
		}
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private AccessControl admin() {
		return AccessControl.forUser(db, new UserRepository(db).findByLogin("admin").orElseThrow());
	}

	private QueryContext ctx(long userId) {
		return new QueryContext(userId, List.of(), ZoneOffset.UTC, TODAY, 7);
	}

	private List<Long> ids(List<Filter> filters, List<Sort> sort) {
		return service.ids(new IssueQuery(null, filters, sort, 1, 25), admin(), ctx(1));
	}

	private List<Long> ids(Filter... filters) {
		return ids(List.of(filters), IssueQuery.DEFAULT_SORT);
	}

	private static Filter f(String field, String op, String... values) {
		return new Filter(field, op, values.length == 0 ? List.of("") : List.of(values));
	}

	@Test
	void defaultIsOpenIssuesNewestFirst() {
		assertEquals(List.of(4L, 2L, 1L), service.ids(IssueQuery.defaults(null), admin(), ctx(1)));
		assertEquals(List.of(4L, 3L, 2L, 1L), ids());
		assertEquals(List.of(3L), ids(f("status_id", "c")));
	}

	@Test
	void textFilterSplitsWordsAndEscapesLike() {
		assertEquals(List.of(2L, 1L), ids(f("subject", "~", "login")));
		assertEquals(List.of(1L), ids(f("subject", "~", "LOGIN fails")));
		assertEquals(List.of(1L), ids(f("subject", "~", "\"fails with\"")));
		assertEquals(List.of(4L, 3L, 2L), ids(f("subject", "*~", "export history")));
		assertEquals(List.of(1L), ids(f("subject", "~", "100%")));
		assertEquals(List.of(), ids(f("subject", "~", "10_%")));
		assertEquals(List.of(4L, 3L), ids(f("subject", "!~", "login")));
		assertEquals(List.of(4L), ids(f("subject", "^", "export")));
	}

	@Test
	void meAndNone() {
		assertEquals(List.of(3L, 1L), service.ids(new IssueQuery(null, List.of(f("assigned_to_id", "=", "me")), IssueQuery.DEFAULT_SORT,
				1, 25), admin(), ctx(10)));
		assertEquals(List.of(2L), ids(f("assigned_to_id", "!*")));
		assertEquals(List.of(4L, 2L), ids(f("assigned_to_id", "!", "10")));
	}

	@Test
	void datesInTheUsersZone() {
		assertEquals(List.of(1L), ids(f("due_date", "t")));
		assertEquals(List.of(4L), ids(f("due_date", "ld")));
		assertEquals(List.of(2L, 1L), ids(f("due_date", "><t+", "3")));
		assertEquals(List.of(4L, 2L, 1L), ids(f("due_date", "w"))); // Sunday 22 .. Saturday 28
		assertEquals(List.of(1L), ids(f("created_on", "t")));
		// 2026-11-24T23:30Z is the 25th in Tokyo
		assertEquals(List.of(4L, 1L), service.ids(new IssueQuery(null, List.of(f("created_on", "=", "2026-11-25")),
				IssueQuery.DEFAULT_SORT, 1, 25), admin(), new QueryContext(1L, List.of(), java.time.ZoneId.of("Asia/Tokyo"), TODAY, 7)));
		assertEquals(List.of(3L), ids(f("created_on", "<=", "2026-10-31")));
	}

	@Test
	void sortAndPages() {
		assertEquals(List.of(1L, 3L, 2L, 4L), ids(List.of(), List.of(new Sort("tracker", false), new Sort("id", false))));
		// issues.id DESC is added as the last criterion
		assertEquals(List.of(3L, 1L, 4L, 2L), ids(List.of(), List.of(new Sort("tracker", false))));
		IssueQueryService.Result page2 = service.run(new IssueQuery(null, List.of(), List.of(new Sort("id", false)), 2, 3), admin(), ctx(1));
		assertEquals(4, page2.total());
		assertEquals(List.of(4L), page2.issues().stream().map(IssueQueryService.Row::id).toList());
		assertEquals("Export to CSV", page2.issues().get(0).subject());
	}

	@Test
	void anonymousSeesPublicIssuesOnlyWithThePermission() {
		AccessControl anonymous = AccessControl.anonymous(db);
		assertEquals(4, service.ids(new IssueQuery(null, List.of(), IssueQuery.DEFAULT_SORT, 1, 25), anonymous, ctx(0)).size());
		sql("update projects set is_public = ? where id = 1", false);
		assertEquals(List.of(), service.ids(new IssueQuery(null, List.of(), IssueQuery.DEFAULT_SORT, 1, 25), AccessControl.anonymous(db),
				ctx(0)));
	}

	@Test
	void unsupportedFilter() {
		assertThrows(IssueQueryService.UnsupportedFilterException.class, () -> ids(f("subject", "=", "x")));
		assertThrows(IssueQueryService.UnsupportedFilterException.class, () -> ids(f("any_searchable", "~", "x")));
	}

	@Test
	void savedQueryYamlAndDefault() {
		sql("insert into queries (id, project_id, name, filters, user_id, column_names, sort_criteria, group_by, type, visibility, options)"
				+ " values (101, null, 'Open bugs', ?, 1, ?, ?, '', 'IssueQuery', 2, null)",
				"---\nstatus_id:\n  :operator: o\n  :values:\n  - ''\ntracker_id:\n  :operator: \"=\"\n  :values:\n  - '1'\n",
				"---\n- :tracker\n- :subject\n", "---\n- - priority\n  - desc\n");
		sql("insert into queries (id, project_id, name, filters, user_id, type, visibility) values (102, null, 'Mine', ?, 10, 'IssueQuery', 0)",
				"--- {}\n");
		sql("insert into settings (name, `value`) values ('default_issue_query', '101')");
		SavedQueryRepository repo = new SavedQueryRepository(db, settings);
		var bob = new UserRepository(db).findByLogin("bob").orElseThrow();
		AccessControl bobAccess = AccessControl.forUser(db, bob);
		List<SavedQueryRepository.SavedQuery> visible = repo.visible(bobAccess, bob, null).stream().filter(q -> q.id() > 100).toList();
		assertEquals(List.of("Mine", "Open bugs"), visible.stream().map(SavedQueryRepository.SavedQuery::name).toList());
		var bugs = visible.get(1);
		assertEquals(List.of(f("status_id", "o"), f("tracker_id", "=", "1")), bugs.filters());
		assertEquals(List.of(new Sort("priority", true)), bugs.sort());
		assertEquals(List.of("tracker", "subject"), bugs.columns());
		assertEquals(List.of(1L), service.ids(SavedQueryRepository.toIssueQuery(bugs, null, 1, 25), bobAccess, ctx(10)));
		assertEquals(101L, repo.defaultQuery(bobAccess, bob, null).orElseThrow().id());
		// admin does not see bob's private query
		var admin = new UserRepository(db).findByLogin("admin").orElseThrow();
		assertEquals(List.of(101L), repo.visible(admin(), admin, null).stream().map(SavedQueryRepository.SavedQuery::id).filter(id -> id > 100).toList());
	}
}
