/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.activity.ActivityService;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.issue.IssueDetailService;
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.issue.query.CsvExport;
import org.tamacat.tickets.issue.query.IssueQuery;
import org.tamacat.tickets.issue.query.IssueQueryService;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.project.ProjectSettingsService;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.timelog.TimeEntryService;
import org.tamacat.tickets.timelog.TimeReport;
import org.tamacat.tickets.version.CategoryService;

/** {@code user_format} in the screens' data and in the order by name. */
class UserFormatTest {

	private static final LocalDate TODAY = LocalDate.of(2026, 11, 25);
	private static final Instant NOW = Instant.parse("2026-11-25T03:00:00Z");

	private PooledDatabase pdb;
	private Database db;
	private SettingsRepository settings;
	private UserAccount admin;
	private AccessControl access;
	private final QueryContext ctx = new QueryContext(1L, List.of(), ZoneOffset.UTC, TODAY, 7);

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	private void format(String format) {
		sql("delete from settings where name = 'user_format'");
		sql("insert into settings (name, `value`) values ('user_format', ?)", format);
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "names");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		settings = new SettingsRepository(db);
		// by first name 11, 12, 10; by last name 12, 10, 11; by login 10, 11, 12
		Object[][] users = { { 10, "a-taro", "太郎", "山田" }, { 11, "b-anna", "Anna", "阿部" }, { 12, "c-bob", "Bob", "Adams" } };
		sql("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members) values (1, 'P', 'p', ?, 1, 1, 2, ?)",
				true, false);
		sql("insert into enabled_modules (project_id, name) values (1, 'issue_tracking'), (1, 'time_tracking')");
		sql("insert into projects_trackers (project_id, tracker_id) values (1, 1)");
		sql("insert into roles (id, name, position, assignable, builtin, permissions) values (50, 'R', 9, ?, 0, ?)", true,
				"---\n- :view_issues\n- :log_time\n- :view_time_entries\n");
		for (Object[] u : users) {
			long id = (int) u[0];
			sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type, mail_notification,"
					+ " must_change_passwd, twofa_required) values (?, ?, '', ?, ?, ?, 1, '', 'User', '', ?, ?)", id, u[1], u[2], u[3], false,
					false, false);
			sql("insert into members (id, user_id, project_id, created_on, mail_notification) values (?, ?, 1, ?, ?)", id, id, NOW, false);
			sql("insert into member_roles (member_id, role_id) values (?, 50)", id);
			// the issue, its author, assignee and watcher, a note and a time entry have the user's id
			sql("insert into issues (id, tracker_id, project_id, subject, status_id, priority_id, author_id, assigned_to_id, created_on,"
					+ " updated_on, lock_version, done_ratio, root_id, lft, rgt, is_private) values (?, 1, 1, 'S', 1, 2, ?, ?, ?, ?, 0, 0, ?, 1,"
					+ " 2, ?)", id, id, id, NOW, NOW, id, false);
			sql("insert into journals (journalized_id, journalized_type, user_id, notes, created_on, private_notes) values (?, 'Issue', ?,"
					+ " 'n', ?, ?)", id, id, NOW, false);
			sql("insert into watchers (watchable_type, watchable_id, user_id) values ('Issue', 10, ?)", id);
			sql("insert into time_entries (project_id, author_id, user_id, issue_id, hours, activity_id, spent_on, tyear, tmonth, tweek,"
					+ " created_on, updated_on) values (1, ?, ?, ?, 1, 8, ?, 2026, 11, 48, ?, ?)", id, id, id, TODAY, NOW, NOW);
		}
		admin = new UserRepository(db).findByLogin("admin").orElseThrow();
		access = AccessControl.forUser(db, admin);
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private static IssueQuery sortedBy(String column, String groupBy) {
		IssueQuery q = new IssueQuery(1L, List.of(), List.of(new IssueQuery.Sort(column, false)), 1, 25);
		return groupBy == null ? q : new IssueQuery(q.projectId(), q.filters(), q.sort(), q.page(), q.perPage(), groupBy, List.of());
	}

	@Test
	void namesOnTheScreens() {
		for (String[] c : new String[][] { { "firstname_lastname", "太郎 山田" }, { "lastname_firstname", "山田 太郎" } }) {
			format(c[0]);
			String name = c[1];
			IssueQueryService issues = new IssueQueryService(db, settings);
			var row = issues.run(sortedBy("id", null), access, ctx).issues().get(0);
			assertEquals(name, row.authorName());
			assertEquals(name, row.assignedToName());
			assertEquals(Map.of(10L, name), issues.groupLabels("assigned_to", List.of(10L)));

			var detail = new IssueDetailService(db, settings).detail(10, access, admin);
			assertEquals(name, detail.issue().authorName());
			assertEquals(name, detail.journals().get(0).userName());
			assertTrue(detail.watchers().stream().anyMatch(w -> w.name().equals(name)));

			String csv = new String(new CsvExport(db, settings).issues(sortedBy("id", null), List.of("author", "assigned_to", "last_updated_by"),
					"en", "UTF-8", null, access, ctx), StandardCharsets.UTF_8);
			assertTrue(csv.contains("10," + name + "," + name + "," + name), csv);

			ActivityService activity = new ActivityService(db, settings, Clock.fixed(NOW, ZoneOffset.UTC));
			assertTrue(activity.events(List.of("issues", "time_entries"), null, null, null, false, 10L, admin, access).stream()
					.allMatch(e -> name.equals(e.authorName())));

			TimeEntryService time = new TimeEntryService(db, settings, Clock.systemUTC());
			assertTrue(time.query(1L, List.of(), List.of(), 1, 25, access, ctx).entries().stream().anyMatch(e -> name.equals(e.userName())));
			assertEquals(name, new TimeReport(db, settings).run(1L, List.of(), List.of("user"), "month", access, ctx).names().get("user")
					.get(10L));
		}
	}

	@ParameterizedTest
	@CsvSource({ "firstname_lastname,11 12 10", "firstname_lastinitial,11 12 10", "firstinitial_lastname,11 12 10", "firstname,11 12 10",
			"lastname_firstname,12 10 11", "lastnamefirstname,12 10 11", "lastname_comma_firstname,12 10 11", "lastname,12 10 11",
			"username,10 11 12" })
	void orderByName(String format, String expected) {
		format(format);
		List<Long> order = List.of(expected.split(" ")).stream().map(Long::valueOf).toList();
		IssueQueryService issues = new IssueQueryService(db, settings);
		assertEquals(order, issues.ids(sortedBy("author", null), access, ctx));
		assertEquals(order, issues.ids(sortedBy("assigned_to", null), access, ctx));
		assertEquals(order, issues.groups(sortedBy("id", "assigned_to"), access, ctx).stream().map(g -> (Long) g.value()).toList());
		TimeEntryService time = new TimeEntryService(db, settings, Clock.systemUTC());
		assertEquals(order, time.query(1L, List.of(), List.of(new IssueQuery.Sort("user", false)), 1, 25, access, ctx).entries().stream()
				.map(e -> e.userId()).toList());
		assertEquals(order, time.assignableUsers(1, null).stream().map(o -> o.id()).toList());
		assertEquals(order, new CategoryService(db, settings).assignable(1).stream().map(o -> o.id()).toList());
		assertEquals(order, new IssueDetailService(db, settings).detail(10, access, admin).watchers().stream().map(w -> w.id()).toList());
	}

	/** Users before groups in the lists to choose from and the members ({@code Principal#<=>}, {@code Principal.sorted}). */
	@Test
	void groupsAfterUsers() {
		format("firstname_lastname");
		sql("delete from settings where name = 'issue_group_assignment'");
		sql("insert into settings (name, `value`) values ('issue_group_assignment', '1')");
		sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type, mail_notification,"
				+ " must_change_passwd, twofa_required) values (20, '', '', '', 'Boards', ?, 1, '', 'Group', '', ?, ?)", false, false, false);
		sql("insert into members (id, user_id, project_id, created_on, mail_notification) values (20, 20, 1, ?, ?)", NOW, false);
		sql("insert into member_roles (member_id, role_id) values (20, 50)");
		List<String> expected = List.of("Anna 阿部", "Bob Adams", "太郎 山田", "Boards");
		Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
		assertEquals(expected, new CategoryService(db, settings).assignable(1).stream().map(o -> o.name()).toList());
		assertEquals(expected, new ProjectOverviewService(db, settings).overview("p", access).members().get(0).principals().stream()
				.map(x -> x.name()).toList());
		var project = new ProjectSettingsService(db, settings, clock).settings(1, admin);
		assertEquals(expected, project.members().stream().map(m -> m.name()).toList());
		assertEquals(expected, project.assignables().stream().map(o -> o.name()).toList());
		assertEquals(expected, new IssueEditService(db, settings, clock).form(admin, 10L, Map.of()).assignees().stream().map(o -> o.name())
				.toList());
		// the user is among the others, not at the end
		assertEquals(List.of("Anna 阿部", "Bob Adams", "Redmine Admin", "太郎 山田"), new TimeEntryService(db, settings, clock).form(admin, 1L)
				.users().stream().map(o -> o.name()).toList());
	}

	/** A user field in the spent time CSV is a name, not an id. */
	@Test
	void userFieldInTheTimeEntriesCsv() {
		format("lastname_firstname");
		sql("insert into custom_fields (id, type, name, field_format, is_required, is_for_all, is_filter, searchable, editable, visible, multiple,"
				+ " position) values (30, 'TimeEntryCustomField', 'Reviewer', 'user', ?, ?, ?, ?, ?, ?, ?, 1)", false, true, false, false, true,
				true, false);
		sql("insert into custom_values (customized_type, customized_id, custom_field_id, `value`)"
				+ " select 'TimeEntry', id, 30, '12' from time_entries where user_id = 10");
		String csv = new String(new CsvExport(db, settings).timeEntries(1L, List.of(), List.of(), List.of("user", "cf_30"), "en", "UTF-8", null,
				access, ctx), StandardCharsets.UTF_8);
		assertTrue(csv.contains("山田 太郎,Adams Bob"), csv);
	}
}
