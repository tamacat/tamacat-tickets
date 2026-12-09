/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.query;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.issue.query.IssueQuery.Filter;
import org.tamacat.tickets.issue.query.IssueQuery.Sort;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.yaml.RubySymbol;
import org.tamacat.tickets.yaml.RubyYaml;
import org.tamacat.tickets.yaml.UnsupportedYamlException;

/**
 * Saved issue queries ({@code queries} with {@code type = 'IssueQuery'}), read (saving is
 * {@link QueryEditService}): Redmine's {@code IssueQuery.visible(user).global_or_on_project(project)} and the
 * default query ({@code IssueQuery.default}).
 */
public final class SavedQueryRepository {

	private static final Logger LOG = LoggerFactory.getLogger(SavedQueryRepository.class);

	public static final int VISIBILITY_PRIVATE = 0;
	public static final int VISIBILITY_ROLES = 1;
	public static final int VISIBILITY_PUBLIC = 2;

	/**
	 * A saved query. {@code readable} is false when its YAML could not be read; {@code columns}
	 * is empty for the default columns.
	 */
	public record SavedQuery(long id, String name, Long projectId, int visibility, long userId, List<Filter> filters,
			List<Sort> sort, List<String> columns, String groupBy, String description, boolean readable, List<String> totals) {
	}

	private final Database db;
	private final SettingsRepository settings;

