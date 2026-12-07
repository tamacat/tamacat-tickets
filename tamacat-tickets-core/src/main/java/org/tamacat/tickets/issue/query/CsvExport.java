/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.query;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.Row;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.master.Masters.Tracker;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.timelog.TimeEntryService;

/**
 * The CSV exports of Redmine 7.0.3 (T-210, DESIGN.md 5.17): the issue list
 * ({@code IssuesController#index} format csv, at most {@code issues_export_limit} issues) and the
 * spent time ({@code TimelogController#index}), with {@code query_to_csv}: the query's columns
 * (selected, or all the inline ones, with the description and the last notes on request), their
 * captions and values as Redmine formats them ({@code csv_content} / {@code format_object}), in the
 * user's language, encoding and field separator.
 */
public final class CsvExport {

	private final Database db;
	private final SettingsRepository settings;
	private final MasterRepository masters;

	public CsvExport(Database db, SettingsRepository settings) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.masters = new MasterRepository(db);
	}

	// =========================================================================================
	// columns
	// =========================================================================================

	/** {@code IssueQuery#available_columns}: names in Redmine's order (block columns included). */
	public List<String> availableIssueColumns(Long projectId, AccessControl access) {
		List<String> c = new ArrayList<>(List.of("id", "project", "tracker", "parent", "parent.subject", "status", "priority", "subject", "author",
				"assigned_to", "watcher_users", "updated_on", "category", "fixed_version", "start_date", "due_date", "estimated_hours",
				"estimated_remaining_hours", "total_estimated_hours", "done_ratio", "created_on", "closed_on", "last_updated_by", "relations",
				"attachments", "description", "last_notes"));
		new IssueFilterSql(db, access, null, projectId).visibleCustomFields().forEach(cf -> c.add("cf_" + cf.id()));
		boolean time = projectId == null ? access.allowedToGlobally("view_time_entries") : access.allowedTo("view_time_entries", projectId);
		if (time) {
			int i = c.indexOf("total_estimated_hours") + 1;
			c.add(i, "spent_hours");
			c.add(i + 1, "total_spent_hours");
		}
		if (access.allowedToGlobally("set_issues_private") || access.allowedToGlobally("set_own_issues_private")) {
			c.add("is_private");
		}
		// Tracker.disabled_core_fields(trackers), without "_id"
		Project p = projectId == null ? null : new ProjectRepository(db).findById(projectId).orElse(null);
		List<Tracker> trackers = p == null ? masters.trackers()
				: db.queryList(PreparedSql.of("select distinct pt.tracker_id from projects_trackers pt join projects pr on pr.id = pt.project_id"
						+ " where pr.lft >= ? and pr.rgt <= ?", p.lft(), p.rgt()), r -> r.getLong(1)).stream()
						.flatMap(id -> masters.trackers().stream().filter(t -> t.id() == id)).toList();
		if (!trackers.isEmpty()) {
			Set<String> disabled = new LinkedHashSet<>(trackers.get(0).disabledCoreFields());
			trackers.forEach(t -> disabled.retainAll(t.disabledCoreFields()));
			Set<String> names = new HashSet<>();
			disabled.forEach(f -> names.add(f.endsWith("_id") ? f.substring(0, f.length() - 3) : f));
			if (names.contains("estimated_hours")) {
				names.add("total_estimated_hours");
			}
			c.removeIf(names::contains);
		}
		return c;
	}

	private static final Set<String> BLOCK = Set.of("description", "last_notes");

	/**
	 * {@code Query#column_names=} and {@code #columns}: the requested names ({@code all_inline}
	 * adds every inline column), else the defaults; only available ones; the id first.
	 */
	static List<String> columns(List<String> available, List<String> requested, List<String> defaults) {
		List<String> names = new ArrayList<>();
		if (requested != null) {
			requested.stream().filter(n -> n != null && !n.isBlank()).forEach(names::add);
			if (names.remove("all_inline")) {
				List<String> all = new ArrayList<>(available.stream().filter(n -> !BLOCK.contains(n)).toList());
				names.stream().filter(n -> !all.contains(n)).forEach(all::add);
				names = all;
			}
		}
		if (names.isEmpty()) {
			names = defaults;
		}
		List<String> out = new ArrayList<>();
		if (available.contains("id")) {
			out.add("id");
		}
		names.stream().filter(available::contains).filter(n -> !out.contains(n)).forEach(out::add);
		return out;
	}

	// =========================================================================================
	// issues
	// =========================================================================================

	/**
	 * The issues of the query as CSV.
	 *
	 * @param requested {@code c[]} (null: the defaults)
	 * @param encoding  {@code encoding} ("UTF-8", or the language's); null: the language's
	 * @param separator {@code field_separator}; null: ","
	 */
	public byte[] issues(IssueQuery query, List<String> requested, String language, String encoding, String separator, AccessControl access,
			QueryContext ctx) {
		CsvLocale l = CsvLocale.of(language);
		List<String> available = availableIssueColumns(query.projectId(), access);
		List<String> defaults = new QueryEditService(db, settings).defaultColumns(query.projectId());
		List<String> cols = columns(available, requested, defaults);
		int limit = settings.getInt("issues_export_limit", 500);
		List<Long> ids = new IssueQueryService(db, settings).ids(query, access, ctx);
		if (ids.size() > limit) {
			ids = ids.subList(0, Math.max(limit, 0));
		}
		CsvWriter w = new CsvWriter(encoding == null || encoding.isBlank() ? l.encoding() : encoding, separator);
		Map<Long, CustomField> cfs = new HashMap<>();
		masters.customFields("IssueCustomField").forEach(cf -> cfs.put(cf.id(), cf));
		w.row(cols.stream().map(c -> c.startsWith("cf_") ? cfs.get(Long.parseLong(c.substring(3))).name() : l.t(c)).toList());
		IssueValues values = new IssueValues(ids, cols, l, access, ctx, cfs);
		for (long id : ids) {
			w.row(cols.stream().map(c -> values.value(id, c)).toList());
		}
		return w.toBytes();
	}

	/** Formats a date-time in the user's zone ({@code format_time}). */
	private String time(Instant t, CsvLocale l, QueryContext ctx) {
		return t == null ? "" : l.time(ZonedDateTime.ofInstant(t, ctx.zone()), settings.raw("date_format").orElse(""),
				settings.raw("time_format").orElse(""));
	}

	private String date(LocalDate d, CsvLocale l) {
		return d == null ? "" : l.date(d, settings.raw("date_format").orElse(""));
	}

	/** Ruby's {@code "%.2f" % value}. */
	static String hours(Double h) {
		return h == null ? "" : String.format(Locale.ROOT, "%.2f", h);
	}

	private static String userName(String type, String first, String last, String login) {
		if (type == null) {
			return "";
		}
		if (!"User".equals(type) && !"AnonymousUser".equals(type)) {
			return last == null ? "" : last;
		}
		String n = ((first == null ? "" : first) + " " + (last == null ? "" : last)).strip();
		return n.isEmpty() ? (login == null ? "" : login) : n;
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}

	/** The values of the issues for the columns. */
	private final class IssueValues {
		final Map<Long, Map<String, Object>> rows = new HashMap<>();
		final CsvLocale l;
		final AccessControl access;
		final QueryContext ctx;
		final Map<Long, CustomField> cfs;
		final Map<Long, List<String>> watchers = new HashMap<>();
		final Map<Long, Double> spent = new HashMap<>();
		final Map<Long, Double> totalSpent = new HashMap<>();
		final Map<Long, String> lastUpdatedBy = new HashMap<>();
		final Map<Long, String> lastNotes = new HashMap<>();
		final Map<Long, List<String>> relations = new HashMap<>();
		final Map<Long, List<String>> attachments = new HashMap<>();
		final Map<Long, Map<Long, List<String>>> customValues = new HashMap<>();
		final Set<Long> visibleParents = new HashSet<>();

		IssueValues(List<Long> ids, List<String> cols, CsvLocale l, AccessControl access, QueryContext ctx, Map<Long, CustomField> cfs) {
			this.l = l;
			this.access = access;
			this.ctx = ctx;
			this.cfs = cfs;
			if (ids.isEmpty()) {
				return;
			}
			SqlFragment in = SqlFragment.in("i.id", ids);
			db.queryList(in.toSql("select i.id, i.project_id, i.parent_id, i.root_id, i.lft, i.rgt, i.subject, i.description, i.start_date,"
					+ " i.due_date, i.estimated_hours, i.done_ratio, i.created_on, i.updated_on, i.closed_on, i.is_private, p.name project_name,"
					+ " t.name tracker_name, s.name status_name, e.name priority_name, c.name category_name, v.name version_name,"
					+ " a.type a_type, a.firstname a_first, a.lastname a_last, a.login a_login,"
					+ " u.type u_type, u.firstname u_first, u.lastname u_last, u.login u_login, par.subject parent_subject"
					+ " from issues i join projects p on p.id = i.project_id left join trackers t on t.id = i.tracker_id"
					+ " left join issue_statuses s on s.id = i.status_id left join enumerations e on e.id = i.priority_id"
					+ " left join issue_categories c on c.id = i.category_id left join versions v on v.id = i.fixed_version_id"
					+ " left join users a on a.id = i.author_id left join users u on u.id = i.assigned_to_id"
					+ " left join issues par on par.id = i.parent_id where"), r -> map(r)).forEach(m -> rows.put((Long) m.get("id"), m));
			if (cols.contains("parent.subject")) {
				List<Long> parents = rows.values().stream().map(m -> (Long) m.get("parent_id")).filter(Objects::nonNull).distinct().toList();
				if (!parents.isEmpty()) {
					visibleParents.addAll(db.queryList(access.issueVisibleCondition().and(SqlFragment.in("issues.id", parents)).toSql(
							"select issues.id from issues join projects on projects.id = issues.project_id where"), r -> r.getLong(1)));
				}
			}
			if (cols.contains("watcher_users")) {
				db.queryList(SqlFragment.in("w.watchable_id", ids).toSql("select w.watchable_id, u.type, u.firstname, u.lastname, u.login"
						+ " from watchers w join users u on u.id = w.user_id where w.watchable_type = 'Issue' and").append("order by w.id"),
						r -> new Object[] { r.getLong(1), userName(r.getString(2), r.getString(3), r.getString(4), r.getString(5)) })
						.forEach(o -> watchers.computeIfAbsent((Long) o[0], k -> new ArrayList<>()).add((String) o[1]));
			}
			if (cols.contains("spent_hours")) {
				// load_visible_spent_hours
				db.queryList(access.timeEntryVisibleCondition().and(SqlFragment.in("time_entries.issue_id", ids)).toSql(
						"select time_entries.issue_id, sum(time_entries.hours) from time_entries join projects on projects.id = time_entries.project_id"
								+ " where").append("group by time_entries.issue_id"), r -> new Object[] { r.getLong(1), r.getDouble(2) })
						.forEach(o -> spent.put((Long) o[0], (Double) o[1]));
			}
			if (cols.contains("total_spent_hours")) {
				db.queryList(access.timeEntryVisibleCondition().and(SqlFragment.in("parent.id", ids)).toSql(
						"select parent.id, sum(time_entries.hours) from time_entries join projects on projects.id = time_entries.project_id"
								+ " join issues on issues.id = time_entries.issue_id join issues parent on parent.root_id = issues.root_id"
								+ " and parent.lft <= issues.lft and parent.rgt >= issues.rgt where").append("group by parent.id"),
						r -> new Object[] { r.getLong(1), r.getDouble(2) }).forEach(o -> totalSpent.put((Long) o[0], (Double) o[1]));
			}
			if (cols.contains("last_updated_by") || cols.contains("last_notes")) {
				SqlFragment notes = notesVisible(access);
				if (cols.contains("last_updated_by")) {
					db.queryList(notes.and(SqlFragment.in("journals.journalized_id", ids)).toSql("select j.journalized_id, u.type, u.firstname,"
							+ " u.lastname, u.login from journals j left join users u on u.id = j.user_id where j.id in (select max(journals.id)"
							+ " from journals join issues on issues.id = journals.journalized_id join projects on projects.id = issues.project_id"
							+ " where journals.journalized_type = 'Issue' and").append("group by journals.journalized_id)"), r -> new Object[] {
									r.getLong(1), userName(r.getString(2), r.getString(3), r.getString(4), r.getString(5)) })
							.forEach(o -> lastUpdatedBy.put((Long) o[0], (String) o[1]));
				}
				if (cols.contains("last_notes")) {
					db.queryList(notes.and(SqlFragment.in("journals.journalized_id", ids)).toSql("select j.journalized_id, j.notes from journals j"
							+ " where j.id in (select max(journals.id) from journals join issues on issues.id = journals.journalized_id"
							+ " join projects on projects.id = issues.project_id where journals.journalized_type = 'Issue'"
							+ " and journals.notes <> '' and").append("group by journals.journalized_id)"), r -> new Object[] { r.getLong(1),
									r.getString(2) }).forEach(o -> lastNotes.put((Long) o[0], (String) o[1]));
				}
			}
			if (cols.contains("relations")) {
				loadRelations(ids);
			}
			if (cols.contains("attachments")) {
				db.queryList(SqlFragment.in("container_id", ids).toSql("select container_id, filename from attachments where container_type = 'Issue'"
						+ " and").append("order by created_on, id"), r -> new Object[] { r.getLong(1), r.getString(2) })
						.forEach(o -> attachments.computeIfAbsent((Long) o[0], k -> new ArrayList<>()).add((String) o[1]));
			}
			if (cols.stream().anyMatch(c -> c.startsWith("cf_"))) {
				db.queryList(SqlFragment.in("customized_id", ids).toSql("select customized_id, custom_field_id, `value` from custom_values"
						+ " where customized_type = 'Issue' and").append("order by id"), r -> new Object[] { r.getLong(1), r.getLong(2),
								r.getString(3) })
						.forEach(o -> customValues.computeIfAbsent((Long) o[0], k -> new HashMap<>())
								.computeIfAbsent((Long) o[1], k -> new ArrayList<>()).add((String) o[2]));
			}
		}

		private Map<String, Object> map(Row r) throws java.sql.SQLException {
			Map<String, Object> m = new HashMap<>();
			m.put("id", r.getLong("id"));
			m.put("project_id", r.getLong("project_id"));
			m.put("parent_id", r.getNullableLong("parent_id"));
			m.put("root_id", r.getNullableLong("root_id"));
			m.put("lft", r.getNullableInt("lft"));
			m.put("rgt", r.getNullableInt("rgt"));
			m.put("subject", r.getString("subject"));
			m.put("description", r.getString("description"));
			m.put("start_date", r.getLocalDate("start_date"));
			m.put("due_date", r.getLocalDate("due_date"));
			double est = r.getDouble("estimated_hours");
			m.put("estimated_hours", r.resultSet().wasNull() ? null : est);
			m.put("done_ratio", r.getNullableInt("done_ratio"));
			m.put("created_on", r.getInstant("created_on"));
			m.put("updated_on", r.getInstant("updated_on"));
			m.put("closed_on", r.getInstant("closed_on"));
			m.put("is_private", r.getBoolean("is_private"));
			m.put("project", r.getString("project_name"));
			m.put("tracker", r.getString("tracker_name"));
			m.put("status", r.getString("status_name"));
			m.put("priority", r.getString("priority_name"));
			m.put("category", r.getString("category_name"));
			m.put("fixed_version", r.getString("version_name"));
			m.put("author", r.getString("a_type") == null ? null
					: userName(r.getString("a_type"), r.getString("a_first"), r.getString("a_last"), r.getString("a_login")));
			m.put("assigned_to", r.getString("u_type") == null ? null
					: userName(r.getString("u_type"), r.getString("u_first"), r.getString("u_last"), r.getString("u_login")));
			m.put("parent.subject", r.getString("parent_subject"));
			return m;
		}

		/** {@code load_visible_relations}, each as {@code IssueRelation#to_s(issue)}, sorted ({@code IssueRelation#<=>}). */
		private void loadRelations(List<Long> ids) {
			SqlFragment visible = access.issueVisibleCondition();
			record Rel(long id, long from, long to, String type, Integer delay) {
			}
			List<Rel> rels = new ArrayList<>();
			db.queryList(visible.and(SqlFragment.in("ir.issue_from_id", ids)).toSql("select ir.id, ir.issue_from_id, ir.issue_to_id, ir.relation_type,"
					+ " ir.delay from issue_relations ir join issues on issues.id = ir.issue_to_id join projects on projects.id = issues.project_id"
					+ " where"), r -> new Rel(r.getLong(1), r.getLong(2), r.getLong(3), r.getString(4), r.getNullableInt(5))).forEach(rels::add);
			db.queryList(visible.and(SqlFragment.in("ir.issue_to_id", ids)).toSql("select ir.id, ir.issue_from_id, ir.issue_to_id, ir.relation_type,"
					+ " ir.delay from issue_relations ir join issues on issues.id = ir.issue_from_id join projects on projects.id = issues.project_id"
					+ " where"), r -> new Rel(r.getLong(1), r.getLong(2), r.getLong(3), r.getString(4), r.getNullableInt(5))).forEach(rels::add);
			for (long id : ids) {
				// relations_from of the issue (the other one visible), then relations_to, sorted by type order, then id
				Map<Long, Rel> mine = new LinkedHashMap<>();
				rels.stream().filter(x -> x.from() == id || x.to() == id).forEach(x -> mine.putIfAbsent(x.id(), x));
				List<Rel> ordered = new ArrayList<>(mine.values());
				ordered.sort(Comparator.comparingInt((Rel x) -> ORDER.getOrDefault(x.type(), 99)).thenComparingLong(Rel::id));
				List<String> texts = new ArrayList<>();
				for (Rel x : ordered) {
					boolean from = x.from() == id;
					String label = from ? NAME.get(x.type()) : SYM_NAME.get(x.type());
					List<String> s = new ArrayList<>();
					s.add(l.t(label == null ? "label_relates_to" : label));
					if (x.delay() != null && x.delay() != 0) {
						s.add("(" + l.days(x.delay()) + ")");
					}
					s.add("#" + (from ? x.to() : x.from()));
					texts.add(String.join(" ", s));
				}
				relations.put(id, texts);
			}
		}

		String value(long id, String col) {
			Map<String, Object> m = rows.get(id);
			if (m == null) {
				return "";
			}
			return switch (col) {
				case "id" -> String.valueOf(id);
				case "project", "tracker", "status", "priority", "subject", "category", "fixed_version", "author", "assigned_to" -> nz(
						(String) m.get(col));
				case "parent" -> m.get("parent_id") == null ? "" : String.valueOf(m.get("parent_id"));
				case "parent.subject" -> m.get("parent_id") != null && visibleParents.contains((Long) m.get("parent_id"))
						? nz((String) m.get("parent.subject")) : "";
				case "watcher_users" -> access.allowedTo("view_issue_watchers", (Long) m.get("project_id"))
						? String.join("\n", watchers.getOrDefault(id, List.of())) : "";
				case "updated_on", "created_on", "closed_on" -> time((Instant) m.get(col), l, ctx);
				case "start_date", "due_date" -> date((LocalDate) m.get(col), l);
				case "estimated_hours" -> hours((Double) m.get("estimated_hours"));
				case "estimated_remaining_hours" -> {
					Double est = (Double) m.get("estimated_hours");
					Integer done = (Integer) m.get("done_ratio");
					yield est == null ? "0" : hours(est * (100 - (done == null ? 0 : done)) / 100);
				}
				case "total_estimated_hours" -> {
					Integer lft = (Integer) m.get("lft");
					Integer rgt = (Integer) m.get("rgt");
					if (lft == null || rgt == null || rgt - lft == 1) {
						yield hours((Double) m.get("estimated_hours"));
					}
					Double sum = db.queryOne(access.issueVisibleCondition().and(SqlFragment.of("issues.root_id = ? AND issues.lft >= ?"
							+ " AND issues.rgt <= ?", m.get("root_id"), lft, rgt)).toSql("select coalesce(sum(issues.estimated_hours), 0) from issues"
									+ " join projects on projects.id = issues.project_id where"), r -> r.getDouble(1)).orElse(0.0);
					yield hours(sum);
				}
				case "spent_hours" -> hours(spent.getOrDefault(id, 0.0));
				case "total_spent_hours" -> hours(totalSpent.getOrDefault(id, 0.0));
				case "done_ratio" -> m.get("done_ratio") == null ? "" : String.valueOf(m.get("done_ratio"));
				case "last_updated_by" -> nz(lastUpdatedBy.get(id));
				case "relations" -> String.join(", ", relations.getOrDefault(id, List.of()));
				case "attachments" -> String.join("\n", attachments.getOrDefault(id, List.of()));
				case "is_private" -> (Boolean) m.get("is_private") ? l.yes() : l.no();
				case "description" -> nz((String) m.get("description"));
				case "last_notes" -> nz(lastNotes.get(id));
				default -> col.startsWith("cf_") ? customValue(id, (Long) m.get("project_id"), Long.parseLong(col.substring(3))) : "";
			};
		}

		/** {@code QueryCustomFieldColumn#value_object} formatted: the values (sorted when several), nothing when not visible. */
		private String customValue(long issueId, long projectId, long cfId) {
			CustomField cf = cfs.get(cfId);
			if (cf == null || !masters.visibleBy(cf, projectId, access)) {
				return "";
			}
			List<String> values = customValues.getOrDefault(issueId, Map.of()).get(cfId);
			if (values == null || values.isEmpty()) {
				return "";
			}
			List<String> sorted = new ArrayList<>(values);
			if (sorted.size() > 1) {
				sorted.sort(Comparator.comparing(v -> v == null ? "" : v));
			}
			List<String> out = new ArrayList<>();
			for (String v : sorted) {
				String f = formatCustom(cf, v);
				if (f != null) {
					out.add(f);
				}
			}
			if (out.isEmpty()) {
				return null; // the formatted value is nil: an empty, unquoted field
			}
			return String.join(", ", out);
		}

		private String formatCustom(CustomField cf, String v) {
			if (v == null || v.isEmpty()) {
				return null;
			}
			return switch (cf.fieldFormat()) {
				case "bool" -> "1".equals(v) ? l.yes() : "0".equals(v) ? l.no() : null;
				case "date" -> {
					try {
						yield date(LocalDate.parse(v), l);
					} catch (RuntimeException e) {
						yield v;
					}
				}
				case "float" -> {
					try {
						yield hours(Double.parseDouble(v));
					} catch (NumberFormatException e) {
						yield v;
					}
				}
				case "user" -> db.queryOne(PreparedSql.of("select type, firstname, lastname, login from users where id = ?", v.matches("\\d{1,18}")
						? Long.parseLong(v) : -1L), r -> userName(r.getString(1), r.getString(2), r.getString(3), r.getString(4))).orElse(v);
				case "version" -> db.queryOne(PreparedSql.of("select name from versions where id = ?", v.matches("\\d{1,18}") ? Long.parseLong(v)
						: -1L), r -> r.getString(1)).orElse(v);
				default -> v;
			};
		}
	}

	private static final Map<String, Integer> ORDER = Map.of("relates", 1, "duplicates", 2, "duplicated", 3, "blocks", 4, "blocked", 5,
			"precedes", 6, "follows", 7, "copied_to", 8, "copied_from", 9);
	private static final Map<String, String> NAME = Map.of("relates", "label_relates_to", "duplicates", "label_duplicates", "duplicated",
			"label_duplicated_by", "blocks", "label_blocks", "blocked", "label_blocked_by", "precedes", "label_precedes", "follows",
			"label_follows", "copied_to", "label_copied_to", "copied_from", "label_copied_from");
	private static final Map<String, String> SYM_NAME = Map.of("relates", "label_relates_to", "duplicates", "label_duplicated_by", "duplicated",
			"label_duplicates", "blocks", "label_blocked_by", "blocked", "label_blocks", "precedes", "label_follows", "follows", "label_precedes",
			"copied_to", "label_copied_from", "copied_from", "label_copied_to");

	/** {@code Journal.visible_notes_condition(user, skip_pre_condition: true)} on {@code journals}. */
	private static SqlFragment notesVisible(AccessControl access) {
		SqlFragment perm = access.projectCondition("view_private_notes", true);
		Long uid = access.userIdForConditions();
		List<Object> args = new ArrayList<>();
		args.add(false);
		args.add(uid == null ? -1L : uid);
		args.addAll(perm.args());
		return access.issueVisibleCondition().and(new SqlFragment("(journals.private_notes = ? OR journals.user_id = ? OR (" + perm.sql()
				+ "))", args));
	}

	// =========================================================================================
	// spent time
	// =========================================================================================

	/** {@code TimeEntryQuery#available_columns}. */
	public List<String> availableTimeEntryColumns(Long projectId, AccessControl access) {
		List<String> c = new ArrayList<>(List.of("project", "spent_on", "created_on", "tweek", "author", "user", "activity", "issue",
				"issue.tracker", "issue.parent", "issue.status", "issue.category", "issue.fixed_version", "comments", "hours"));
		masters.customFields("TimeEntryCustomField").stream().filter(cf -> cf.visible() || access.admin()).forEach(cf -> c.add("cf_" + cf.id()));
		new IssueFilterSql(db, access, null, projectId).visibleCustomFields().forEach(cf -> c.add("issue.cf_" + cf.id()));
		return c;
	}

	/** The time entries of the query as CSV (all of them). */
	public byte[] timeEntries(Long projectId, List<IssueQuery.Filter> filters, List<IssueQuery.Sort> sort, List<String> requested,
			String language, String encoding, String separator, AccessControl access, QueryContext ctx) {
		CsvLocale l = CsvLocale.of(language);
		List<String> available = availableTimeEntryColumns(projectId, access);
		List<String> cols = columns(available, requested, TimeEntryService.defaultColumns(projectId != null));
		List<Long> ids = new TimeEntryService(db, settings, java.time.Clock.systemUTC()).ids(projectId, filters, sort, access, ctx);
		CsvWriter w = new CsvWriter(encoding == null || encoding.isBlank() ? l.encoding() : encoding, separator);
		Map<Long, CustomField> cfs = new HashMap<>();
		masters.customFields("IssueCustomField").forEach(cf -> cfs.put(cf.id(), cf));
		masters.customFields("TimeEntryCustomField").forEach(cf -> cfs.put(cf.id(), cf));
		w.row(cols.stream().map(c -> c.startsWith("issue.cf_") ? cfs.get(Long.parseLong(c.substring(9))).name()
				: c.startsWith("cf_") ? cfs.get(Long.parseLong(c.substring(3))).name() : l.t(c)).toList());
		if (ids.isEmpty()) {
			return w.toBytes();
		}
		Map<Long, Map<String, Object>> rows = new LinkedHashMap<>();
		db.queryList(SqlFragment.in("te.id", ids).toSql("select te.id, te.project_id, te.issue_id, te.spent_on, te.created_on, te.tweek, te.hours,"
				+ " te.comments, p.name project_name, a.type a_type, a.firstname a_first, a.lastname a_last, a.login a_login,"
				+ " u.type u_type, u.firstname u_first, u.lastname u_last, u.login u_login, e.name activity_name from time_entries te"
				+ " join projects p on p.id = te.project_id left join users a on a.id = te.author_id left join users u on u.id = te.user_id"
				+ " left join enumerations e on e.id = te.activity_id where"), r -> {
					Map<String, Object> m = new HashMap<>();
					m.put("id", r.getLong("id"));
					m.put("project_id", r.getLong("project_id"));
					m.put("issue_id", r.getNullableLong("issue_id"));
					m.put("spent_on", r.getLocalDate("spent_on"));
					m.put("created_on", r.getInstant("created_on"));
					m.put("tweek", r.getNullableInt("tweek"));
					m.put("hours", r.getDouble("hours"));
					m.put("comments", r.getString("comments"));
					m.put("project", r.getString("project_name"));
					m.put("author", r.getString("a_type") == null ? null
							: userName(r.getString("a_type"), r.getString("a_first"), r.getString("a_last"), r.getString("a_login")));
					m.put("user", r.getString("u_type") == null ? null
							: userName(r.getString("u_type"), r.getString("u_first"), r.getString("u_last"), r.getString("u_login")));
					m.put("activity", r.getString("activity_name"));
					return m;
				}).forEach(m -> rows.put((Long) m.get("id"), m));
		// the issues and their parents, and which ones the user may see
		Set<Long> issueIds = new LinkedHashSet<>();
		rows.values().forEach(m -> {
			if (m.get("issue_id") != null) {
				issueIds.add((Long) m.get("issue_id"));
			}
		});
		Map<Long, Map<String, Object>> issues = new HashMap<>();
		Set<Long> visible = new HashSet<>();
		if (!issueIds.isEmpty()) {
			loadIssues(issueIds, issues);
			Set<Long> parents = new LinkedHashSet<>();
			issues.values().forEach(m -> {
				if (m.get("parent_id") != null) {
					parents.add((Long) m.get("parent_id"));
				}
			});
			parents.removeAll(issues.keySet());
			if (!parents.isEmpty()) {
				loadIssues(parents, issues);
			}
			visible.addAll(db.queryList(access.issueVisibleCondition().and(SqlFragment.in("issues.id", issues.keySet())).toSql(
					"select issues.id from issues join projects on projects.id = issues.project_id where"), r -> r.getLong(1)));
		}
		Map<Long, Map<Long, List<String>>> cvs = new HashMap<>();
		if (cols.stream().anyMatch(c -> c.contains("cf_"))) {
			List<Object[]> list = new ArrayList<>();
			if (!issueIds.isEmpty()) {
				list.addAll(db.queryList(SqlFragment.in("customized_id", issueIds).toSql("select customized_type, customized_id, custom_field_id,"
						+ " `value` from custom_values where customized_type = 'Issue' and").append("order by id"), r -> new Object[] {
								r.getString(1), r.getLong(2), r.getLong(3), r.getString(4) }));
			}
			list.addAll(db.queryList(SqlFragment.in("customized_id", ids).toSql("select customized_type, customized_id, custom_field_id, `value`"
					+ " from custom_values where customized_type = 'TimeEntry' and").append("order by id"), r -> new Object[] { r.getString(1),
							r.getLong(2), r.getLong(3), r.getString(4) }));
			for (Object[] o : list) {
				long key = ("Issue".equals(o[0]) ? -1L : 1L) * (Long) o[1];
				cvs.computeIfAbsent(key, k -> new HashMap<>()).computeIfAbsent((Long) o[2], k -> new ArrayList<>()).add((String) o[3]);
			}
		}
		for (long id : ids) {
			Map<String, Object> m = rows.get(id);
			List<String> fields = new ArrayList<>();
			for (String c : cols) {
				Long issueId = (Long) m.get("issue_id");
				Map<String, Object> issue = issueId == null ? null : issues.get(issueId);
				boolean issueVisible = issueId != null && visible.contains(issueId);
				fields.add(switch (c) {
					case "project", "author", "user", "activity", "comments" -> nz((String) m.get(c));
					case "spent_on" -> date((LocalDate) m.get("spent_on"), l);
					case "created_on" -> time((Instant) m.get("created_on"), l, ctx);
					case "tweek" -> m.get("tweek") == null ? "" : String.valueOf(m.get("tweek"));
					case "hours" -> hours((Double) m.get("hours"));
					case "issue" -> issue == null ? "" : issueText(issue, issueVisible);
					case "issue.tracker", "issue.status", "issue.category", "issue.fixed_version" -> issue != null && issueVisible
							? nz((String) issue.get(c.substring(6))) : "";
					case "issue.parent" -> {
						if (issue == null || !issueVisible || issue.get("parent_id") == null) {
							yield "";
						}
						Map<String, Object> parent = issues.get((Long) issue.get("parent_id"));
						yield parent == null ? "#" + issue.get("parent_id") : issueText(parent, visible.contains((Long) issue.get("parent_id")));
					}
					default -> {
						if (c.startsWith("issue.cf_")) {
							long cfId = Long.parseLong(c.substring(9));
							CustomField cf = cfs.get(cfId);
							yield issue == null || cf == null || !masters.visibleBy(cf, (Long) issue.get("project_id"), access) ? ""
									: joinValues(cf, cvs.getOrDefault(-issueId, Map.of()).get(cfId), l);
						}
						if (c.startsWith("cf_")) {
							long cfId = Long.parseLong(c.substring(3));
							CustomField cf = cfs.get(cfId);
							yield cf == null ? "" : joinValues(cf, cvs.getOrDefault(id, Map.of()).get(cfId), l);
						}
						yield "";
					}
				});
			}
			w.row(fields);
		}
		return w.toBytes();
	}

	private static String issueText(Map<String, Object> issue, boolean visible) {
		return visible ? nz((String) issue.get("tracker")) + " #" + issue.get("id") + ": " + nz((String) issue.get("subject"))
				: "#" + issue.get("id");
	}

	private void loadIssues(Set<Long> ids, Map<Long, Map<String, Object>> into) {
		db.queryList(SqlFragment.in("i.id", ids).toSql("select i.id, i.project_id, i.parent_id, i.subject, t.name tracker_name, s.name status_name,"
				+ " c.name category_name, v.name version_name from issues i left join trackers t on t.id = i.tracker_id"
				+ " left join issue_statuses s on s.id = i.status_id left join issue_categories c on c.id = i.category_id"
				+ " left join versions v on v.id = i.fixed_version_id where"), r -> {
					Map<String, Object> m = new HashMap<>();
					m.put("id", r.getLong("id"));
					m.put("project_id", r.getLong("project_id"));
					m.put("parent_id", r.getNullableLong("parent_id"));
					m.put("subject", r.getString("subject"));
					m.put("tracker", r.getString("tracker_name"));
					m.put("status", r.getString("status_name"));
					m.put("category", r.getString("category_name"));
					m.put("fixed_version", r.getString("version_name"));
					return m;
				}).forEach(m -> into.put((Long) m.get("id"), m));
	}

	private String joinValues(CustomField cf, List<String> values, CsvLocale l) {
		if (values == null || values.isEmpty()) {
			return "";
		}
		List<String> out = new ArrayList<>();
		List<String> sorted = new ArrayList<>(values);
		if (sorted.size() > 1) {
			sorted.sort(Comparator.comparing(v -> v == null ? "" : v));
		}
		for (String v : sorted) {
			if (v != null && !v.isEmpty()) {
				out.add(switch (cf.fieldFormat()) {
					case "bool" -> "1".equals(v) ? l.yes() : l.no();
					case "float" -> hours(Double.parseDouble(v));
					default -> v;
				});
			}
		}
		return out.isEmpty() ? null : String.join(", ", out);
	}
}
