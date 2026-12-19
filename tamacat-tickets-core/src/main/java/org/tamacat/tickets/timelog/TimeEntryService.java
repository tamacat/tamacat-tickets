/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.timelog;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.issue.IssueDetailService;
import org.tamacat.tickets.issue.query.IssueQuery;
import org.tamacat.tickets.issue.query.IssueQueryService;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.issue.query.QueryFilters;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;

/**
 * Spent time (T-203), as Redmine's {@code TimeEntry}, {@code TimeEntryQuery} and
 * {@code TimelogController}:
 * <ul>
 * <li>{@link #query}: the visible entries ({@code view_time_entries} and the role's
 * {@code time_entries_visibility}), the filters, sort orders and columns of the time entry
 * query, pages and the total of hours.</li>
 * <li>{@link #create}, {@link #update}, {@link #delete}: the safe attributes and the
 * validations of {@code TimeEntry} (hours in Redmine's formats, the activity of the project,
 * the issue of the project, the user who may log time, the settings {@code timelog_*}), the
 * custom fields of time entries.</li>
 * </ul>
 * Not here: grouping, saved time entry queries, CSV, bulk editing (T-205, T-206, T-210).
 */
public final class TimeEntryService {

	/** One entry as the list shows it. */
	public record Entry(long id, long projectId, String projectName, String projectIdentifier, Long issueId, String issueSubject,
			String issueTracker, Long issueStatusId, String issueStatus, long userId, String userName, Long authorId, String authorName,
			long activityId, String activityName, double hours, String comments, LocalDate spentOn, int tyear, int tweek,
			Instant createdOn, Instant updatedOn) {
	}

	public record Result(List<Entry> entries, long total, double totalHours, int page, int perPage) {
	}

	/** A choice of a form. */
	public record Option(long id, String name) {
	}

	/** What the form of an entry offers. */
	public record Form(List<Option> activities, Long defaultActivityId, List<Option> users, boolean otherUsers,
			List<CustomField> customFields) {
	}

	/** A custom field of time entries ({@code TimeEntryCustomField}). */
	public record CustomField(long id, String name, String format, boolean required, List<String> possibleValues, String defaultValue,
			boolean multiple) {
	}

	private final Database db;
	private final SettingsRepository settings;
	private final Clock clock;

