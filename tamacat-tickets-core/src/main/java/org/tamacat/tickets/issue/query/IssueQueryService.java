/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.query;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.issue.query.IssueQuery.Filter;
import org.tamacat.tickets.issue.query.IssueQuery.Sort;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserNames;

/**
 * Runs an {@link IssueQuery} like Redmine's {@code IssueQuery#issues} / {@code #issue_count}
 * (T-104): only visible issues ({@code Issue.visible}), the project (and its subprojects as
 * {@code display_subprojects_issues} / the subproject filter say), the filters with Redmine's
 * operators, the sort criteria followed by {@code issues.id DESC}, and a page.
 * <p>
 * Supported filters: status, tracker, priority, author, assignee, version, category, private,
 * project, subproject, subject, start / due / created / updated / closed dates, done ratio,
 * estimated hours. Others (custom fields, relations, watchers, history operators) raise
 * {@link UnsupportedFilterException} for now (T-205).
 * <p>
 * Text matching is case-insensitive through {@code lower()} (MySQL's collation also ignores
 * accents; {@code lower()} does not).
 */
public final class IssueQueryService {

	/** One row of the list. */
	public record Row(long id, long projectId, String projectName, String projectIdentifier, long trackerId, String trackerName,
			long statusId, String statusName, boolean statusClosed, long priorityId, String priorityName, String subject,
			Long assignedToId, String assignedToName, Long authorId, String authorName, Long fixedVersionId, String fixedVersionName,
			Long categoryId, String categoryName, LocalDate startDate, LocalDate dueDate, Integer doneRatio, BigDecimal estimatedHours,
			boolean isPrivate, Long parentId, Instant createdOn, Instant updatedOn, Instant closedOn) {
	}

	public record Result(List<Row> issues, long total, int page, int perPage) {
	}

	/** A filter or operator this implementation does not handle (yet). */
	public static final class UnsupportedFilterException extends RuntimeException {
		private static final long serialVersionUID = 1L;

		public UnsupportedFilterException(String message) {
			super(message);
		}
	}

	enum Type { LIST, LIST_OPTIONAL, STATUS, TEXT, DATE, INTEGER, HOUR, WATCHER, UPDATED_BY }

	/** Field -> (column, type). */
	private record FieldDef(String column, Type type) {
	}

	private static final Map<String, FieldDef> FIELDS = Map.ofEntries(
			Map.entry("status_id", new FieldDef("issues.status_id", Type.STATUS)),
			Map.entry("tracker_id", new FieldDef("issues.tracker_id", Type.LIST)),
			Map.entry("priority_id", new FieldDef("issues.priority_id", Type.LIST)),
			Map.entry("author_id", new FieldDef("issues.author_id", Type.LIST)),
			Map.entry("assigned_to_id", new FieldDef("issues.assigned_to_id", Type.LIST_OPTIONAL)),
			Map.entry("fixed_version_id", new FieldDef("issues.fixed_version_id", Type.LIST_OPTIONAL)),
			Map.entry("category_id", new FieldDef("issues.category_id", Type.LIST_OPTIONAL)),
			Map.entry("is_private", new FieldDef("issues.is_private", Type.LIST)),
			Map.entry("project_id", new FieldDef("issues.project_id", Type.LIST)),
			Map.entry("project.status", new FieldDef("projects.status", Type.LIST)),
			Map.entry("watcher_id", new FieldDef("watchers.user_id", Type.WATCHER)),
			Map.entry("updated_by", new FieldDef("journals.user_id", Type.UPDATED_BY)),
			Map.entry("subject", new FieldDef("issues.subject", Type.TEXT)),
			Map.entry("start_date", new FieldDef("issues.start_date", Type.DATE)),
			Map.entry("due_date", new FieldDef("issues.due_date", Type.DATE)),
			Map.entry("created_on", new FieldDef("issues.created_on", Type.DATE)),
			Map.entry("updated_on", new FieldDef("issues.updated_on", Type.DATE)),
			Map.entry("closed_on", new FieldDef("issues.closed_on", Type.DATE)),
			Map.entry("done_ratio", new FieldDef("issues.done_ratio", Type.INTEGER)),
			Map.entry("estimated_hours", new FieldDef("issues.estimated_hours", Type.HOUR)));

	/** Sortable columns: the SQL expressions (Redmine's {@code QueryColumn#sortable}). */
	private static final Map<String, List<String>> SORTS = Map.ofEntries(
			Map.entry("id", List.of("issues.id")),
			Map.entry("project", List.of("projects.name")),
			Map.entry("tracker", List.of("trackers.position")),
			Map.entry("parent", List.of("issues.root_id", "issues.lft ASC")),
			Map.entry("status", List.of("issue_statuses.position")),
			Map.entry("priority", List.of("enumerations.position")),
			Map.entry("subject", List.of("lower(issues.subject)")),
			Map.entry("author", List.of("authors.id")), // by user_format: see sortable(String, UserNames)
			Map.entry("assigned_to", List.of("users.id")),
			Map.entry("updated_on", List.of("issues.updated_on")),
			Map.entry("category", List.of("lower(issue_categories.name)")),
			Map.entry("fixed_version", List.of("(CASE WHEN versions.effective_date IS NULL THEN 1 ELSE 0 END)",
					"versions.effective_date", "lower(versions.name)", "versions.id")),
			Map.entry("start_date", List.of("issues.start_date")),
			Map.entry("due_date", List.of("issues.due_date")),
			Map.entry("estimated_hours", List.of("issues.estimated_hours")),
			Map.entry("done_ratio", List.of("issues.done_ratio")),
			Map.entry("created_on", List.of("issues.created_on")),
			Map.entry("closed_on", List.of("issues.closed_on")),
			Map.entry("is_private", List.of("issues.is_private")));

	/** A column's expressions; users by the fields of {@code user_format} ({@code User.fields_for_order_statement}). */
	private static List<String> sortable(String column, UserNames names) {
		return switch (column) {
			case "author" -> names.orderIgnoreCase("authors");
			case "assigned_to" -> names.orderIgnoreCase("users");
			default -> SORTS.get(column);
		};
	}

	private static final String FROM = " from issues"
			+ " join issue_statuses on issue_statuses.id = issues.status_id"
			+ " join projects on projects.id = issues.project_id"
			+ " left join trackers on trackers.id = issues.tracker_id"
			+ " left join enumerations on enumerations.id = issues.priority_id"
			+ " left join users on users.id = issues.assigned_to_id"
			+ " left join users authors on authors.id = issues.author_id"
			+ " left join versions on versions.id = issues.fixed_version_id"
			+ " left join issue_categories on issue_categories.id = issues.category_id";

