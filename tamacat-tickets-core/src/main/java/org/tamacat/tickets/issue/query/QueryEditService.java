/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.query;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.issue.query.IssueQuery.Filter;
import org.tamacat.tickets.issue.query.IssueQuery.Sort;
import org.tamacat.tickets.issue.query.SavedQueryRepository.SavedQuery;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.Tracker;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.yaml.RubySymbol;
import org.tamacat.tickets.yaml.RubyYaml;

/**
 * Saves issue queries as Redmine 7.0.3's {@code QueriesController#create / #update / #destroy}
 * and the {@code Query} model (T-205): {@code save_queries} to create, {@code editable_by?} to
 * change or delete, the visibility (private unless the user may {@code manage_public_queries}),
 * the roles of a "roles" query, the filters kept only when they are available filters, the
 * columns ({@code nil} for the default ones), the sort ({@code Redmine::SortCriteria}), the group
 * and the totals, written as the YAML Redmine writes.
 * <p>
 * The parameters are Redmine's: {@code f} / {@code op} / {@code v} (the filters), {@code c} (the
 * columns), {@code t} (the totals), {@code group_by}, {@code sort}, {@code default_columns},
 * {@code query_is_for_all} and {@code query} ({@code name}, {@code description},
 * {@code visibility}, {@code role_ids}).
 */
public final class QueryEditService {

	/** The parameters of the form. Lists may be null (not given). */
	public record Params(List<Filter> filters, List<String> columns, List<String> totals, String groupBy, String sort,
			boolean defaultColumns, boolean forAll, String name, String description, String visibility, List<String> roleIds) {
	}

	private final Database db;
	private final SettingsRepository settings;