	public TimeEntryService(Database db, SettingsRepository settings, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	// =========================================================================================
	// query
	// =========================================================================================

	/** Filters as Redmine's TimeEntryQuery; others are refused. */
	public static final Set<String> FILTERS = Set.of("spent_on", "project_id", "subproject_id", "issue_id", "issue.tracker_id",
			"issue.status_id", "issue.fixed_version_id", "issue.category_id", "issue.subject", "user_id", "author_id", "activity_id",
			"project.status", "comments", "hours");

	/** Sortable columns and their SQL (Redmine's sortable options; author sorts on the entry's user as Redmine does). */
	static final Map<String, List<String>> SORTS = Map.ofEntries(
			Map.entry("project", List.of("projects.name")),
			Map.entry("spent_on", List.of("time_entries.spent_on", "time_entries.created_on")),
			Map.entry("created_on", List.of("time_entries.created_on")),
			Map.entry("tweek", List.of("time_entries.tyear", "time_entries.tweek")),
			Map.entry("author", List.of("users.id")), // by user_format: see orderBy
			Map.entry("user", List.of("users.id")),
			Map.entry("activity", List.of("enumerations.position")),
			Map.entry("issue", List.of("issues.id")),
			Map.entry("issue.tracker", List.of("trackers.position")),
			Map.entry("issue.status", List.of("issue_statuses.position")),
			Map.entry("issue.category", List.of("issue_categories.name")),
			Map.entry("issue.fixed_version", List.of("(CASE WHEN versions.effective_date IS NULL THEN 1 ELSE 0 END)", "versions.effective_date",
					"versions.name", "versions.id")),
			Map.entry("hours", List.of("time_entries.hours")));

	public static final List<IssueQuery.Filter> DEFAULT_FILTERS = List.of(new IssueQuery.Filter("spent_on", "*", List.of()));
	public static final List<IssueQuery.Sort> DEFAULT_SORT = List.of(new IssueQuery.Sort("spent_on", true));

	/** Default columns ({@code time_entry_list_defaults}; with the project outside a project). */
	public static List<String> defaultColumns(boolean inProject) {
		List<String> c = new ArrayList<>(List.of("spent_on", "user", "activity", "issue", "comments", "hours"));
		if (!inProject) {
			c.add(0, "project");
		}
		return c;
	}

	static final String FROM = " from time_entries join projects on projects.id = time_entries.project_id"
			+ " join users on users.id = time_entries.user_id left join enumerations on enumerations.id = time_entries.activity_id";

	/** The issue joined only when visible (Redmine's {@code left_join_issue}). */
	static String issueJoin(AccessControl access) {
		return " left join issues on issues.id = time_entries.issue_id and (" + access.issueVisibleCondition().sql() + ")";
	}

	/** The WHERE of a query: visibility, project and filters. */
	SqlFragment where(Long projectId, List<IssueQuery.Filter> filters, AccessControl access, QueryContext ctx) {
		List<SqlFragment> parts = new ArrayList<>();
		parts.add(access.timeEntryVisibleCondition());
		IssueQuery.Filter subproject = filters.stream().filter(f -> f.field().equals("subproject_id")).findFirst().orElse(null);
		SqlFragment project = new IssueQueryService(db, settings).projectStatement(projectId, subproject);
		if (project != null) {
			parts.add(project);
		}
		for (IssueQuery.Filter f : filters) {
			if (f.field().equals("subproject_id")) {
				continue;
			}
			SqlFragment s = filter(f, ctx, access);
			if (s != null) {
				parts.add(s);
			}
		}
		return SqlFragment.join("AND", parts);
	}

	private SqlFragment filter(IssueQuery.Filter f, QueryContext ctx, AccessControl access) {
		if (!FILTERS.contains(f.field())) {
			throw new IssueQueryService.UnsupportedFilterException("filter " + f.field());
		}
		List<String> v = new ArrayList<>(f.values());
		// Redmine's Query#statement skips a filter without values (its form sends [""] for "*", "t", ...)
		if (v.isEmpty()) {
			return null;
		}
		if ((f.field().equals("user_id") || f.field().equals("author_id")) && v.remove("me")) {
			v.add(ctx.userId() == null ? "0" : String.valueOf(ctx.userId()));
		}
		IssueQuery.Filter g = new IssueQuery.Filter(f.field(), f.operator(), v);
		return switch (f.field()) {
		case "spent_on" -> QueryFilters.date("time_entries.spent_on", g, ctx);
		case "project_id" -> {
			if (v.remove("mine")) {
				access.memberProjectIds().forEach(id -> v.add(String.valueOf(id)));
			}
			yield QueryFilters.list("time_entries.project_id", new IssueQuery.Filter(f.field(), f.operator(), v), false);
		}
		case "issue_id" -> issueFilter(g);
		case "issue.tracker_id" -> QueryFilters.list("issues.tracker_id", g, false);
		case "issue.status_id" -> QueryFilters.list("issues.status_id", g, false);
		case "issue.category_id" -> QueryFilters.list("issues.category_id", g, true);
		case "issue.subject" -> QueryFilters.text("issues.subject", g);
		case "issue.fixed_version_id" -> fixedVersionFilter(g);
		case "user_id" -> QueryFilters.list("time_entries.user_id", g, true);
		case "author_id" -> QueryFilters.list("time_entries.author_id", g, true);
		case "activity_id" -> activityFilter(g);
		case "project.status" -> QueryFilters.list("projects.status", g, false);
		case "comments" -> QueryFilters.text("time_entries.comments", g);
		case "hours" -> QueryFilters.hours("time_entries.hours", new IssueQuery.Filter("hours", g.operator(),
				g.values().stream().map(x -> {
					Double h = toHours(x);
					return h == null ? x : String.valueOf(h);
				}).toList()));
		default -> throw new IssueQueryService.UnsupportedFilterException("filter " + f.field());
		};
	}

	/** sql_for_issue_id_field: "=" one issue, "~" with its subtasks, "*" / "!*" any / none. */
	private SqlFragment issueFilter(IssueQuery.Filter f) {
		return switch (f.operator()) {
		case "=" -> SqlFragment.of("time_entries.issue_id = ?", toI(f.values().get(0)));
		case "~" -> {
			Optional<long[]> i = db.queryOne(PreparedSql.of("select root_id, lft, rgt from issues where id = ?", toI(f.values().get(0))),
					r -> new long[] { r.getLong(1), r.getLong(2), r.getLong(3) });
			List<Long> ids = i.isEmpty() ? List.of() : db.queryList(PreparedSql.of("select id from issues where root_id = ? and lft >= ?"
					+ " and rgt <= ? order by id", i.get()[0], i.get()[1], i.get()[2]), r -> r.getLong(1));
			yield ids.isEmpty() ? SqlFragment.of("1=0") : SqlFragment.in("time_entries.issue_id", ids);
		}
		case "!*" -> SqlFragment.of("time_entries.issue_id IS NULL");
		case "*" -> SqlFragment.of("time_entries.issue_id IS NOT NULL");
		default -> throw new IssueQueryService.UnsupportedFilterException("operator " + f.operator() + " for issue_id");
		};
	}

	/** sql_for_issue_fixed_version_id_field: the issues of the versions. */
	private SqlFragment fixedVersionFilter(IssueQuery.Filter f) {
		List<Long> versions = QueryFilters.ids(f.values());
		List<Long> issues = versions.isEmpty() ? List.of()
				: db.queryList(SqlFragment.in("fixed_version_id", versions).toSql("select id from issues where").append("order by id"),
						r -> r.getLong(1));
		return switch (f.operator()) {
		case "=" -> issues.isEmpty() ? SqlFragment.of("1=0") : SqlFragment.in("time_entries.issue_id", issues);
		case "!" -> issues.isEmpty() ? SqlFragment.of("1=1")
				: new SqlFragment(SqlFragment.in("time_entries.issue_id", issues).sql().replace(" IN (", " NOT IN ("),
						SqlFragment.in("time_entries.issue_id", issues).args());
		default -> throw new IssueQueryService.UnsupportedFilterException("operator " + f.operator() + " for issue.fixed_version_id");
		};
	}

	/** sql_for_activity_id_field: the activity or the project's activities overriding it. */
	private static SqlFragment activityFilter(IssueQuery.Filter f) {
		List<Long> ids = QueryFilters.ids(f.values());
		SqlFragment in = SqlFragment.in("enumerations.id", ids);
		SqlFragment parent = SqlFragment.in("enumerations.parent_id", ids);
		List<Object> args = new ArrayList<>(in.args());
		args.addAll(parent.args());
		if (f.operator().equals("=")) {
			return new SqlFragment("(" + in.sql() + " OR " + parent.sql() + ")", args);
		}
		return new SqlFragment("(" + in.sql().replace(" IN (", " NOT IN (") + " AND (enumerations.parent_id IS NULL OR "
				+ parent.sql().replace(" IN (", " NOT IN (") + "))", args);
	}

	/** ORDER BY: the criteria (each field with the direction), then {@code time_entries.id ASC}. */
	static String orderBy(List<IssueQuery.Sort> sort, UserNames names) {
		List<String> parts = new ArrayList<>();
		for (IssueQuery.Sort s : sort) {
			List<String> exprs = s.column().equals("author") || s.column().equals("user") ? names.orderIgnoreCase("users") : SORTS.get(s.column());
			if (exprs == null) {
				continue;
			}
			for (String e : exprs) {
				parts.add(e + (s.desc() ? " DESC" : " ASC"));
			}
		}
		parts.add("time_entries.id ASC");
		return String.join(", ", parts);
	}

	/** joins_for_order_statement: the tables the sort needs. */
	private static String sortJoins(String orderBy) {
		StringBuilder j = new StringBuilder();
		if (orderBy.contains("issue_statuses")) {
			j.append(" left outer join issue_statuses on issue_statuses.id = issues.status_id");
		}
		if (orderBy.contains("trackers")) {
			j.append(" left outer join trackers on trackers.id = issues.tracker_id");
		}
		if (orderBy.contains("issue_categories")) {
			j.append(" left outer join issue_categories on issue_categories.id = issues.category_id");
		}
		if (orderBy.contains("versions")) {
			j.append(" left outer join versions on versions.id = issues.fixed_version_id");
		}
		return j.toString();
	}

	/** The entries of one page, the count and the total hours. */
	public Result query(Long projectId, List<IssueQuery.Filter> filters, List<IssueQuery.Sort> sort, int page, int perPage,
			AccessControl access, QueryContext ctx) {
		int per = Math.max(1, perPage);
		int p = Math.max(1, page);
		Result r = query(projectId, filters, sort, (long) (p - 1) * per, per, access, ctx);
		return new Result(r.entries(), r.total(), r.totalHours(), p, per);
	}

	/** The entries from {@code offset} (the REST API's offset / limit), the count and the total hours. */
	public Result query(Long projectId, List<IssueQuery.Filter> filters, List<IssueQuery.Sort> sort, long offset, int limit,
			AccessControl access, QueryContext ctx) {
		SqlFragment where = where(projectId, filters, access, ctx);
		String join = issueJoin(access);
		List<Object> args = new ArrayList<>(access.issueVisibleCondition().args());
		args.addAll(where.args());
		long total = db.queryOne(PreparedSql.of("select count(*)" + FROM + join + " where " + where.sql(), args.toArray()), r -> r.getLong(1))
				.orElse(0L);
		double hours = db.queryOne(PreparedSql.of("select sum(time_entries.hours)" + FROM + join + " where " + where.sql(), args.toArray()),
				r -> r.getDouble(1)).orElse(0.0);
		String order = orderBy(sort.isEmpty() ? DEFAULT_SORT : sort, UserNames.of(db));
		List<Long> ids = db.queryList(PreparedSql.of("select time_entries.id" + FROM + join + sortJoins(order) + " where " + where.sql()
				+ " order by " + order + " limit " + Math.max(1, limit) + " offset " + Math.max(0, offset), args.toArray()), r -> r.getLong(1));
		return new Result(entries(ids, access), total, Math.round(hours * 100) / 100.0, 1, limit);
	}

	/** All the ids in order (tests, reports). */
	public List<Long> ids(Long projectId, List<IssueQuery.Filter> filters, List<IssueQuery.Sort> sort, AccessControl access,
			QueryContext ctx) {
		SqlFragment where = where(projectId, filters, access, ctx);
		String join = issueJoin(access);
		List<Object> args = new ArrayList<>(access.issueVisibleCondition().args());
		args.addAll(where.args());
		String order = orderBy(sort.isEmpty() ? DEFAULT_SORT : sort, UserNames.of(db));
		return db.queryList(PreparedSql.of("select time_entries.id" + FROM + join + sortJoins(order) + " where " + where.sql()
				+ " order by " + order, args.toArray()), r -> r.getLong(1));
	}

	private static final String ENTRY_COLUMNS = "t.id, t.project_id, p.name pname, p.identifier, t.issue_id, i.subject, tr.name tracker,"
			+ " i.status_id, s.name status, t.user_id, u.firstname, u.lastname, u.login, t.author_id, a.firstname afirst, a.lastname alast,"
			+ " a.login alogin, t.activity_id, e.name activity, t.hours, t.comments, t.spent_on, t.tyear, t.tweek, t.created_on, t.updated_on";

	private List<Entry> entries(List<Long> ids, AccessControl access) {
		if (ids.isEmpty()) {
			return List.of();
		}
		Set<Long> visibleIssues = new LinkedHashSet<>();
		Map<Long, Entry> byId = new LinkedHashMap<>();
		UserNames names = UserNames.of(db);
		List<Entry> rows = db.queryList(SqlFragment.in("t.id", ids).toSql("select " + ENTRY_COLUMNS + " from time_entries t join projects p"
				+ " on p.id = t.project_id join users u on u.id = t.user_id left join users a on a.id = t.author_id left join enumerations e"
				+ " on e.id = t.activity_id left join issues i on i.id = t.issue_id left join trackers tr on tr.id = i.tracker_id"
				+ " left join issue_statuses s on s.id = i.status_id where"), r -> new Entry(r.getLong("id"), r.getLong("project_id"),
						r.getString("pname"), r.getString("identifier"), r.getNullableLong("issue_id"), r.getString("subject"),
						r.getString("tracker"), r.getNullableLong("status_id"), r.getString("status"), r.getLong("user_id"),
						names.name(r.getString("firstname"), r.getString("lastname"), r.getString("login")), r.getNullableLong("author_id"),
						names.name(r.getString("afirst"), r.getString("alast"), r.getString("alogin")), r.getLong("activity_id"), r.getString("activity"),
						r.getDouble("hours"), r.getString("comments"), r.getLocalDate("spent_on"), r.getInt("tyear"), r.getInt("tweek"),
						r.getInstant("created_on"), r.getInstant("updated_on")));
		List<Long> issueIds = rows.stream().map(Entry::issueId).filter(Objects::nonNull).distinct().toList();
		if (!issueIds.isEmpty()) {
			visibleIssues.addAll(db.queryList(SqlFragment.join("AND", List.of(access.issueVisibleCondition(), SqlFragment.in("issues.id", issueIds)))
					.toSql("select issues.id from issues join projects on projects.id = issues.project_id where"), r -> r.getLong(1)));
		}
		for (Entry e : rows) {
			// an issue the user cannot see is shown as its project's entry (no subject)
			Entry x = e.issueId() == null || visibleIssues.contains(e.issueId()) ? e
					: new Entry(e.id(), e.projectId(), e.projectName(), e.projectIdentifier(), e.issueId(), null, null, null, null, e.userId(),
							e.userName(), e.authorId(), e.authorName(), e.activityId(), e.activityName(), e.hours(), e.comments(), e.spentOn(),
							e.tyear(), e.tweek(), e.createdOn(), e.updatedOn());
			byId.put(e.id(), x);
		}
		List<Entry> out = new ArrayList<>();
		ids.forEach(id -> Optional.ofNullable(byId.get(id)).ifPresent(out::add));
		return out;
	}

	/** An entry the user may see (404 when missing, 403 when not visible, as Redmine's find_time_entry). */
	public Entry visible(long id, AccessControl access) {
		record P(long projectId, long userId) {
		}
		P p = db.queryOne(PreparedSql.of("select project_id, user_id from time_entries where id = ?", id), r -> new P(r.getLong(1), r.getLong(2)))
				.orElseThrow(() -> new NotFoundException("time entry " + id));
		if (!access.timeEntryVisible(p.projectId(), p.userId())) {
			throw new ForbiddenException();
		}
		return entries(List.of(id), access).get(0);
	}

	// =========================================================================================
	// form
	// =========================================================================================

	/** Project#activities: the active shared ones not overridden, and the project's own. */
	public List<Option> activities(Long projectId) {
		if (projectId == null) {
			return db.queryList(PreparedSql.of("select id, name from enumerations where type = 'TimeEntryActivity' and project_id is null"
					+ " and active = ? order by position, id", true), r -> new Option(r.getLong(1), r.getString(2)));
		}
		return db.queryList(PreparedSql.of("select id, name from enumerations e where e.type = 'TimeEntryActivity' and (e.project_id is null"
				+ " or e.project_id = ?) and e.active = ? and e.id not in (select o.parent_id from enumerations o where o.type ="
				+ " 'TimeEntryActivity' and o.project_id = ? and o.parent_id is not null) order by e.position, e.id", projectId, true, projectId),
				r -> new Option(r.getLong(1), r.getString(2)));
	}

	/** TimeEntryActivity.default_activity_id(user, project). */
	Long defaultActivityId(UserAccount user, Long projectId) {
		record A(long id, Long parentId) {
		}
		List<A> available = projectId == null
				? db.queryList(PreparedSql.of("select id, parent_id from enumerations where type = 'TimeEntryActivity' and project_id is null"
						+ " and active = ? order by position, id", true), r -> new A(r.getLong(1), r.getNullableLong(2)))
				: activities(projectId).stream().map(o -> new A(o.id(), db.queryOne(PreparedSql.of("select parent_id from enumerations where id = ?",
						o.id()), r -> r.getNullableLong(1)).orElse(null))).toList();
		if (available.isEmpty()) {
			return null;
		}
		if (available.size() == 1) {
			return available.get(0).id();
		}
		java.util.function.Function<List<Long>, Long> match = ids -> {
			for (Long id : ids) {
				for (A a : available) {
					if (a.id() == id || Objects.equals(a.parentId(), id)) {
						return a.id();
					}
				}
			}
			return null;
		};
		if (projectId != null && user != null) {
			List<Long> roleDefaults = db.queryList(PreparedSql.of("select r.default_time_entry_activity_id from members m join member_roles mr"
					+ " on mr.member_id = m.id join roles r on r.id = mr.role_id where m.user_id = ? and m.project_id = ? and"
					+ " r.default_time_entry_activity_id is not null order by r.builtin, r.position, r.id", user.id(), projectId), r -> r.getLong(1));
			Long a = match.apply(roleDefaults);
			if (a != null) {
				return a;
			}
		}
		Optional<Long> global = db.queryOne(PreparedSql.of("select id from enumerations where type = 'TimeEntryActivity' and is_default = ?"
				+ " order by position, id limit 1", true), r -> r.getLong(1));
		if (projectId != null && global.isPresent()) {
			// TimeEntryActivity.default(project): the project's override of the default one
			long g = global.get();
			Long a = match.apply(List.of(g));
			if (a != null) {
				return a;
			}
		}
		return global.map(g -> match.apply(List.of(g))).orElse(null);
	}

	/** assignable_users: active members whose roles may log time, and the user. */
	public List<Option> assignableUsers(long projectId, UserAccount current) {
		UserNames names = UserNames.of(db);
		List<Option> users = new ArrayList<>(db.queryList(PreparedSql.of("select distinct u.id, u.firstname, u.lastname, u.login from members m"
				+ " join users u on u.id = m.user_id join member_roles mr on mr.member_id = m.id join roles r on r.id = mr.role_id"
				+ " where m.project_id = ? and u.status = 1 and u.type = 'User' and r.permissions like ? order by "
				+ String.join(", ", names.order("u")),
				projectId, "%:log_time%"), r -> new Option(r.getLong(1), names.name(r.getString(2), r.getString(3), r.getString(4)))));
		// the LIKE also matches log_time_for_other_users: keep the roles that really have log_time
		users.removeIf(o -> db.queryList(PreparedSql.of("select r.permissions from members m join member_roles mr on mr.member_id = m.id"
				+ " join roles r on r.id = mr.role_id where m.project_id = ? and m.user_id = ?", projectId, o.id()), r -> r.getString(1))
				.stream().noneMatch(p -> p != null && p.matches("(?ms).*^- :log_time$.*")));
		if (current != null && users.stream().noneMatch(o -> o.id() == current.id())) {
			users.add(new Option(current.id(), current.displayName(names)));
		}
		return users;
	}

	public List<CustomField> customFields() {
		return db.queryList(PreparedSql.of("select id, name, field_format, is_required, possible_values, default_value, multiple from custom_fields"
				+ " where type = 'TimeEntryCustomField' order by position, id"), r -> new CustomField(r.getLong("id"), r.getString("name"),
						r.getString("field_format"), r.getBoolean("is_required"), possibleValues(r.getString("possible_values")),
						r.getString("default_value"), r.getBoolean("multiple")));
	}

	private static List<String> possibleValues(String yaml) {
		List<String> out = new ArrayList<>();
		if (yaml == null) {
			return out;
		}
		for (String line : yaml.split("\n")) {
			if (line.startsWith("- ")) {
				String v = line.substring(2).strip();
				if (v.length() >= 2 && (v.startsWith("\"") && v.endsWith("\"") || v.startsWith("'") && v.endsWith("'"))) {
					v = v.substring(1, v.length() - 1);
				}
				out.add(v);
			}
		}
		return out;
	}

	/** The form for a project (or the issue's project). */
	public Form form(UserAccount user, Long projectId) {
		AccessControl access = AccessControl.forUser(db, user);
		boolean others = projectId != null && access.allowedTo("log_time_for_other_users", projectId);
		return new Form(activities(projectId), defaultActivityId(user, projectId),
				projectId == null ? List.of(new Option(user.id(), user.displayName(UserNames.of(db))))
						// principals_options_for_select: by name, the user too
						: assignableUsers(projectId, user).stream().sorted(UserNames.byName(o -> false, Option::name)).toList(), others, customFields());
	}

	// =========================================================================================
	// create / update / delete
	// =========================================================================================

	/** The row being validated and saved. */
	private static final class Rec {
		Long id;
		Long projectId;
		Long issueId;
		Long userId;
		Long authorId;
		Long activityId;
		Object hours; // Double, or the String that could not be read
		String comments;
		LocalDate spentOn;
		String spentOnRaw;
		Instant createdOn;
		final Map<Long, String> custom = new LinkedHashMap<>();
		Set<String> changed = new LinkedHashSet<>();
		boolean invalidIssue;
		boolean invalidUser;
	}

	/** {@code POST /time_entries} ({@code issue_id} or {@code project_id} in the params, or the project in the URL). */
	public long create(UserAccount user, Long projectId, Map<String, Object> params) {
		AccessControl access = AccessControl.forUser(db, user);
		Rec r = new Rec();
		r.projectId = projectId;
		if (params.get("issue_id") != null && projectId == null && present(params.get("issue_id"))) {
			// find_optional_issue (new from an issue): the issue's project, authorized there
			long iid = toI(String.valueOf(params.get("issue_id")));
			Long pid = db.queryOne(PreparedSql.of("select project_id from issues where id = ?", iid), x -> x.getLong(1)).orElse(null);
			if (pid != null) {
				r.projectId = pid;
			}
		}
		r.authorId = user.id();
		r.userId = user.id();
		// User#today reads the user's preferences (created when missing, as Redmine's User#pref)
		new org.tamacat.tickets.user.AccountService(db, settings, clock).ensurePreferences(user.id());
		r.spentOn = LocalDate.now(clock.withZone(QueryContext.of(db, settings, user, null, clock).zone()));
		r.activityId = defaultActivityId(user, r.projectId);
		r.changed.addAll(Set.of("project_id", "author_id", "user_id", "spent_on"));
		if (r.activityId != null) {
			r.changed.add("activity_id");
		}
		safeAttributes(r, params, user, access);
		if (r.projectId != null && !access.allowedTo("log_time", r.projectId)) {
			throw new ForbiddenException();
		}
		validate(r, user, access, true);
		return insert(r);
	}

	/**
	 * A new entry of an import ({@code TimeEntryImport#build_object}): {@code TimeEntry.new} in the
	 * project (null when the issue's project is not allowed), then {@code safe_attributes} with the
	 * given params and the validations, as the form; no check of the controller.
	 */
	public long importEntry(UserAccount user, Long projectId, Map<String, Object> params) {
		AccessControl access = AccessControl.forUser(db, user);
		Rec r = new Rec();
		r.projectId = projectId;
		r.authorId = user.id();
		r.activityId = defaultActivityId(user, r.projectId); // TimeEntry#initialize
		r.changed.addAll(Set.of("project_id", "author_id"));
		if (r.activityId != null) {
			r.changed.add("activity_id");
		}
		safeAttributes(r, params, user, access);
		if (r.projectId == null && r.issueId != null) {
			// set_project_if_nil
			db.queryOne(PreparedSql.of("select project_id from issues where id = ?", r.issueId), x -> x.getLong(1)).ifPresent(p -> r.projectId = p);
		}
		validate(r, user, access, true);
		return insert(r);
	}

	private long insert(Rec r) {
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		return db.inTransaction(tx -> {
			long id = tx.insertAndGetKey(PreparedSql.of("insert into time_entries (project_id, author_id, user_id, issue_id, hours, comments,"
					+ " activity_id, spent_on, tyear, tmonth, tweek, created_on, updated_on) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
					r.projectId, r.authorId, r.userId, nullable(r.issueId), java.math.BigDecimal.valueOf((Double) r.hours), str(r.comments), r.activityId, r.spentOn,
					r.spentOn.getYear(), r.spentOn.getMonthValue(), r.spentOn.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR), now, now));
			for (CustomField cf : customFields()) {
				String v = r.custom.containsKey(cf.id()) ? r.custom.get(cf.id()) : cf.defaultValue();
				tx.insertAndGetKey(PreparedSql.of("insert into custom_values (customized_type, customized_id, custom_field_id, `value`)"
						+ " values ('TimeEntry', ?, ?, ?)", id, cf.id(), str(v)));
			}
			return id;
		});
	}