	public SavedQueryRepository(Database db, SettingsRepository settings) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
	}

	private static final String COLUMNS = "queries.id, queries.name, queries.project_id, queries.visibility, queries.user_id,"
			+ " queries.filters, queries.sort_criteria, queries.column_names, queries.group_by, queries.description, queries.options";

	/** The queries the user may use in a project (or globally when {@code projectId} is null), by name. */
	public List<SavedQuery> visible(AccessControl access, UserAccount user, Long projectId) {
		SqlFragment base = access.projectCondition("view_issues");
		SqlFragment scope = SqlFragment.of("(queries.project_id IS NULL OR (" + base.sql() + "))", base.args().toArray());
		SqlFragment who;
		long uid = user == null ? -1 : user.id();
		if (access.admin()) {
			who = SqlFragment.of("(queries.visibility <> ? OR queries.user_id = ?)", VISIBILITY_PRIVATE, uid);
		} else if (user != null && !access.memberProjectIds().isEmpty()) {
			who = SqlFragment.of("(queries.visibility = ? OR (queries.visibility = ? AND EXISTS (SELECT 1 FROM queries_roles qr"
					+ " INNER JOIN member_roles mr ON mr.role_id = qr.role_id"
					+ " INNER JOIN members m ON m.id = mr.member_id AND m.user_id = ?"
					+ " INNER JOIN projects p ON p.id = m.project_id AND p.status <> ?"
					+ " WHERE qr.query_id = queries.id AND (queries.project_id IS NULL OR queries.project_id = m.project_id)))"
					+ " OR queries.user_id = ?)", VISIBILITY_PUBLIC, VISIBILITY_ROLES, uid, AccessControl.PROJECT_ARCHIVED, uid);
		} else if (user != null) {
			who = SqlFragment.of("(queries.visibility = ? OR queries.user_id = ?)", VISIBILITY_PUBLIC, uid);
		} else {
			who = SqlFragment.of("queries.visibility = ?", VISIBILITY_PUBLIC);
		}
		SqlFragment where = SqlFragment.join("AND", List.of(SqlFragment.of("queries.type = ?", "IssueQuery"), scope, who,
				projectId == null ? SqlFragment.of("queries.project_id IS NULL")
						: SqlFragment.of("(queries.project_id IS NULL OR queries.project_id = ?)", projectId)));
		return db.queryList(where.toSql("select " + COLUMNS + " from queries left outer join projects on queries.project_id = projects.id where")
				.append("order by queries.name, queries.id"), SavedQueryRepository::map);
	}

	/** One visible query by id. */
	public Optional<SavedQuery> find(long id, AccessControl access, UserAccount user, Long projectId) {
		return visible(access, user, projectId).stream().filter(q -> q.id() == id).findFirst();
	}

	/**
	 * Redmine's {@code IssueQuery.default}: the user's default query (if visible), else the
	 * project's default (if public), else the global setting (if public); empty for the built-in default.
	 */
	public Optional<SavedQuery> defaultQuery(AccessControl access, UserAccount user, Long projectId) {
		List<SavedQuery> visible = visible(access, user, projectId);
		if (user != null) {
			Optional<Long> pref = db.queryOne(PreparedSql.of("select others from user_preferences where user_id = ? order by id limit 1", user.id()),
					r -> r.getString(1)).flatMap(SavedQueryRepository::defaultQueryOfPreferences);
			if (pref.isPresent()) {
				Optional<SavedQuery> q = visible.stream().filter(x -> x.id() == pref.get()).findFirst();
				if (q.isPresent()) {
					return q;
				}
			}
		}
		if (projectId != null) {
			Optional<Long> projectDefault = db.queryOne(PreparedSql.of("select default_issue_query_id from projects where id = ?",
					projectId), r -> r.getNullableLong(1)).flatMap(Optional::ofNullable);
			Optional<SavedQuery> q = projectDefault.flatMap(this::findAny).filter(x -> x.visibility() == VISIBILITY_PUBLIC);
			if (q.isPresent()) {
				return q;
			}
		}
		return settings.raw("default_issue_query").filter(v -> v.strip().matches("\\d+")).map(v -> Long.parseLong(v.strip()))
				.flatMap(this::findAny).filter(x -> x.visibility() == VISIBILITY_PUBLIC);
	}

	private Optional<SavedQuery> findAny(long id) {
		return db.queryOne(PreparedSql.of("select " + COLUMNS + " from queries where id = ? and type = ?", id, "IssueQuery"),
				SavedQueryRepository::map);
	}

	private static Optional<Long> defaultQueryOfPreferences(String others) {
		if (others == null || others.isBlank()) {
			return Optional.empty();
		}
		try {
			if (RubyYaml.load(others) instanceof Map<?, ?> m) {
				for (var e : m.entrySet()) {
					String k = e.getKey() instanceof RubySymbol s ? s.name() : String.valueOf(e.getKey());
					if (k.equals("default_issue_query") && e.getValue() != null && String.valueOf(e.getValue()).strip().matches("\\d+")) {
						return Optional.of(Long.parseLong(String.valueOf(e.getValue()).strip()));
					}
				}
			}
		} catch (UnsupportedYamlException e) {
			LOG.debug("user_preferences.others not readable: {}", e.getMessage());
		}
		return Optional.empty();
	}

	private static SavedQuery map(org.tamacat.sql.Row r) throws java.sql.SQLException {
		long id = r.getLong("id");
		boolean readable = true;
		List<Filter> filters = new ArrayList<>();
		List<Sort> sort = new ArrayList<>();
		List<String> columns = new ArrayList<>();
		List<String> totals = null;
		try {
			String f = r.getString("filters");
			if (f != null && !f.isBlank() && RubyYaml.load(f) instanceof Map<?, ?> m) {
				for (var e : m.entrySet()) {
					if (e.getValue() instanceof Map<?, ?> spec) {
						String op = null;
						List<String> values = new ArrayList<>();
						for (var x : spec.entrySet()) {
							String k = x.getKey() instanceof RubySymbol s ? s.name() : String.valueOf(x.getKey());
							if (k.equals("operator")) {
								op = String.valueOf(x.getValue());
							} else if (k.equals("values") && x.getValue() instanceof List<?> l) {
								l.forEach(v -> values.add(v == null ? "" : String.valueOf(v)));
							}
						}
						if (op != null) {
							filters.add(new Filter(String.valueOf(e.getKey()), op, values));
						}
					}
				}
			}
			String s = r.getString("sort_criteria");
			if (s != null && !s.isBlank() && RubyYaml.load(s) instanceof List<?> l) {
				for (Object x : l) {
					if (x instanceof List<?> pair && !pair.isEmpty()) {
						sort.add(new Sort(String.valueOf(pair.get(0)), pair.size() > 1 && "desc".equals(String.valueOf(pair.get(1)))));
					}
				}
			}
			String c = r.getString("column_names");
			if (c != null && !c.isBlank() && RubyYaml.load(c) instanceof List<?> l) {
				l.forEach(x -> columns.add(x instanceof RubySymbol sym ? sym.name() : String.valueOf(x)));
			}
			String o = r.getString("options");
			if (o != null && !o.isBlank() && RubyYaml.load(o) instanceof Map<?, ?> m) {
				for (var e : m.entrySet()) {
					String k = e.getKey() instanceof RubySymbol sym ? sym.name() : String.valueOf(e.getKey());
					if (k.equals("totalable_names") && e.getValue() instanceof List<?> l) {
						List<String> t = new ArrayList<>();
						l.forEach(x -> t.add(x instanceof RubySymbol sym ? sym.name() : String.valueOf(x)));
						totals = List.copyOf(t);
					}
				}
			}
		} catch (UnsupportedYamlException e) {
			LOG.warn("query {} is not readable: {}", id, e.getMessage());
			readable = false;
		}
		return new SavedQuery(id, r.getString("name"), r.getNullableLong("project_id"), r.getInt("visibility"), r.getLong("user_id"),
				List.copyOf(filters), List.copyOf(sort), List.copyOf(columns), r.getString("group_by"), r.getString("description"),
				readable, totals);
	}

	/** The query to run for a saved query (filters, sort, group; its own totals) in a project, page and size given. */
	public static IssueQuery toIssueQuery(SavedQuery q, Long projectId, int page, int perPage) {
		return new IssueQuery(projectId, q.filters(), q.sort().isEmpty() ? IssueQuery.DEFAULT_SORT : q.sort(), page, perPage, q.groupBy(),
				q.totals() != null ? q.totals() : List.of());
	}

	/** As {@link #toIssueQuery}, the totals defaulting to the setting. */
	public IssueQuery issueQuery(SavedQuery q, Long projectId, int page, int perPage) {
		return new IssueQuery(projectId, q.filters(), q.sort().isEmpty() ? IssueQuery.DEFAULT_SORT : q.sort(), page, perPage, q.groupBy(),
				q.totals() != null ? q.totals() : defaultTotals());
	}

	/** Setting {@code issue_list_default_totals}. */
	public List<String> defaultTotals() {
		return settings.getStringList("issue_list_default_totals", List.of());
	}

	/** The role ids of a query ({@code queries_roles}). */
	public List<Long> roleIds(long queryId) {
		return db.queryList(PreparedSql.of("select role_id from queries_roles where query_id = ? order by role_id", queryId), r -> r.getLong(1));
	}

	/** A query of any visibility (for editing; {@code editable_by?} is checked by the caller). */
	public Optional<SavedQuery> findForEdit(long id) {
		return findAny(id);
	}
}