	private static final String COLUMNS = "issues.id, issues.project_id, projects.name project_name, projects.identifier,"
			+ " issues.tracker_id, trackers.name tracker_name, issues.status_id, issue_statuses.name status_name,"
			+ " issue_statuses.is_closed, issues.priority_id, enumerations.name priority_name, issues.subject,"
			+ " issues.assigned_to_id, users.type assignee_type, users.firstname assignee_first, users.lastname assignee_last,"
			+ " users.login assignee_login, issues.author_id, authors.firstname author_first, authors.lastname author_last,"
			+ " authors.login author_login, issues.fixed_version_id, versions.name version_name, issues.category_id,"
			+ " issue_categories.name category_name, issues.start_date, issues.due_date, issues.done_ratio, issues.estimated_hours,"
			+ " issues.is_private, issues.parent_id, issues.created_on, issues.updated_on, issues.closed_on";

	private final Database db;
	private final SettingsRepository settings;

	public IssueQueryService(Database db, SettingsRepository settings) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
	}

	/** The page of issues and the total count. */
	public Result run(IssueQuery query, AccessControl access, QueryContext ctx) {
		return run(query, access, ctx, (long) (query.page() - 1) * query.perPage(), query.perPage());
	}

	/** The issues from {@code offset} (any number, as the REST API's offset / limit) and the total count. */
	public Result run(IssueQuery query, AccessControl access, QueryContext ctx, long offset, int limit) {
		UserNames names = UserNames.of(db);
		touchPreferences(ctx);
		SqlFragment where = where(query, access, ctx);
		long total = db.queryOne(where.toSql("select count(*)" + FROM + " where"), r -> r.getLong(1)).orElse(0L);
		PreparedSql sql = where.toSql("select " + COLUMNS + FROM + " where").append("order by " + orderBy(query, ctx, names))
				.append("limit ? offset ?", limit, offset);
		List<Row> rows = db.queryList(sql, r -> row(r, names));
		return new Result(rows, total, query.page(), query.perPage());
	}

	/** Issues for a condition (which must include the visibility condition), with this ORDER BY. */
	public List<Row> rows(SqlFragment where, String orderBy) {
		UserNames names = UserNames.of(db);
		return db.queryList(where.toSql("select " + COLUMNS + FROM + " where").append("order by " + orderBy), r -> row(r, names));
	}

	/**
	 * {@code CalendarsController#show}: the query's issues starting or due between the two dates
	 * ({@code (start_date BETWEEN ? AND ?) OR (due_date BETWEEN ? AND ?)}), without grouping and
	 * sorted by the default {@code issues.id DESC}. Nothing for an invalid query (shown with its errors).
	 */
	public List<Row> startingOrDue(IssueQuery query, AccessControl access, QueryContext ctx, LocalDate from, LocalDate to) {
		touchPreferences(ctx);
		SqlFragment where = SqlFragment.join("AND", List.of(where(query, access, ctx), SqlFragment.of(
				"((issues.start_date BETWEEN ? AND ?) OR (issues.due_date BETWEEN ? AND ?))", from, to, from, to)));
		return rows(where, "issues.id DESC");
	}

	/**
	 * {@code Gantt#issues}: the query's issues by {@code projects.lft, issues.id}, at most
	 * {@code limit} (none when null).
	 */
	public List<Row> ganttIssues(IssueQuery query, AccessControl access, QueryContext ctx, Integer limit) {
		UserNames names = UserNames.of(db);
		touchPreferences(ctx);
		PreparedSql sql = where(query, access, ctx).toSql("select " + COLUMNS + FROM + " where").append("order by projects.lft ASC, issues.id ASC");
		if (limit != null) {
			sql = sql.append("limit ?", limit);
		}
		return db.queryList(sql, r -> row(r, names));
	}

	/** All matching ids in order (tests, exports). */
	public List<Long> ids(IssueQuery query, AccessControl access, QueryContext ctx) {
		UserNames names = UserNames.of(db);
		touchPreferences(ctx);
		return db.queryList(where(query, access, ctx).toSql("select issues.id" + FROM + " where")
				.append("order by " + orderBy(query, ctx, names)), r -> r.getLong(1));
	}

	/**
	 * Redmine reads {@code User.current.time_zone} when it lists issues (the groupable timestamp
	 * columns), and {@code User#pref} saves the preferences row of a user who has none.
	 */
	private void touchPreferences(QueryContext ctx) {
		if (ctx.userId() != null) {
			new org.tamacat.tickets.user.AccountService(db, settings, java.time.Clock.systemUTC()).ensurePreferences(ctx.userId());
		}
	}

	/** The filter types {@code validate_query_filters} checks. */
	private static final Map<String, String> VALUE_TYPES = Map.ofEntries(Map.entry("done_ratio", "integer"),
			Map.entry("issue_id", "integer"), Map.entry("estimated_hours", "hour"), Map.entry("spent_time", "hour"),
			Map.entry("start_date", "date"), Map.entry("due_date", "date"), Map.entry("created_on", "date"),
			Map.entry("updated_on", "date"), Map.entry("closed_on", "date"), Map.entry("fixed_version.due_date", "date"));
	private static final Set<String> NO_VALUE_OPERATORS = Set.of("o", "c", "!*", "*", "nd", "t", "ld", "nw", "w", "lw", "l2w", "nm", "m",
			"lm", "y", "*o", "!o");
	private static final Pattern DATE_VALUE = Pattern.compile("\\A\\d{4}-\\d{2}-\\d{2}(T\\d{2}((:)?\\d{2}){0,2}(Z|\\d{2}:?\\d{2})?)?\\z");

	/** {@code Query#validate_query_filters}: the fields whose values are invalid or missing. */
	public Map<String, String> validate(List<Filter> filters, Long projectId, AccessControl access) {
		return validate(filters, new IssueFilterSql(db, access, null, projectId));
	}

	private Map<String, String> validate(List<Filter> filters, IssueFilterSql more) {
		Map<String, String> errors = new java.util.LinkedHashMap<>();
		java.util.Map<String, String> cfTypes = null;
		for (Filter f : filters) {
			String type = VALUE_TYPES.get(f.field());
			if (type == null && f.field().matches("cf_\\d+")) {
				if (cfTypes == null) {
					cfTypes = new java.util.HashMap<>();
					for (var cf : more.filterableCustomFields()) {
						cfTypes.put("cf_" + cf.id(), IssueFilterSql.filterType(cf));
					}
				}
				type = cfTypes.get(f.field());
			}
			List<String> v = f.values();
			String op = f.operator();
			boolean invalid = false;
			if (type != null) {
				switch (type) {
					case "integer" -> invalid = v.stream().anyMatch(x -> x != null && !x.isBlank() && !x.matches("[+-]?\\d+(,[+-]?\\d+)*"));
					case "float" -> invalid = v.stream().anyMatch(x -> x != null && !x.isBlank() && !x.matches("[+-]?\\d+(\\.\\d*)?"));
					case "hour" -> {
						if (op.equals("><")) {
							invalid = !v.stream().allMatch(x -> x != null && !x.isBlank()
									&& org.tamacat.tickets.timelog.TimeEntryService.toHours(x) != null);
						} else if (Set.of("=", ">=", "<=").contains(op)) {
							invalid = v.stream().anyMatch(x -> x != null && !x.isBlank()
									&& org.tamacat.tickets.timelog.TimeEntryService.toHours(x) == null);
						}
					}
					case "date" -> {
						if (Set.of("=", ">=", "<=", "><").contains(op)) {
							invalid = v.stream().anyMatch(x -> x != null && !x.isBlank() && (!DATE_VALUE.matcher(x).find() || parse(List.of(x), 0) == null));
						} else if (Set.of(">t-", "<t-", "t-", ">t+", "<t+", "t+", "><t+", "><t-").contains(op)) {
							invalid = v.stream().anyMatch(x -> x != null && !x.isBlank() && !x.matches("\\d+"));
						}
					}
					default -> {
					}
				}
			}
			if (invalid) {
				errors.put(f.field(), "error.invalid");
			}
			boolean present = !v.isEmpty() && v.get(0) != null && !v.get(0).isBlank();
			if (!present && !NO_VALUE_OPERATORS.contains(op)) {
				errors.putIfAbsent(f.field(), "error.blank");
			}
		}
		return errors;
	}

	SqlFragment where(IssueQuery query, AccessControl access, QueryContext ctx) {
		List<SqlFragment> parts = new ArrayList<>();
		parts.add(access.issueVisibleCondition());
		Filter subproject = null;
		IssueFilterSql more = new IssueFilterSql(db, access, ctx, query.projectId());
		boolean valid = validate(query.filters(), more).isEmpty();
		for (Filter f : query.filters()) {
			if (f.field().equals("subproject_id")) {
				subproject = f;
				continue;
			}
			if (!valid) {
				continue; // Query#statement: the filters apply only to a valid query
			}
			SqlFragment s = f.field().equals("any_searchable") ? anySearchable(query, f, access, ctx) : filter(f, ctx, access, more);
			if (s != null) {
				parts.add(s);
			}
		}
		SqlFragment projectStatement = projectStatement(query.projectId(), subproject);
		if (projectStatement != null) {
			parts.add(projectStatement);
		}
		return SqlFragment.join("AND", parts);
	}

	// ---- project ---------------------------------------------------------------------------

	/** Redmine's {@code Query#project_statement}. */
	/** Query#project_statement (also for time entries). */
	public SqlFragment projectStatement(Long projectId, Filter subproject) {
		if (projectId == null) {
			return null;
		}
		Project p = new ProjectRepository(db).findById(projectId).orElseThrow();
		List<Long> descendants = db.queryList(PreparedSql.of("select id from projects where lft > ? and rgt < ? and status <> ?",
				p.lft(), p.rgt(), AccessControl.PROJECT_ARCHIVED), r -> r.getLong(1));
		SqlFragment tree = SqlFragment.of("projects.lft >= ? AND projects.rgt <= ?", p.lft(), p.rgt());
		if (descendants.isEmpty()) {
			return SqlFragment.of("projects.id = ?", p.id());
		}
		if (subproject != null && !subproject.values().isEmpty()) {
			List<Long> selected = longs(subproject.values());
			switch (subproject.operator()) {
				case "=" -> {
					Set<Long> ids = new LinkedHashSet<>();
					ids.add(p.id());
					ids.addAll(selected);
					return SqlFragment.in("projects.id", ids);
				}
				case "!" -> {
					Set<Long> ids = new LinkedHashSet<>();
					ids.add(p.id());
					ids.addAll(descendants);
					ids.removeAll(selected);
					return SqlFragment.in("projects.id", ids);
				}
				case "!*" -> {
					return SqlFragment.of("projects.id = ?", p.id());
				}
				default -> {
					return tree;
				}
			}
		}
		if (subproject != null && "!*".equals(subproject.operator())) {
			return SqlFragment.of("projects.id = ?", p.id());
		}
		if (subproject != null) {
			return tree;
		}
		return settings.getInt("display_subprojects_issues", 1) == 1 ? tree : SqlFragment.of("projects.id = ?", p.id());
	}

	// ---- filters ---------------------------------------------------------------------------

	/**
	 * {@code sql_for_any_searchable_field}: the issues the search finds (T-207), in the query's
	 * projects (or those of its project filter) where the user may view issues; {@code ~} all words,
	 * {@code *~} any word, {@code !~} the issues it does not find.
	 */
	private SqlFragment anySearchable(IssueQuery query, Filter f, AccessControl access, QueryContext ctx) {
		if (f.values().isEmpty() || f.values().get(0) == null) {
			return null;
		}
		String question = f.values().get(0);
		SqlFragment allowed = access.projectCondition("view_issues");
		List<Long> projects = null;
		Filter projectFilter = query.filters().stream().filter(x -> x.field().equals("project_id")).findFirst().orElse(null);
		if (query.projectId() != null) {
			Filter subproject = query.filters().stream().filter(x -> x.field().equals("subproject_id")).findFirst().orElse(null);
			projects = db.queryList(allowed.and(projectStatement(query.projectId(), subproject)).toSql("select projects.id from projects where"),
					r -> r.getLong(1));
		} else if (projectFilter != null) {
			List<String> values = projectFilter.values();
			String first = values.isEmpty() ? "" : values.get(0);
			List<String> ids = switch (first) {
				case "mine" -> access.memberProjectIds().stream().map(String::valueOf).toList();
				case "bookmarks" -> new org.tamacat.tickets.search.SearchService(db, settings, null).bookmarks(ctx.userId()).stream()
						.map(String::valueOf).toList();
				default -> values;
			};
			SqlFragment byFilter = switch (projectFilter.operator()) {
				case "*" -> SqlFragment.of("projects.id IS NOT NULL");
				case "!*" -> SqlFragment.of("projects.id IS NULL");
				default -> listFilter("projects.id", projectFilter.operator(), new ArrayList<>(ids), projectFilter);
			};
			projects = db.queryList(allowed.and(byFilter).toSql("select projects.id from projects where"), r -> r.getLong(1));
		}
		boolean allWords = f.operator().equals("~");
		boolean openIssues = query.filters().stream().anyMatch(x -> x.field().equals("status_id") && x.operator().equals("o"));
		List<Long> ids = new org.tamacat.tickets.search.SearchService(db, settings, null).issueIds(question, projects, allWords, openIssues,
				ctx.userId(), access);
		if (ids.isEmpty()) {
			return SqlFragment.of(f.operator().equals("!~") ? "1=1" : "1=0");
		}
		SqlFragment in = SqlFragment.in("issues.id", ids);
		return f.operator().equals("!~") ? new SqlFragment("issues.id NOT IN" + in.sql().substring("issues.id IN".length()), in.args()) : in;
	}

	private SqlFragment filter(Filter f, QueryContext ctx, AccessControl access, IssueFilterSql more) {
		FieldDef def = FIELDS.get(f.field());
		if (def == null && !IssueFilterSql.handles(f.field())) {
			throw new UnsupportedFilterException("filter " + f.field());
		}
		List<String> v = new ArrayList<>(f.values());
		// Redmine skips a filter without values (status "o" is stored with [""])
		if (v.isEmpty()) {
			return null;
		}
		if (Set.of("assigned_to_id", "author_id", "watcher_id", "updated_by", "last_updated_by").contains(f.field())) {
			if (v.remove("me")) {
				if (ctx.userId() != null) {
					v.add(String.valueOf(ctx.userId()));
					if (f.field().equals("assigned_to_id") || f.field().equals("watcher_id")) {
						ctx.groupIds().forEach(g -> v.add(String.valueOf(g)));
					}
				} else {
					v.add("0");
				}
			}
		}
		if (f.field().equals("project_id") && v.remove("mine")) {
			access.memberProjectIds().forEach(id -> v.add(String.valueOf(id)));
		}
		if (f.field().equals("project_id") && v.remove("bookmarks")) {
			new org.tamacat.tickets.search.SearchService(db, settings, null).bookmarks(ctx.userId()).forEach(id -> v.add(String.valueOf(id)));
		}
		String op = f.operator();
		if (IssueFilterSql.WITH_HISTORY.contains(f.field()) && Set.of("ev", "!ev", "cf").contains(op)) {
			return more.history(f.field(), op, v);
		}
		if (def == null) {
			return more.filter(f, op, v);
		}
		String col = def.column();
		if (f.field().equals("updated_on") && (op.equals("*") || op.equals("!*"))) {
			// sql_for_updated_on_field: updated or never updated
			return SqlFragment.of(op.equals("*") ? "issues.updated_on > issues.created_on" : "issues.updated_on = issues.created_on");
		}
		if (f.field().equals("estimated_hours")) {
			// sql_for_estimated_hours_field: the values as hours ("1:30", "1h30"; nil.to_f is 0)
			List<String> hours = new ArrayList<>();
			for (String x : v) {
				Double h = org.tamacat.tickets.timelog.TimeEntryService.toHours(x);
				hours.add(h == null ? "" : String.valueOf(h));
			}
			v.clear();
			v.addAll(hours);
		}
		return switch (def.type()) {
			case STATUS -> switch (op) {
				case "o" -> SqlFragment.of("issues.status_id IN (SELECT id FROM issue_statuses WHERE is_closed = ?)", false);
				case "c" -> SqlFragment.of("issues.status_id IN (SELECT id FROM issue_statuses WHERE is_closed = ?)", true);
				case "*" -> SqlFragment.of(col + " IS NOT NULL");
				default -> listFilter(col, op, v, f);
			};
			case LIST, LIST_OPTIONAL -> switch (op) {
				case "*" -> SqlFragment.of(col + " IS NOT NULL");
				case "!*" -> SqlFragment.of(col + " IS NULL");
				default -> listFilter(col, op, v, f);
			};
			case TEXT -> textFilter(col, op, v.get(0));
			case DATE -> dateFilter(col, op, v, ctx, f);
			case INTEGER, HOUR -> numberFilter(col, op, v, def.type(), f);
			case WATCHER -> watcherFilter(op, v, ctx, access, f);
			case UPDATED_BY -> updatedByFilter(op, v, access, f);
		};
	}

	static SqlFragment listFilter(String col, String op, List<String> v, Filter f) {
		List<Object> values = new ArrayList<>();
		for (String s : v) {
			values.add(s.matches("-?\\d{1,18}") ? (Object) Long.parseLong(s) : s);
		}
		return switch (op) {
			case "=" -> inValues(col, values);
			case "!" -> values.isEmpty() ? SqlFragment.of("1=1")
					: new SqlFragment("(" + col + " IS NULL OR " + inValues(col, values).sql().replace(" IN (", " NOT IN (") + ")",
							values);
			default -> throw new UnsupportedFilterException("operator " + op + " for " + f.field());
		};
	}

	private static SqlFragment inValues(String col, List<Object> values) {
		if (values.isEmpty()) {
			return SqlFragment.of("1=0");
		}
		return new SqlFragment(col + " IN (" + String.join(", ", java.util.Collections.nCopies(values.size(), "?")) + ")", values);
	}

	/**
	 * Redmine's {@code sql_for_watcher_id_field}: "me" (the user, its groups, or 0) needs no
	 * permission; other watchers only where the user may view watchers.
	 */
	private static SqlFragment watcherFilter(String op, List<String> v, QueryContext ctx, AccessControl access, Filter f) {
		if (!op.equals("=") && !op.equals("!")) {
			throw new UnsupportedFilterException("operator " + op + " for watcher_id");
		}
		Set<Long> meIds = new LinkedHashSet<>();
		meIds.add(0L);
		if (ctx.userId() != null) {
			meIds.add(ctx.userId());
		}
		meIds.addAll(ctx.groupIds());
		List<Object> me = new ArrayList<>();
		List<Object> others = new ArrayList<>();
		for (Long id : longs(v)) {
			(meIds.contains(id) ? me : others).add(id);
		}
		SqlFragment sub;
		if (!others.isEmpty()) {
			SqlFragment perm = access.projectCondition("view_issue_watchers");
			SqlFragment meIn = inValues("watchers.user_id", me);
			SqlFragment othersIn = inValues("watchers.user_id", others);
			List<Object> args = new ArrayList<>(meIn.args());
			args.addAll(perm.args());
			args.addAll(othersIn.args());
			sub = new SqlFragment("SELECT issues.id FROM issues INNER JOIN watchers ON issues.id = watchers.watchable_id"
					+ " AND watchers.watchable_type = 'Issue' LEFT OUTER JOIN projects ON projects.id = issues.project_id"
					+ " WHERE (" + meIn.sql() + ") OR (" + perm.sql() + " AND " + othersIn.sql() + ")", args);
		} else {
			SqlFragment meIn = inValues("watchers.user_id", me);
			sub = new SqlFragment("SELECT watchers.watchable_id FROM watchers WHERE watchers.watchable_type = 'Issue' AND "
					+ meIn.sql(), meIn.args());
		}
		return new SqlFragment("issues.id " + (op.equals("=") ? "IN" : "NOT IN") + " (" + sub.sql() + ")", sub.args());
	}

	/**
	 * Redmine's {@code sql_for_updated_by_field}: a journal of the issue by one of the users,
	 * whose notes the user may see.
	 */
	private static SqlFragment updatedByFilter(String op, List<String> v, AccessControl access, Filter f) {
		if (!op.equals("=") && !op.equals("!")) {
			throw new UnsupportedFilterException("operator " + op + " for updated_by");
		}
		List<Object> ids = new ArrayList<>(longs(v));
		SqlFragment in = inValues("journals.user_id", ids);
		SqlFragment notes = access.projectCondition("view_private_notes", true);
		Long uid = access.userIdForConditions();
		List<Object> args = new ArrayList<>(in.args());
		args.add(false);
		args.add(uid == null ? -1L : uid);
		args.addAll(notes.args());
		return new SqlFragment((op.equals("!") ? "NOT " : "") + "EXISTS (SELECT 1 FROM journals WHERE journals.journalized_type = 'Issue'"
				+ " AND journals.journalized_id = issues.id AND (" + in.sql() + ") AND (journals.private_notes = ?"
				+ " OR journals.user_id = ? OR (" + notes.sql() + ")))", args);
	}

	/** Redmine's tokenizer: quoted phrases, at least 2 characters (1 for kanji), unique, at most 5. */
	static List<String> tokens(String value) {
		List<String> tokens = new ArrayList<>();
		Matcher m = Pattern.compile("\"[^\"]+\"|[^\\p{Zs}]+").matcher(value == null ? "" : value);
		while (m.find()) {
			String t = m.group().replaceAll("\\A\"\\p{Zs}*|\\p{Zs}*\"\\z", "");
			if (!tokens.contains(t) && (t.codePointCount(0, t.length()) > 1 || t.matches(".*\\p{IsHan}.*"))) {
				tokens.add(t);
			}
		}
		if (tokens.size() > 5) {
			tokens = tokens.subList(0, 5);
		}
		return tokens.isEmpty() ? List.of(value == null ? "" : value) : tokens;
	}

	private static String like(String s) {
		return s.replace("!", "!!").replace("%", "!%").replace("_", "!_").toLowerCase(java.util.Locale.ROOT);
	}

	static SqlFragment textFilter(String col, String op, String value) {
		String lower = "lower(" + col + ")";
		return switch (op) {
			case "*" -> SqlFragment.of(col + " IS NOT NULL AND " + col + " <> ''");
			case "!*" -> SqlFragment.of(col + " IS NULL OR " + col + " = ''");
			case "~", "*~", "!~", "^", "$" -> {
				List<SqlFragment> parts = new ArrayList<>();
				for (String t : tokens(value)) {
					String pattern = switch (op) {
						case "^" -> like(t) + "%";
						case "$" -> "%" + like(t);
						default -> "%" + like(t) + "%";
					};
					parts.add(SqlFragment.of(lower + (op.equals("!~") ? " NOT LIKE ?" : " LIKE ?") + " ESCAPE '!'", pattern));
				}
				String joiner = op.equals("~") || op.equals("!~") ? "AND" : "OR";
				yield SqlFragment.join(joiner, parts);
			}
			default -> throw new UnsupportedFilterException("operator " + op + " for text");
		};
	}

	static SqlFragment numberFilter(String col, String op, List<String> v, Type type, Filter f) {
		return switch (op) {
			case "*" -> SqlFragment.of(col + " IS NOT NULL");
			case "!*" -> SqlFragment.of(col + " IS NULL");
			case "=" -> {
				if (type == Type.INTEGER) {
					List<Object> ints = new ArrayList<>();
					Matcher m = Pattern.compile("[+-]?\\d+").matcher(v.get(0));
					while (m.find()) {
						ints.add(Long.parseLong(m.group()));
					}
					yield ints.isEmpty() ? SqlFragment.of("1=0") : inValues(col, ints);
				}
				double d = toF(v.get(0));
				yield SqlFragment.of(col + " BETWEEN ? AND ?", BigDecimal.valueOf(d - 1e-5), BigDecimal.valueOf(d + 1e-5));
			}
			case ">=" -> SqlFragment.of(col + " >= ?", BigDecimal.valueOf(toF(v.get(0))));
			case "<=" -> SqlFragment.of(col + " <= ?", BigDecimal.valueOf(toF(v.get(0))));
			case "><" -> SqlFragment.of(col + " BETWEEN ? AND ?", BigDecimal.valueOf(toF(v.get(0))),
					BigDecimal.valueOf(toF(v.size() > 1 ? v.get(1) : "")));
			default -> throw new UnsupportedFilterException("operator " + op + " for " + f.field());
		};
	}

	/** Ruby's {@code map(&:to_i)}. */
	static List<Long> longs(List<String> values) {
		List<Long> out = new ArrayList<>();
		for (String s : values) {
			Matcher m = Pattern.compile("^\\s*[+-]?\\d+").matcher(s);
			out.add(m.find() ? Long.parseLong(m.group().strip()) : 0L);
		}
		return out;
	}

	/** Ruby's {@code to_f}: the leading number, else 0. */
	static double toF(String s) {
		Matcher m = Pattern.compile("^\\s*[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?").matcher(s == null ? "" : s);
		double d = m.find() ? Double.parseDouble(m.group().strip()) : 0;
		// "1e400" is infinite: the largest finite value instead (BigDecimal has no infinity)
		if (d > Double.MAX_VALUE / 2) {
			return Double.MAX_VALUE / 2;
		}
		return d < -Double.MAX_VALUE / 2 ? -Double.MAX_VALUE / 2 : d;
	}

	// ---- dates -----------------------------------------------------------------------------

	static SqlFragment dateFilter(String col, String op, List<String> v, QueryContext ctx, Filter f) {
		LocalDate today = ctx.today();
		return switch (op) {
			case "*" -> SqlFragment.of(col + " IS NOT NULL");
			case "!*" -> SqlFragment.of(col + " IS NULL");
			case "=" -> dateClause(col, parse(v, 0), parse(v, 0), ctx);
			case ">=" -> dateClause(col, parse(v, 0), null, ctx);
			case "<=" -> dateClause(col, null, parse(v, 0), ctx);
			case "><" -> dateClause(col, parse(v, 0), parse(v, 1), ctx);
			case "><t-" -> relative(col, -n(v), 0, ctx);
			case ">t-" -> relative(col, -n(v), null, ctx);
			case "<t-" -> relative(col, null, -n(v), ctx);
			case "t-" -> relative(col, -n(v), -n(v), ctx);
			case "><t+" -> relative(col, 0, n(v), ctx);
			case ">t+" -> relative(col, n(v), null, ctx);
			case "<t+" -> relative(col, null, n(v), ctx);
			case "t+" -> relative(col, n(v), n(v), ctx);
			case "t" -> relative(col, 0, 0, ctx);
			case "ld" -> relative(col, -1, -1, ctx);
			case "nd" -> relative(col, 1, 1, ctx);
			case "w" -> relative(col, -daysAgo(ctx), -daysAgo(ctx) + 6, ctx);
			case "lw" -> relative(col, -daysAgo(ctx) - 7, -daysAgo(ctx) - 1, ctx);
			case "l2w" -> relative(col, -daysAgo(ctx) - 14, -daysAgo(ctx) - 1, ctx);
			case "nw" -> relative(col, -daysAgo(ctx) + 7, -daysAgo(ctx) + 13, ctx);
			case "m" -> dateClause(col, today.withDayOfMonth(1), today.withDayOfMonth(today.lengthOfMonth()), ctx);
			case "lm" -> {
				LocalDate d = today.minusMonths(1);
				yield dateClause(col, d.withDayOfMonth(1), d.withDayOfMonth(d.lengthOfMonth()), ctx);
			}
			case "nm" -> {
				LocalDate d = today.plusMonths(1);
				yield dateClause(col, d.withDayOfMonth(1), d.withDayOfMonth(d.lengthOfMonth()), ctx);
			}
			case "y" -> dateClause(col, today.withDayOfYear(1), today.withDayOfYear(today.lengthOfYear()), ctx);
			default -> throw new UnsupportedFilterException("operator " + op + " for " + f.field());
		};
	}

	private static int daysAgo(QueryContext ctx) {
		int dayOfWeek = ctx.today().getDayOfWeek().getValue(); // cwday: Monday 1 .. Sunday 7
		int first = ctx.firstDayOfWeek();
		return dayOfWeek >= first ? dayOfWeek - first : dayOfWeek + 7 - first;
	}

	/** Ruby's {@code to_i} of the first value. */
	private static int n(List<String> v) {
		Matcher m = Pattern.compile("^\\s*[+-]?\\d+").matcher(v.isEmpty() ? "" : v.get(0));
		return m.find() ? Integer.parseInt(m.group().strip()) : 0;
	}

	private static SqlFragment relative(String col, Integer from, Integer to, QueryContext ctx) {
		return dateClause(col, from == null ? null : ctx.today().plusDays(from), to == null ? null : ctx.today().plusDays(to), ctx);
	}

	/** A filter value: a date, or a date and time (Redmine's {@code parse_date}); null when not readable. */
	private static Object parse(List<String> v, int i) {
		if (v.size() <= i) {
			return null;
		}
		String s = v.get(i).strip();
		try {
			if (s.matches("\\d{4}-\\d{2}-\\d{2}")) {
				return LocalDate.parse(s);
			}
			if (s.matches("\\d{4}-\\d{2}-\\d{2}T.*")) {
				return java.time.OffsetDateTime.parse(s).toInstant();
			}
		} catch (DateTimeParseException e) {
			return null;
		}
		return null;
	}

	/**
	 * Redmine's {@code date_clause}: {@code col > end of the day before "from"} and
	 * {@code col <= end of "to"}, both in the user's time zone, compared in UTC. Redmine compares
	 * date columns the same way.
	 */
	private static SqlFragment dateClause(String col, Object from, Object to, QueryContext ctx) {
		List<String> sql = new ArrayList<>();
		List<Object> args = new ArrayList<>();
		if (from != null) {
			Instant f = from instanceof LocalDate d ? endOfDay(d.minusDays(1), ctx) : ((Instant) from).minusSeconds(1);
			sql.add(col + " > ?");
			args.add(LocalDateTime.ofInstant(f, ZoneOffset.UTC));
		}
		if (to != null) {
			Instant t = to instanceof LocalDate d ? endOfDay(d, ctx) : (Instant) to;
			sql.add(col + " <= ?");
			args.add(LocalDateTime.ofInstant(t, ZoneOffset.UTC));
		}
		if (sql.isEmpty()) {
			return null;
		}
		return new SqlFragment(String.join(" AND ", sql), args);
	}

	private static Instant endOfDay(LocalDate d, QueryContext ctx) {
		return d.atTime(LocalTime.of(23, 59, 59, 999_999_000)).atZone(ctx.zone()).toInstant();
	}

	// ---- sort ------------------------------------------------------------------------------

	/** {@code group_by_sort_order} (the group column, in the sort's or its default order), then the sort criteria. */
	static String orderBy(IssueQuery query, QueryContext ctx, UserNames names) {
		String group = groupSortOrder(query, ctx, names);
		String sort = orderBy(query.sort(), names);
		return group == null ? sort : group + ", " + sort;
	}

	/** The sort criteria, then {@code issues.id DESC} unless the issue id is already sorted on. */
	static String orderBy(List<Sort> sort, UserNames names) {
		List<String> parts = new ArrayList<>();
		boolean hasId = false;
		for (Sort s : sort) {
			List<String> exprs = sortable(s.column(), names);
			if (exprs == null) {
				continue; // Redmine ignores unknown columns
			}
			for (String e : exprs) {
				if (e.endsWith(" ASC")) {
					parts.add(e);
				} else {
					parts.add(e + (s.desc() ? " DESC" : " ASC"));
				}
				if (e.equals("issues.id")) {
					hasId = true;
				}
			}
		}
		if (!hasId) {
			parts.add("issues.id DESC");
		}
		return String.join(", ", parts);
	}

	// ---- grouping and totals (T-205) ---------------------------------------------------------

	/** Groupable columns: the GROUP BY expression ({@code group_by_statement}; timestamps become dates, see {@link #groupStatement}). */
	private static final Map<String, String> GROUPS = Map.ofEntries(
			Map.entry("project", "issues.project_id"), Map.entry("tracker", "issues.tracker_id"), Map.entry("status", "issues.status_id"),
			Map.entry("priority", "issues.priority_id"), Map.entry("author", "issues.author_id"),
			Map.entry("assigned_to", "issues.assigned_to_id"), Map.entry("category", "issues.category_id"),
			Map.entry("fixed_version", "issues.fixed_version_id"), Map.entry("start_date", "issues.start_date"),
			Map.entry("due_date", "issues.due_date"), Map.entry("done_ratio", "issues.done_ratio"), Map.entry("is_private", "issues.is_private"),
			Map.entry("updated_on", "issues.updated_on"), Map.entry("created_on", "issues.created_on"),
			Map.entry("closed_on", "issues.closed_on"));
	private static final Set<String> TIMESTAMPS = Set.of("updated_on", "created_on", "closed_on");
	/** {@code QueryColumn#default_order} 'desc'. */
	private static final Set<String> DESC_BY_DEFAULT = Set.of("priority", "updated_on", "created_on", "closed_on");
	/** The totalable columns besides custom fields. */
	public static final List<String> TOTALABLE = List.of("estimated_hours", "estimated_remaining_hours", "spent_hours");
	private static final Pattern CF_NAME = Pattern.compile("cf_(\\d+)");

	public static boolean groupable(String column) {
		return GROUPS.containsKey(column);
	}

	/** {@code Redmine::Database.timestamp_to_date} (MySQL): the date in the user's time zone when set. */
	static String timestampToDate(String column, QueryContext ctx) {
		if (ctx.userZone()) {
			return "DATE(CONVERT_TZ(" + column + ",'Etc/UTC', '" + ctx.zone().getId().replace("'", "") + "'))";
		}
		return "DATE(" + column + ")";
	}

	static String groupStatement(String column, QueryContext ctx) {
		String g = column == null ? null : GROUPS.get(column);
		if (g == null) {
			return null;
		}
		return TIMESTAMPS.contains(column) ? timestampToDate(g, ctx) : g;
	}

	private static String groupSortOrder(IssueQuery query, QueryContext ctx, UserNames names) {
		String column = query.groupBy();
		if (column == null || !GROUPS.containsKey(column)) {
			return null;
		}
		String order = query.sort().stream().filter(x -> x.column().equals(column)).findFirst().map(x -> x.desc() ? "DESC" : "ASC")
				.orElse(DESC_BY_DEFAULT.contains(column) ? "DESC" : "ASC");
		List<String> exprs = TIMESTAMPS.contains(column) ? List.of(timestampToDate(SORTS.get(column).get(0), ctx)) : sortable(column, names);
		List<String> parts = new ArrayList<>();
		for (String e : exprs) {
			parts.add(e + " " + order);
		}
		return String.join(", ", parts);
	}

	/** One group: its value ({@code null}: none; ids, dates "yyyy-MM-dd", booleans), the count and the totals. */
	public record Group(Object value, long count, Map<String, Number> totals) {
	}

	private static final Object NONE = new Object();

	private static Object key(Object v) {
		return v == null ? NONE : v;
	}

	/**
	 * {@code result_count_by_group} and {@code totals_by_group}, the groups in the order of the
	 * sorted list. Empty when the query is not grouped.
	 */
	public List<Group> groups(IssueQuery query, AccessControl access, QueryContext ctx) {
		UserNames names = UserNames.of(db);
		String g = groupStatement(query.groupBy(), ctx);
		if (g == null) {
			return List.of();
		}
		SqlFragment where = where(query, access, ctx);
		Map<Object, Long> counts = new java.util.HashMap<>();
		db.queryList(where.toSql("select " + g + ", count(*)" + FROM + " where").append("group by " + g),
				r -> new Object[] { key(groupValue(r.resultSet().getObject(1))), r.getLong(2) }).forEach(o -> counts.put(o[0], (Long) o[1]));
		Map<String, Map<Object, Number>> totals = new java.util.LinkedHashMap<>();
		for (String t : query.totals()) {
			totals.put(t, total(t, where, g, access));
		}
		// the groups in the order they come in the sorted list
		List<Object> order = new ArrayList<>();
		java.util.Set<Object> seen = new java.util.HashSet<>();
		db.queryList(where.toSql("select " + g + FROM + " where").append("order by " + orderBy(query, ctx, names)),
				r -> new Object[] { key(groupValue(r.resultSet().getObject(1))) }).forEach(o -> {
					if (seen.add(o[0])) {
						order.add(o[0]);
					}
				});
		List<Group> groups = new ArrayList<>();
		for (Object k : order) {
			Map<String, Number> t = new java.util.LinkedHashMap<>();
			totals.forEach((name, m) -> {
				if (m.containsKey(k)) {
					t.put(name, m.get(k)); // Redmine's hash has no key for a group without values
				}
			});
			groups.add(new Group(k == NONE ? null : k, counts.getOrDefault(k, 0L), t));
		}
		return groups;
	}

	/** The group value of each issue of the page (the same expression as {@link #groups}). */
	public Map<Long, Object> groupValues(IssueQuery query, List<Long> ids, QueryContext ctx) {
		String g = groupStatement(query.groupBy(), ctx);
		Map<Long, Object> m = new java.util.HashMap<>();
		if (g == null || ids.isEmpty()) {
			return m;
		}
		db.queryList(SqlFragment.in("issues.id", ids).toSql("select issues.id, " + g + FROM + " where"),
				r -> new Object[] { r.getLong(1), groupValue(r.resultSet().getObject(2)) }).forEach(o -> m.put((Long) o[0], o[1]));
		return m;
	}

	private static Object groupValue(Object o) {
		return switch (o) {
			case null -> null;
			case java.sql.Date d -> d.toLocalDate().toString();
			case LocalDate d -> d.toString();
			case Boolean b -> b;
			case Number n -> n.longValue();
			default -> String.valueOf(o);
		};
	}

	/** {@code totals}: the sums of the whole result. */
	public Map<String, Number> totals(IssueQuery query, AccessControl access, QueryContext ctx) {
		SqlFragment where = where(query, access, ctx);
		Map<String, Number> totals = new java.util.LinkedHashMap<>();
		for (String t : query.totals()) {
			totals.put(t, total(t, where, null, access).getOrDefault(NONE, zero(t)));
		}
		return totals;
	}

	private Number zero(String name) {
		return isIntCustomField(name) ? (Number) 0L : (Number) 0.0;
	}

	private boolean isIntCustomField(String name) {
		Matcher m = CF_NAME.matcher(name);
		return m.matches() && db.queryOne(PreparedSql.of("select field_format from custom_fields where id = ?", Long.parseLong(m.group(1))),
				r -> r.getString(1)).map(f -> f.equals("int")).orElse(false);
	}

	/**
	 * The sum of a totalable column ({@code total_for_*}) by group ({@code g} the GROUP BY
	 * expression; null: one total under {@code NONE}). Floats are rounded to 2 decimals, integer
	 * custom fields truncated ({@code cast_total_value}).
	 */
	private Map<Object, Number> total(String name, SqlFragment where, String g, AccessControl access) {
		String select = g == null ? "select " : "select " + g + ", ";
		String group = g == null ? "" : "group by " + g;
		PreparedSql sql;
		boolean integer = false;
		switch (name) {
			case "estimated_hours" -> sql = where.toSql(select + "sum(issues.estimated_hours)" + FROM + " where").append(group);
			case "estimated_remaining_hours" -> sql = where.toSql(select
					+ "sum(COALESCE(issues.estimated_hours, 0) * (100 - COALESCE(issues.done_ratio, 0)) / 100)" + FROM + " where").append(group);
			case "spent_hours" -> sql = where.and(access.timeEntryVisibleCondition()).toSql(select + "sum(time_entries.hours)" + FROM
					+ " join time_entries on time_entries.issue_id = issues.id where").append(group);
			default -> {
				Matcher m = CF_NAME.matcher(name);
				if (!m.matches()) {
					return Map.of();
				}
				long id = Long.parseLong(m.group(1));
				integer = isIntCustomField(name);
				sql = where.and(SqlFragment.of("custom_values.custom_field_id = ? AND custom_values.value <> ''", id))
						.toSql(select + "sum(CAST(custom_values.value AS decimal(30,3)))" + FROM
								+ " join custom_values on custom_values.customized_type = 'Issue' and custom_values.customized_id = issues.id where")
						.append(group);
			}
		}
		boolean asInt = integer;
		Map<Object, Number> out = new java.util.HashMap<>();
		db.queryList(sql, r -> {
			Object k = g == null ? NONE : key(groupValue(r.resultSet().getObject(1)));
			Object v = r.resultSet().getObject(g == null ? 1 : 2);
			double d = v == null ? 0 : ((Number) v).doubleValue();
			Number n = asInt ? (Number) (long) d : (Number) (Math.round(d * 100) / 100.0);
			return new Object[] { k, n };
		}).forEach(o -> out.put(o[0], (Number) o[1]));
		return out;
	}

	/** The issue custom fields a query may filter on, with their filter type (string, text, integer, float, date, list_optional). */
	public Map<org.tamacat.tickets.master.Masters.CustomField, String> filterableCustomFields(Long projectId, AccessControl access) {
		Map<org.tamacat.tickets.master.Masters.CustomField, String> m = new java.util.LinkedHashMap<>();
		new IssueFilterSql(db, access, null, projectId).filterableCustomFields().forEach(cf -> m.put(cf, IssueFilterSql.filterType(cf)));
		return m;
	}

	/**
	 * The totals a query may show ({@code available_totalable_columns}): estimated and remaining
	 * time, spent time with {@code view_time_entries}, and the visible integer / float custom fields.
	 */
	public List<String> availableTotals(Long projectId, AccessControl access) {
		List<String> list = new ArrayList<>(List.of("estimated_hours", "estimated_remaining_hours"));
		if (projectId != null ? access.allowedTo("view_time_entries", projectId) || access.allowedToGlobally("view_time_entries")
				: access.allowedToGlobally("view_time_entries")) {
			list.add("spent_hours");
		}
		new IssueFilterSql(db, access, null, projectId).visibleCustomFields().stream()
				.filter(cf -> (cf.fieldFormat().equals("int") || cf.fieldFormat().equals("float")) && !cf.multiple())
				.forEach(cf -> list.add("cf_" + cf.id()));
		return list;
	}

	/** The names of group values (projects, trackers, statuses, priorities, users, categories, versions); others as they are. */
	public Map<Object, String> groupLabels(String groupBy, java.util.Collection<Object> values) {
		UserNames names = UserNames.of(db);
		Map<Object, String> labels = new java.util.HashMap<>();
		String table = switch (groupBy == null ? "" : groupBy) {
			case "project" -> "projects";
			case "tracker" -> "trackers";
			case "status" -> "issue_statuses";
			case "priority" -> "enumerations";
			case "category" -> "issue_categories";
			case "fixed_version" -> "versions";
			case "author", "assigned_to" -> "users";
			default -> null;
		};
		for (Object v : values) {
			if (v == null) {
				continue;
			}
			if (table == null || !(v instanceof Long id)) {
				labels.put(v, String.valueOf(v));
				continue;
			}
			String name = table.equals("users")
					? db.queryOne(PreparedSql.of("select type, firstname, lastname, login from users where id = ?", id),
							r -> names.principal(r.getString(1), r.getString(2), r.getString(3), r.getString(4)))
							.orElse(String.valueOf(id))
					: db.queryOne(PreparedSql.of("select name from " + table + " where id = ?", id), r -> r.getString(1)).orElse(String.valueOf(id));
			labels.put(v, name);
		}
		return labels;
	}

	public static boolean sortable(String column) {
		return SORTS.containsKey(column);
	}

	public static boolean filterable(String field) {
		return FIELDS.containsKey(field) || field.equals("subproject_id") || field.equals("any_searchable") || IssueFilterSql.handles(field);
	}

	// ---- rows ------------------------------------------------------------------------------

	private static Row row(org.tamacat.sql.Row r, UserNames names) throws java.sql.SQLException {
		return new Row(r.getLong("id"), r.getLong("project_id"), r.getString("project_name"), r.getString("identifier"),
				r.getLong("tracker_id"), r.getString("tracker_name"), r.getLong("status_id"), r.getString("status_name"),
				r.getBoolean("is_closed"), r.getLong("priority_id"), r.getString("priority_name"), r.getString("subject"),
				r.getNullableLong("assigned_to_id"), r.getString("assignee_type") == null ? null
						: names.principal(r.getString("assignee_type"), r.getString("assignee_first"), r.getString("assignee_last"), r.getString("assignee_login")), r.getNullableLong("author_id"),
				r.getString("author_login") == null ? null : names.name(r.getString("author_first"), r.getString("author_last"), r.getString("author_login")),
				r.getNullableLong("fixed_version_id"), r.getString("version_name"), r.getNullableLong("category_id"),
				r.getString("category_name"), r.getLocalDate("start_date"), r.getLocalDate("due_date"),
				r.getNullableInt("done_ratio"), r.getBigDecimal("estimated_hours"), r.getBoolean("is_private"),
				r.getNullableLong("parent_id"), r.getInstant("created_on"), r.getInstant("updated_on"), r.getInstant("closed_on"));
	}

	/** Used by the sort test and the API: the default columns ({@code issue_list_default_columns}). */
	public static final List<String> DEFAULT_COLUMNS = List.of("tracker", "status", "priority", "subject", "assigned_to", "updated_on");

}