	/** {@code PUT /time_entries/{id}}: the entry visible and editable by the user. */
	public void update(long id, UserAccount user, Map<String, Object> params) {
		AccessControl access = AccessControl.forUser(db, user);
		Rec r = load(id).orElseThrow(() -> new NotFoundException("time entry " + id));
		if (!access.timeEntryVisible(r.projectId, r.userId)) {
			throw new ForbiddenException();
		}
		if (!editableBy(access, user, r)) {
			throw new ForbiddenException();
		}
		Map<Long, String> oldCustom = new LinkedHashMap<>(r.custom);
		Rec before = copy(r);
		safeAttributes(r, params, user, access);
		validate(r, user, access, false);
		boolean rowChanged = !Objects.equals(before.projectId, r.projectId) || !Objects.equals(before.issueId, r.issueId)
				|| !Objects.equals(before.userId, r.userId) || !Objects.equals(before.activityId, r.activityId)
				|| !Objects.equals(before.hours, r.hours) || !Objects.equals(before.comments, r.comments)
				|| !Objects.equals(before.spentOn, r.spentOn);
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		db.inTransaction(tx -> {
			if (rowChanged) {
				tx.update(PreparedSql.of("update time_entries set project_id = ?, user_id = ?, issue_id = ?, hours = ?, comments = ?,"
						+ " activity_id = ?, spent_on = ?, tyear = ?, tmonth = ?, tweek = ?, updated_on = ? where id = ?", r.projectId, r.userId,
						nullable(r.issueId), java.math.BigDecimal.valueOf((Double) r.hours), str(r.comments), r.activityId, r.spentOn, r.spentOn.getYear(),
						r.spentOn.getMonthValue(), r.spentOn.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR), now, id));
			}
			for (CustomField cf : customFields()) {
				if (!oldCustom.containsKey(cf.id())) {
					String v = r.custom.containsKey(cf.id()) ? r.custom.get(cf.id()) : cf.defaultValue();
					tx.insertAndGetKey(PreparedSql.of("insert into custom_values (customized_type, customized_id, custom_field_id, `value`)"
							+ " values ('TimeEntry', ?, ?, ?)", id, cf.id(), str(v)));
				} else if (!Objects.equals(oldCustom.get(cf.id()), r.custom.get(cf.id()))) {
					tx.update(PreparedSql.of("update custom_values set `value` = ? where customized_type = 'TimeEntry' and customized_id = ?"
							+ " and custom_field_id = ?", str(r.custom.get(cf.id())), id, cf.id()));
				}
			}
			return null;
		});
	}

	/** {@code DELETE /time_entries/{id}}: all of them editable by the user, or none is deleted. */
	public void delete(List<Long> ids, UserAccount user) {
		AccessControl access = AccessControl.forUser(db, user);
		List<Rec> recs = new ArrayList<>();
		for (long id : ids) {
			load(id).ifPresent(recs::add);
		}
		if (recs.isEmpty()) {
			throw new NotFoundException("time entries");
		}
		for (Rec r : recs) {
			if (!editableBy(access, user, r)) {
				throw new ForbiddenException();
			}
		}
		db.inTransaction(tx -> {
			for (Rec r : recs) {
				tx.update(PreparedSql.of("delete from custom_values where customized_type = 'TimeEntry' and customized_id = ?", r.id));
				tx.update(PreparedSql.of("delete from time_entries where id = ?", r.id));
			}
			return null;
		});
	}

	/** TimeEntry#editable_by?. */
	private static boolean editableBy(AccessControl access, UserAccount user, Rec r) {
		return access.timeEntryVisible(r.projectId, r.userId) && ((Objects.equals(r.userId, user.id())
				&& access.allowedTo("edit_own_time_entries", r.projectId)) || access.allowedTo("edit_time_entries", r.projectId));
	}

	/** Whether the user may edit / delete an entry (the list's actions). */
	public boolean editable(long id, UserAccount user) {
		return user != null && load(id).map(r -> editableBy(AccessControl.forUser(db, user), user, r)).orElse(false);
	}

	private Optional<Rec> load(long id) {
		Optional<Rec> rec = db.queryOne(PreparedSql.of("select id, project_id, issue_id, user_id, author_id, activity_id, hours, comments,"
				+ " spent_on, created_on from time_entries where id = ?", id), x -> {
					Rec r = new Rec();
					r.id = x.getLong("id");
					r.projectId = x.getLong("project_id");
					r.issueId = x.getNullableLong("issue_id");
					r.userId = x.getLong("user_id");
					r.authorId = x.getNullableLong("author_id");
					r.activityId = x.getLong("activity_id");
					r.hours = x.getDouble("hours");
					r.comments = x.getString("comments");
					r.spentOn = x.getLocalDate("spent_on");
					r.createdOn = x.getInstant("created_on");
					return r;
				});
		rec.ifPresent(r -> db.queryList(PreparedSql.of("select custom_field_id, `value` from custom_values where customized_type = 'TimeEntry'"
				+ " and customized_id = ? order by id", id), x -> new Object[] { x.getLong(1), x.getString(2) })
				.forEach(o -> r.custom.put((Long) o[0], (String) o[1])));
		return rec;
	}

	private static Rec copy(Rec r) {
		Rec c = new Rec();
		c.id = r.id;
		c.projectId = r.projectId;
		c.issueId = r.issueId;
		c.userId = r.userId;
		c.authorId = r.authorId;
		c.activityId = r.activityId;
		c.hours = r.hours;
		c.comments = r.comments;
		c.spentOn = r.spentOn;
		return c;
	}

	/** safe_attributes= with the checks of the issue and the user. */
	private void safeAttributes(Rec r, Map<String, Object> p, UserAccount user, AccessControl access) {
		boolean projectGiven = present(p.get("project_id"));
		if (p.containsKey("project_id")) {
			Long pid = present(p.get("project_id")) ? resolveProject(String.valueOf(p.get("project_id"))) : null;
			if (!Objects.equals(pid, r.projectId)) {
				r.changed.add("project_id");
			}
			r.projectId = pid;
		}
		if (p.containsKey("issue_id")) {
			Long iid = present(p.get("issue_id")) ? toI(String.valueOf(p.get("issue_id"))) : null;
			boolean changed = !Objects.equals(iid, r.issueId);
			r.issueId = iid;
			if (changed) {
				r.changed.add("issue_id");
				Optional<Long> issueProject = iid == null ? Optional.empty()
						: db.queryOne(PreparedSql.of("select project_id from issues where id = ?", iid), x -> x.getLong(1));
				if (issueProject.isPresent()) {
					boolean visible = db.queryOne(SqlFragment.join("AND", List.of(access.issueVisibleCondition(), SqlFragment.of("issues.id = ?", iid)))
							.toSql("select count(*) from issues join projects on projects.id = issues.project_id where"), x -> x.getLong(1))
							.orElse(0L) > 0;
					if (visible && access.allowedTo("log_time", issueProject.get())) {
						if (!projectGiven && !issueProject.get().equals(r.projectId)) {
							r.projectId = issueProject.get();
						}
						r.invalidIssue = false;
					} else {
						r.invalidIssue = true;
					}
				}
			}
		}
		if (p.containsKey("user_id")) {
			Long uid = present(p.get("user_id")) ? toI(String.valueOf(p.get("user_id"))) : null;
			if (!Objects.equals(uid, r.userId)) {
				r.changed.add("user_id");
			}
			r.userId = uid;
		}
		if (r.changed.contains("user_id") && r.userId != null && !r.userId.equals(r.authorId)
				&& (r.projectId == null || !access.allowedTo("log_time_for_other_users", r.projectId))) {
			r.invalidUser = true;
		} else {
			r.invalidUser = false;
		}
		if (p.containsKey("activity_id")) {
			Long aid = present(p.get("activity_id")) ? toI(String.valueOf(p.get("activity_id"))) : null;
			if (!Objects.equals(aid, r.activityId)) {
				r.changed.add("activity_id");
			}
			r.activityId = aid;
		}
		if (p.containsKey("hours")) {
			String h = p.get("hours") == null ? "" : String.valueOf(p.get("hours"));
			Object v = h.isBlank() ? null : Optional.<Object>ofNullable(toHours(h)).orElse(h);
			if (!Objects.equals(v, r.hours)) {
				r.changed.add("hours");
			}
			r.hours = v;
		}
		if (p.containsKey("comments")) {
			String c = p.get("comments") == null ? null : String.valueOf(p.get("comments"));
			if (!Objects.equals(c, r.comments)) {
				r.changed.add("comments");
			}
			r.comments = c;
		}
		if (p.containsKey("spent_on")) {
			String s = p.get("spent_on") == null ? "" : String.valueOf(p.get("spent_on")).strip();
			LocalDate d = null;
			if (!s.isEmpty()) {
				try {
					d = LocalDate.parse(s);
				} catch (DateTimeParseException e) {
					r.spentOnRaw = s;
				}
			}
			if (!Objects.equals(d, r.spentOn)) {
				r.changed.add("spent_on");
			}
			r.spentOn = d;
		}
		if (p.get("custom_field_values") instanceof Map<?, ?> cfv) {
			for (CustomField cf : customFields()) {
				Object v = cfv.get(String.valueOf(cf.id()));
				if (cfv.containsKey(String.valueOf(cf.id()))) {
					r.custom.put(cf.id(), v == null ? "" : String.valueOf(v));
				}
			}
		}
	}

	private Long resolveProject(String key) {
		return new ProjectRepository(db).find(key).map(Project::id).orElse(null);
	}

	/**
	 * TimeEntry validations (field: message key), in Rails' order: the presences, the required
	 * fields, the numericality of hours, the length of comments, the date, then
	 * {@code validate_time_entry}. A second message of a field has the key "field#2"
	 * ({@code ErrorMessages} drops the suffix).
	 */
	private void validate(Rec r, UserAccount user, AccessControl access, boolean isNew) {
		ValidationException.Collector e = new ValidationException.Collector();
		if (r.userId == null) {
			e.add("user_id", "error.blank");
		}
		if (r.activityId == null) {
			e.add("activity_id", "error.blank");
		}
		if (r.projectId == null) {
			e.add("project_id", "error.blank");
		}
		if (r.hours == null) {
			e.add("hours", "error.blank");
		}
		// a text that is not a date: blank as well when Rails' date cast gives nil
		if (r.spentOn == null && (r.spentOnRaw == null || dateCastNil(r.spentOnRaw))) {
			e.add("spent_on", "error.blank");
		}
		List<String> required = settings.getStringList("timelog_required_fields", List.of());
		if (required.contains("issue_id") && r.issueId == null) {
			e.add("issue_id", "error.blank");
		}
		if (required.contains("comments") && (r.comments == null || r.comments.isBlank())) {
			e.add("comments", "error.blank");
		}
		if (r.hours instanceof String) {
			e.add("hours", "error.invalid");
		}
		if (r.comments != null && r.comments.length() > 1024) {
			e.add("comments", "error.tooLong");
		}
		if (r.spentOnRaw != null) {
			// validates :spent_on, :date => true
			e.add(dateCastNil(r.spentOnRaw) ? "spent_on#2" : "spent_on", "error.notADate");
		}
		if (r.hours instanceof Double h) {
			if (h < 0) {
				e.add("hours", "error.invalid");
			}
			if (h == 0.0 && r.changed.contains("hours") && !"1".equals(settings.raw("timelog_accept_0_hours").orElse("1"))) {
				e.add("hours", "error.invalid");
			}
			double max = toF(settings.raw("timelog_max_hours_per_day").orElse("999"));
			if (r.changed.contains("hours") && max > 0.0 && r.userId != null && r.spentOn != null) {
				double logged = db.queryOne(PreparedSql.of("select sum(hours) from time_entries where user_id = ? and spent_on = ? and id <> ?",
						r.userId, r.spentOn, r.id == null ? -1L : r.id), x -> x.getDouble(1)).orElse(0.0);
				if (logged + h > max) {
					e.add("base", "error.timelog.maxHours");
				}
			}
		}
		if (r.projectId == null) {
			e.add("project_id#2", "error.invalid"); // project.nil?: after "cannot be blank"
		} else if (!new ProjectRepository(db).findById(r.projectId).isPresent()) {
			e.add("project_id", "error.invalid");
		}
		if (r.invalidUser || (r.changed.contains("user_id") && r.userId != null && !r.userId.equals(r.authorId)
				&& (r.projectId == null || assignableUsers(r.projectId, user).stream().noneMatch(o -> o.id() == r.userId)))) {
			e.add("user_id", "error.invalid");
		}
		if (r.issueId != null) {
			Optional<Long> issueProject = db.queryOne(PreparedSql.of("select project_id from issues where id = ?", r.issueId), x -> x.getLong(1));
			if (issueProject.isEmpty() || !issueProject.get().equals(r.projectId) || r.invalidIssue) {
				e.add("issue_id", "error.invalid");
			}
		}
		if (r.changed.contains("activity_id") && r.projectId != null && r.activityId != null
				&& activities(r.projectId).stream().noneMatch(a -> a.id() == r.activityId)) {
			e.add("activity_id", "error.inclusion");
		}
		if (r.spentOn != null && r.changed.contains("spent_on") && r.userId != null
				&& !"1".equals(settings.raw("timelog_accept_future_dates").orElse("1"))) {
			LocalDate today = LocalDate.now(clock.withZone(QueryContext.of(db, settings, user, null, clock).zone()));
			if (r.spentOn.isAfter(today)) {
				e.add("base", "error.timelog.futureDate");
			}
		}
		if (!"1".equals(settings.raw("timelog_accept_closed_issues").orElse("1")) && r.issueId != null) {
			boolean closed = db.queryOne(PreparedSql.of("select s.is_closed from issues i join issue_statuses s on s.id = i.status_id"
					+ " where i.id = ?", r.issueId), x -> x.getBoolean(1)).orElse(false);
			if (closed) {
				e.add("base", "error.timelog.closedIssue");
			}
		}
		for (CustomField cf : customFields()) {
			if (!isNew && !r.custom.containsKey(cf.id())) {
				continue;
			}
			String v = r.custom.containsKey(cf.id()) ? r.custom.get(cf.id()) : cf.defaultValue();
			if (cf.required() && (v == null || v.isBlank())) {
				e.add("custom_field_values." + cf.id(), "error.blank");
			} else if (v != null && !v.isBlank() && "list".equals(cf.format()) && !cf.possibleValues().contains(v)) {
				e.add("custom_field_values." + cf.id(), "error.inclusion");
			}
		}
		e.throwIfAny();
	}

	// ---- helpers ------------------------------------------------------------------------------

	/**
	 * Whether Rails' date cast of a text that is not "YYYY-MM-DD" gives nil: year, month and day of
	 * no such date, or a text with no number ({@code Date._parse} finds no date); other texts are
	 * taken as some date (an approximation of {@code Date._parse}).
	 */
	static boolean dateCastNil(String raw) {
		Matcher m = Pattern.compile("\\A\\s*(\\d{4})[-/.](\\d{1,2})[-/.](\\d{1,2})\\s*\\z").matcher(raw);
		if (m.matches()) {
			try {
				LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
				return false;
			} catch (java.time.DateTimeException e) {
				return true;
			}
		}
		return !raw.matches("(?s).*\\d.*");
	}

	/** String#to_hours: "1.5", "1,5", "1h", "1:30", "1h30", "90m", "1 hour 30 min"; null when not readable. */
	public static Double toHours(String value) {
		String s = value.strip();
		Matcher m = Pattern.compile("^(\\d+([.,]\\d+)?)h?$").matcher(s);
		if (m.find()) {
			s = m.group(1);
		} else {
			Matcher c = Pattern.compile("^(\\d+):(\\d+)$").matcher(s);
			if (c.find()) {
				s = String.valueOf(Integer.parseInt(c.group(1)) + Integer.parseInt(c.group(2)) / 60.0);
			} else {
				Matcher hm = Pattern.compile("^((\\d+)\\s*(h|hours?))?\\s*((\\d+)\\s*(m|min)?)?$", Pattern.CASE_INSENSITIVE).matcher(s);
				if (hm.find() && (hm.group(1) != null || hm.group(4) != null)) {
					int hours = hm.group(2) == null ? 0 : Integer.parseInt(hm.group(2));
					int minutes = hm.group(5) == null ? 0 : Integer.parseInt(hm.group(5));
					s = String.valueOf(hours + minutes / 60.0);
				}
			}
		}
		s = s.replace(',', '.');
		try {
			if (!s.matches("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?|[+-]?0[xX][0-9a-fA-F]+")) {
				return null;
			}
			return s.toLowerCase(java.util.Locale.ROOT).contains("x") ? (double) Long.decode(s) : Double.parseDouble(s);
		} catch (NumberFormatException ex) {
			return null;
		}
	}

	/** Hours as the setting {@code timespan_format} shows them ("1.50" or "1:30"). */
	public String formatHours(double hours) {
		return IssueDetailService.formatHours(hours, IssueDetailService.minutesFormat(settings));
	}

	private static boolean present(Object v) {
		return v != null && !String.valueOf(v).isBlank();
	}

	private static long toI(String s) {
		Matcher m = Pattern.compile("^\\s*[-+]?\\d+").matcher(s == null ? "" : s);
		return m.find() ? Long.parseLong(m.group().strip().replace("+", "")) : 0;
	}

	private static double toF(String s) {
		Matcher m = Pattern.compile("^\\s*[+-]?(\\d+(\\.\\d*)?|\\.\\d+)").matcher(s == null ? "" : s);
		return m.find() ? Double.parseDouble(m.group().strip()) : 0;
	}

	private static Object nullable(Long v) {
		return v == null ? BindValue.ofNull(java.sql.Types.INTEGER) : v;
	}

	private static Object str(String v) {
		return v == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : v;
	}

}