	public QueryEditService(Database db, SettingsRepository settings) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
	}

	// ---- available filters ----------------------------------------------------------------------

	/**
	 * The names of {@code IssueQuery#available_filters} for the project (null: all projects) and
	 * the user: a filter that is not among them is not kept ({@code add_filter}).
	 */
	public Set<String> availableFilters(Long projectId, AccessControl access, UserAccount user) {
		Set<String> f = new LinkedHashSet<>(List.of("status_id", "tracker_id", "priority_id", "author_id", "author.group", "author.role",
				"assigned_to_id", "member_of_group", "assigned_to_role", "fixed_version_id", "fixed_version.due_date", "fixed_version.status",
				"subject", "description", "notes", "created_on", "updated_on", "closed_on", "start_date", "due_date", "estimated_hours"));
		Project p = projectId == null ? null : new ProjectRepository(db).findById(projectId).orElseThrow();
		boolean leaf = p != null && p.rgt() - p.lft() == 1;
		if (p == null) {
			f.add("project_id");
		} else {
			f.add("category_id");
		}
		if (p != null ? access.allowedTo("view_time_entries", p.id()) || access.allowedToGlobally("view_time_entries")
				: access.allowedToGlobally("view_time_entries")) {
			f.add("spent_time");
		}
		f.add("done_ratio");
		if (access.allowedToGlobally("set_issues_private") || access.allowedToGlobally("set_own_issues_private")) {
			f.add("is_private");
		}
		f.addAll(List.of("attachment", "attachment_description"));
		if (user != null) {
			f.add("watcher_id");
		}
		f.addAll(List.of("updated_by", "last_updated_by"));
		if (p != null && !leaf) {
			f.add("subproject_id");
		}
		if (p == null || !leaf) {
			f.add("project.status");
		}
		new IssueFilterSql(db, access, null, projectId).filterableCustomFields().forEach(cf -> f.add("cf_" + cf.id()));
		f.addAll(List.of("relates", "duplicates", "duplicated", "blocks", "blocked", "precedes", "follows", "copied_to", "copied_from",
				"parent_id", "child_id", "issue_id", "any_searchable"));
		// Tracker.disabled_core_fields(trackers): fields that every tracker of the query disables
		List<Tracker> trackers = p == null ? new MasterRepository(db).trackers()
				: db.queryList(PreparedSql.of("select distinct pt.tracker_id from projects_trackers pt join projects pr on pr.id = pt.project_id"
						+ " where pr.lft >= ? and pr.rgt <= ?", p.lft(), p.rgt()), r -> r.getLong(1)).stream()
						.flatMap(id -> new MasterRepository(db).trackers().stream().filter(t -> t.id() == id)).toList();
		if (!trackers.isEmpty()) {
			Set<String> disabled = new LinkedHashSet<>(trackers.get(0).disabledCoreFields());
			trackers.forEach(t -> disabled.retainAll(t.disabledCoreFields()));
			f.removeAll(disabled);
		}
		return f;
	}

	// ---- permissions ------------------------------------------------------------------------------

	private static AccessControl access(Database db, UserAccount user) {
		return user == null ? AccessControl.anonymous(db) : AccessControl.forUser(db, user);
	}

	/** {@code Query#editable_by?}. */
	public static boolean editableBy(SavedQuery q, UserAccount user, AccessControl access) {
		if (user == null) {
			return false;
		}
		if (access.admin() || (q.visibility() == SavedQueryRepository.VISIBILITY_PRIVATE && q.userId() == user.id())) {
			return true;
		}
		return q.visibility() != SavedQueryRepository.VISIBILITY_PRIVATE && q.projectId() != null
				&& access.allowedTo("manage_public_queries", q.projectId());
	}

	/** {@code manage_public_queries} in the query's project (globally for a query of all projects), or an administrator. */
	private static boolean mayPublish(AccessControl access, Long projectId) {
		if (access.admin()) {
			return true;
		}
		return projectId != null ? access.allowedTo("manage_public_queries", projectId) : false;
	}

	// ---- create / update / destroy ---------------------------------------------------------------

	/** {@code POST /queries}: a query of the project (or of all projects); the new id. */
	public long create(Long projectId, UserAccount user, Params params) {
		AccessControl access = access(db, user);
		if (user == null || !(projectId != null ? access.allowedTo("save_queries", projectId) : access.allowedToGlobally("save_queries"))) {
			throw new ForbiddenException();
		}
		Rec r = new Rec();
		r.userId = user.id();
		r.filters.put("status_id", new Filter("status_id", "o", List.of(""))); // IssueQuery#initialize
		r.sort = List.of(new Sort("id", true));
		apply(r, projectId, params, user, access);
		validate(r);
		return db.inTransaction(tx -> {
			long id = tx.insertAndGetKey(PreparedSql.of("insert into queries (project_id, name, filters, user_id, column_names, sort_criteria,"
					+ " group_by, type, visibility, options, description) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", num(r.projectId), r.name,
					filtersYaml(r), r.userId, str(columnsYaml(r)), sortYaml(r), str(r.groupBy), "IssueQuery", r.visibility, optionsYaml(r),
					str(r.description)));
			// after_save clears the roles when the visibility changed (from the default private) to other than "roles"
			boolean keep = r.visibility == SavedQueryRepository.VISIBILITY_ROLES || r.visibility == SavedQueryRepository.VISIBILITY_PRIVATE;
			if (keep) {
				for (long role : r.roleIds) {
					tx.update(PreparedSql.of("insert into queries_roles (query_id, role_id) values (?, ?)", id, role));
				}
			}
			return id;
		});
	}

	/** {@code PATCH /queries/x}. */
	public void update(long id, UserAccount user, Params params) {
		AccessControl access = access(db, user);
		SavedQueryRepository repo = new SavedQueryRepository(db, settings);
		SavedQuery q = repo.findForEdit(id).orElseThrow(() -> new NotFoundException("query " + id));
		if (!editableBy(q, user, access)) {
			throw new ForbiddenException();
		}
		Object[] raw = db.queryOne(PreparedSql.of("select filters, column_names, sort_criteria, options, group_by from queries where id = ?", id),
				x -> new Object[] { x.getString(1), x.getString(2), x.getString(3), x.getString(4), x.getString(5) }).orElseThrow();
		Rec r = new Rec();
		r.userId = q.userId();
		r.projectId = q.projectId();
		q.filters().forEach(f -> r.filters.put(f.field(), f));
		r.columns = q.columns().isEmpty() ? null : q.columns();
		r.sort = q.sort();
		r.groupBy = q.groupBy();
		r.name = q.name();
		r.description = q.description();
		r.visibility = q.visibility();
		r.roleIds = repo.roleIds(id);
		r.options = loadOptions((String) raw[3]);
		int visibilityWas = r.visibility;
		apply(r, q.projectId(), params, user, access);
		validate(r);
		String filters = filtersYaml(r);
		String columns = columnsYaml(r);
		String sort = sortYaml(r);
		String options = optionsYaml(r);
		db.inTransaction(tx -> {
			List<String> sets = new ArrayList<>();
			List<Object> args = new ArrayList<>();
			set(sets, args, "project_id", !Objects.equals(r.projectId, q.projectId()), num(r.projectId));
			set(sets, args, "name", !Objects.equals(r.name, q.name()), r.name);
			set(sets, args, "filters", !Objects.equals(filters, raw[0]), filters);
			set(sets, args, "column_names", !Objects.equals(columns, raw[1]), str(columns));
			set(sets, args, "sort_criteria", !Objects.equals(sort, raw[2]), sort);
			set(sets, args, "group_by", !Objects.equals(r.groupBy, raw[4]), str(r.groupBy));
			set(sets, args, "visibility", r.visibility != visibilityWas, r.visibility);
			set(sets, args, "options", !Objects.equals(options, raw[3]), options);
			set(sets, args, "description", !Objects.equals(r.description, q.description()), str(r.description));
			if (!sets.isEmpty()) {
				args.add(id);
				tx.update(PreparedSql.of("update queries set " + String.join(", ", sets) + " where id = ?", args.toArray()));
			}
			syncRoles(tx, id, r.roleIds);
			// after_save: roles cleared when the visibility changed to something else than "roles"
			if (r.visibility != visibilityWas && r.visibility != SavedQueryRepository.VISIBILITY_ROLES) {
				tx.update(PreparedSql.of("delete from queries_roles where query_id = ?", id));
			}
			// after_update: projects.clear unless public (their default query)
			if (r.visibility != SavedQueryRepository.VISIBILITY_PUBLIC) {
				tx.update(PreparedSql.of("update projects set default_issue_query_id = null where default_issue_query_id = ?", id));
			}
			return null;
		});
	}

	private static void set(List<String> sets, List<Object> args, String column, boolean changed, Object value) {
		if (changed) {
			sets.add(column + " = ?");
			args.add(value);
		}
	}

	private static void syncRoles(SqlOperations tx, long id, List<Long> roleIds) {
		List<Long> was = tx.queryList(PreparedSql.of("select role_id from queries_roles where query_id = ?", id), x -> x.getLong(1));
		for (long r : was) {
			if (!roleIds.contains(r)) {
				tx.update(PreparedSql.of("delete from queries_roles where query_id = ? and role_id = ?", id, r));
			}
		}
		for (long r : roleIds) {
			if (!was.contains(r)) {
				tx.update(PreparedSql.of("insert into queries_roles (query_id, role_id) values (?, ?)", id, r));
			}
		}
	}

	/** {@code DELETE /queries/x}: the roles go, and projects using it as their default lose it. */
	public void destroy(long id, UserAccount user) {
		AccessControl access = access(db, user);
		SavedQuery q = new SavedQueryRepository(db, settings).findForEdit(id).orElseThrow(() -> new NotFoundException("query " + id));
		if (!editableBy(q, user, access)) {
			throw new ForbiddenException();
		}
		db.inTransaction(tx -> {
			tx.update(PreparedSql.of("delete from queries_roles where query_id = ?", id));
			tx.update(PreparedSql.of("update projects set default_issue_query_id = null where default_issue_query_id = ?", id));
			tx.update(PreparedSql.of("delete from queries where id = ?", id));
			return null;
		});
	}

	// ---- the record ------------------------------------------------------------------------------

	private static final class Rec {
		Long projectId;
		long userId;
		String name;
		String description;
		int visibility = SavedQueryRepository.VISIBILITY_PRIVATE;
		List<Long> roleIds = new ArrayList<>();
		final Map<String, Filter> filters = new LinkedHashMap<>();
		List<String> columns; // null: the default columns
		List<Sort> sort = List.of();
		String groupBy;
		List<String> totals; // null: not set
		Map<Object, Object> options = new LinkedHashMap<>();
		final ValidationException.Collector errors = new ValidationException.Collector();
	}

	private static Map<Object, Object> loadOptions(String yaml) {
		Map<Object, Object> m = new LinkedHashMap<>();
		if (yaml != null && !yaml.isBlank() && RubyYaml.load(yaml) instanceof Map<?, ?> x) {
			x.forEach(m::put);
		}
		return m;
	}

	/** {@code update_query_from_params}. */
	private void apply(Rec r, Long project, Params p, UserAccount user, AccessControl access) {
		r.projectId = p.forAll() ? null : project;
		// build_from_params: the filters (only available ones)
		Set<String> available = availableFilters(r.projectId, access, user);
		if (p.filters() != null) {
			r.filters.clear();
			for (Filter f : p.filters()) {
				if (available.contains(f.field())) {
					r.filters.put(f.field(), new Filter(f.field(), f.operator(), f.values().isEmpty() ? List.of("") : f.values()));
				}
			}
		}
		if (p.groupBy() != null) {
			r.groupBy = p.groupBy();
		}
		if (p.columns() != null) {
			List<String> names = p.columns().stream().filter(x -> x != null && !x.isBlank()).toList();
			r.columns = names.equals(defaultColumns(r.projectId)) ? null : names;
		}
		if (p.totals() != null) {
			r.totals = p.totals().stream().filter(x -> x != null && !x.isBlank()).toList();
		} else if (r.totals == null) {
			r.totals = totalsOf(r.options);
		}
		if (p.sort() != null) {
			r.sort = sortCriteria(p.sort());
		}
		if (p.defaultColumns()) {
			r.columns = null;
		}
		r.name = p.name();
		r.description = p.description();
		if (mayPublish(access, r.projectId)) {
			r.visibility = parseVisibility(p.visibility());
			r.roleIds = p.roleIds() == null ? List.of() : p.roleIds().stream().filter(x -> x.matches("\\d+")).map(Long::parseLong).distinct()
					.toList();
			for (long role : r.roleIds) {
				if (db.queryOne(PreparedSql.of("select id from roles where id = ?", role), x -> x.getLong(1)).isEmpty()) {
					throw new NotFoundException("role " + role);
				}
			}
		} else {
			r.visibility = SavedQueryRepository.VISIBILITY_PRIVATE;
		}
		r.options.put(RubySymbol.of("totalable_names"), r.totals.stream().map(RubySymbol::of).toList());
		r.options.putIfAbsent(RubySymbol.of("display_type"), "list");
		r.options.put(RubySymbol.of("display_type"), "list");
		for (String k : List.of("draw_relations", "draw_progress_line", "draw_selected_columns")) {
			Object v = r.options.get(RubySymbol.of(k));
			r.options.put(RubySymbol.of(k), k.equals("draw_relations") && "0".equals(v) ? "0"
					: !k.equals("draw_relations") && "1".equals(v) ? "1" : null);
		}
	}

	private List<String> totalsOf(Map<Object, Object> options) {
		Object v = options.get(RubySymbol.of("totalable_names"));
		if (v instanceof List<?> l) {
			return l.stream().map(x -> x instanceof RubySymbol s ? s.name() : String.valueOf(x)).toList();
		}
		return new SavedQueryRepository(db, settings).defaultTotals();
	}

	private static int parseVisibility(String v) {
		if (v == null || v.isBlank()) {
			return SavedQueryRepository.VISIBILITY_PRIVATE;
		}
		try {
			return Integer.parseInt(v.strip());
		} catch (NumberFormatException e) {
			return -1; // not included in the list
		}
	}

	/** {@code default_columns_names}: the setting, with the project first for a query of all projects. */
	List<String> defaultColumns(Long projectId) {
		List<String> d = settings.getStringList("issue_list_default_columns", IssueQueryService.DEFAULT_COLUMNS);
		if (projectId != null) {
			return d;
		}
		List<String> all = new ArrayList<>();
		all.add("project");
		d.stream().filter(x -> !x.equals("project")).forEach(all::add);
		return all;
	}

	/** {@code Redmine::SortCriteria}: "priority:desc,id" to [[priority, desc], [id, asc]], without blanks and repeats, at most 3. */
	static List<Sort> sortCriteria(String param) {
		List<Sort> list = new ArrayList<>();
		Set<String> seen = new LinkedHashSet<>();
		for (String part : param.split(",")) {
			String[] kv = part.split(":", -1);
			String key = kv[0].strip();
			if (key.isEmpty() || !seen.add(key)) {
				continue;
			}
			list.add(new Sort(key, kv.length > 1 && kv[1].strip().equals("desc")));
			if (list.size() == 3) {
				break;
			}
		}
		return list;
	}

	/** The validations: name, lengths, visibility, the filters' values, roles for a "roles" query. */
	private void validate(Rec r) {
		ValidationException.Collector c = r.errors;
		if (r.name == null || r.name.isBlank()) {
			c.add("name", "error.blank");
		} else if (r.name.codePointCount(0, r.name.length()) > 255) {
			c.add("name", "error.tooLong");
		}
		if (r.description != null && r.description.codePointCount(0, r.description.length()) > 255) {
			c.add("description", "error.tooLong");
		}
		if (r.visibility < 0 || r.visibility > 2) {
			c.add("visibility", "error.inclusion");
		}
		Set<String> noValue = Set.of("o", "c", "!*", "*", "nd", "t", "ld", "nw", "w", "lw", "l2w", "nm", "m", "lm", "y", "*o", "!o");
		for (Filter f : r.filters.values()) {
			boolean present = !f.values().isEmpty() && f.values().get(0) != null && !f.values().get(0).isBlank();
			if (!present && !noValue.contains(f.operator())) {
				c.add("filters." + f.field(), "error.blank");
			}
		}
		if (r.visibility == SavedQueryRepository.VISIBILITY_ROLES && r.roleIds.isEmpty()) {
			c.add("role_ids", "error.blank");
		}
		c.throwIfAny();
	}

	// ---- YAML (as Redmine serializes the columns) -----------------------------------------------

	private static String filtersYaml(Rec r) {
		Map<String, Object> m = new LinkedHashMap<>();
		r.filters.forEach((field, f) -> {
			Map<Object, Object> spec = new LinkedHashMap<>();
			spec.put(RubySymbol.of("operator"), f.operator());
			spec.put(RubySymbol.of("values"), new ArrayList<>(f.values()));
			m.put(field, spec);
		});
		return RubyYaml.dump(m);
	}

	private static String columnsYaml(Rec r) {
		return r.columns == null ? null : RubyYaml.dump(r.columns.stream().map(RubySymbol::of).toList());
	}

	private static String sortYaml(Rec r) {
		List<Object> l = new ArrayList<>();
		r.sort.forEach(s -> l.add(List.of(s.column(), s.desc() ? "desc" : "asc")));
		return RubyYaml.dump(l);
	}

	private static String optionsYaml(Rec r) {
		return RubyYaml.dump(r.options);
	}

	private static Object str(String v) {
		return v == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : v;
	}

	private static Object num(Long v) {
		return v == null ? BindValue.ofNull(java.sql.Types.INTEGER) : v;
	}
}
