/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.gantt;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.issue.query.IssueQuery;
import org.tamacat.tickets.issue.query.IssueQueryService;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.AccountService;
import org.tamacat.tickets.version.VersionService;

/**
 * Redmine 7.0.3's Gantt chart (T-606): {@code GanttsController#show} and
 * {@code Redmine::Helpers::Gantt}. Read only (no dates are changed from the chart, no PDF or PNG).
 * <ul>
 * <li>the window: {@code months} months from {@code year} / {@code month} (else this month), at a
 * {@code zoom} of 1..4 (a day is 2^zoom pixels); zoom and months are kept in the user's
 * preferences ({@code gantt_zoom}, {@code gantt_months}) as Redmine does;</li>
 * <li>the rows: the projects of the query's issues and their visible ancestors (as a tree), in each
 * its issues without a version, then the versions of its issues ({@code Version#<=>}) with their
 * issues; the issues sorted by their ancestors' start dates and ids, as a tree; at most
 * {@code gantt_items_limit} rows;</li>
 * <li>the bars in pixels as {@code Gantt#coordinates} computes them (the done and late parts
 * included), the labels and the relations (blocks, precedes) between the issues shown.</li>
 * </ul>
 */
public final class GanttService {

	public static final String MODULE = "gantt";

	/** The window: months from the first day of a month, and the zoom. */
	public record Window(int yearFrom, int monthFrom, int months, int zoom, LocalDate dateFrom, LocalDate dateTo) {

		/** Pixels for one day: 2^zoom. */
		public int dayWidth() {
			return 1 << zoom;
		}
	}

	/** {@code Gantt#coordinates} in pixels; null when not set. */
	public record Coords(Integer start, Integer end, Integer barStart, Integer barEnd, Integer barProgressEnd, Integer barLateEnd) {
		static final Coords NONE = new Coords(null, null, null, null, null, null);
	}

	/** The issue fields a row shows (subject, tooltip). */
	public record IssueInfo(long id, String tracker, String subject, String status, boolean closed, java.time.Instant closedOn,
			String priority, String assignedTo, LocalDate startDate, LocalDate dueDate, int doneRatio, long projectId, String projectName) {
	}

	/**
	 * One row: a project, a version or an issue. {@code level} is the depth of the tree;
	 * {@code hasChildren} draws the expander. {@code label} is null when the row has no line.
	 */
	public record Row(String kind, long id, int level, String name, String identifier, boolean hasChildren, Coords coords,
			boolean markers, String label, Set<String> classes, IssueInfo issue, Map<String, List<Long>> relations) {
	}

	public record Chart(Window window, List<Row> rows, boolean truncated, Integer maxRows) {
	}

	/** {@code Gantt::DRAW_TYPES}: the relations drawn. */
	public static final List<String> DRAW_TYPES = List.of("blocks", "precedes");

	private final Database db;
	private final SettingsRepository settings;
	private final Clock clock;

	public GanttService(Database db, SettingsRepository settings, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	// ---- the window -----------------------------------------------------------------------------

	/**
	 * {@code Gantt#initialize}: the window from the parameters, else the user's preferences, else
	 * this month, 6 months and zoom 2. A signed-in user's zoom and months are saved when they change.
	 */
	public Window window(String year, String month, String zoom, String months, Long userId, LocalDate today) {
		int yearFrom;
		int monthFrom;
		long y = rubyToI(year);
		if (y > 0) {
			yearFrom = (int) Math.min(y, 9999);
			long m = rubyToI(month);
			monthFrom = m >= 1 && m <= 12 ? (int) m : 1;
		} else {
			monthFrom = today.getMonthValue();
			yearFrom = today.getYear();
		}
		AccountService accounts = userId == null ? null : new AccountService(db, settings, clock);
		Map<Object, Object> prefs = accounts == null ? Map.of() : accounts.preferenceOthers(userId);
		Object prefZoom = pref(prefs, "gantt_zoom");
		Object prefMonths = pref(prefs, "gantt_months");
		long z = zoom != null ? rubyToI(zoom) : rubyToI(prefZoom == null ? null : String.valueOf(prefZoom));
		int zoomValue = z > 0 && z < 5 ? (int) z : 2;
		long n = months != null ? rubyToI(months) : rubyToI(prefMonths == null ? null : String.valueOf(prefMonths));
		int limit = settings.getInt("gantt_months_limit", 24);
		int monthsValue = n > 0 && n < limit + 1 ? (int) n : 6;
		if (accounts != null && (!Objects.equals(prefZoom, zoomValue) || !Objects.equals(prefMonths, monthsValue))) {
			// User.current.pref[:gantt_zoom], ...[:gantt_months] = @zoom, @months; preference.save
			accounts.savePreference(userId, "gantt_zoom", zoomValue);
			accounts.savePreference(userId, "gantt_months", monthsValue);
		}
		LocalDate from = LocalDate.of(yearFrom, monthFrom, 1);
		return new Window(yearFrom, monthFrom, monthsValue, zoomValue, from, from.plusMonths(monthsValue).minusDays(1));
	}

	private static Object pref(Map<Object, Object> prefs, String key) {
		for (Map.Entry<Object, Object> e : prefs.entrySet()) {
			if (key.equals(String.valueOf(e.getKey()).replaceFirst("^:", ""))) {
				return e.getValue() instanceof Number num ? (Object) num.intValue() : e.getValue();
			}
		}
		return null;
	}

	/** {@code gantt_items_limit}: null when blank. */
	public Integer maxRows() {
		String v = settings.raw("gantt_items_limit").map(String::strip).orElse("500");
		return v.isEmpty() ? null : (int) rubyToI(v);
	}

	/** {@code gantt_months_limit}. */
	public int monthsLimit() {
		return settings.getInt("gantt_months_limit", 24);
	}

	// ---- the chart ------------------------------------------------------------------------------

	private record Tree(long id, long rootId, int lft, int rgt) {
		boolean leaf() {
			return rgt - lft == 1;
		}

		boolean descendantOf(Tree a) {
			return rootId == a.rootId && lft > a.lft && rgt < a.rgt;
		}
	}

	private record ProjectNode(long id, String name, String identifier, int lft, int rgt, int status) {
	}

	private record VersionNode(Masters.Version version, String projectName, String projectIdentifier) {
	}

	/** The state of {@code Gantt#render}: rows so far and the limit. */
	private final class Render {
		final Window w;
		final LocalDate today;
		final Integer maxRows;
		final List<Row> rows = new ArrayList<>();
		boolean truncated;

		Render(Window w, LocalDate today, Integer maxRows) {
			this.w = w;
			this.today = today;
			this.maxRows = maxRows;
		}

		/** {@code render_object_row}: false when the limit is reached (MaxLinesLimitReached). */
		boolean add(Row r) {
			rows.add(r);
			if (maxRows != null && rows.size() >= maxRows) {
				truncated = true;
				return false;
			}
			return true;
		}
	}

	private static final class Stop extends RuntimeException {
		private static final long serialVersionUID = 1L;

		Stop() {
			super(null, null, false, false);
		}
	}

	/** {@code Gantt#render} for a valid query. */
	public Chart chart(IssueQuery query, AccessControl access, QueryContext ctx, Window w, Long projectId) {
		Integer maxRows = maxRows();
		List<IssueQueryService.Row> issues = new IssueQueryService(db, settings).ganttIssues(query, access, ctx, maxRows);
		Render r = new Render(w, ctx.today(), maxRows);
		if (issues.isEmpty()) {
			return new Chart(w, List.of(), false, maxRows);
		}
		Map<Long, Tree> tree = trees(issues);
		Map<Long, List<Object[]>> sortKeys = sortKeys(issues, tree);
		Map<Long, Map<String, List<Long>>> relations = relations(issues);
		Map<Long, Masters.Tracker> trackers = new MasterRepository(db).trackers().stream()
				.collect(Collectors.toMap(Masters.Tracker::id, t -> t, (a, b) -> a));
		Map<Long, List<IssueQueryService.Row>> byProject = new LinkedHashMap<>();
		issues.forEach(i -> byProject.computeIfAbsent(i.projectId(), k -> new ArrayList<>()).add(i));
		List<ProjectNode> projects = projects(byProject.keySet(), access);
		Map<Long, VersionNode> versions = versions(issues);
		Map<Long, VersionService.Progress> progress = new HashMap<>();
		VersionService versionService = new VersionService(db, settings, clock);

		try {
			List<ProjectNode> ancestors = new ArrayList<>();
			for (ProjectNode p : projects) {
				// Project.project_tree
				while (!ancestors.isEmpty() && !(p.lft() > ancestors.get(ancestors.size() - 1).lft()
						&& p.rgt() < ancestors.get(ancestors.size() - 1).rgt())) {
					ancestors.remove(ancestors.size() - 1);
				}
				int level = ancestors.size();
				renderProject(r, p, level, byProject.getOrDefault(p.id(), List.of()), tree, sortKeys, relations, trackers, versions,
						progress, versionService, access, projectId);
				ancestors.add(p);
			}
		} catch (Stop e) {
			// MaxLinesLimitReached
		}
		return new Chart(w, r.rows, r.truncated, maxRows);
	}

	private void renderProject(Render r, ProjectNode p, int level, List<IssueQueryService.Row> issues, Map<Long, Tree> tree,
			Map<Long, List<Object[]>> sortKeys, Map<Long, Map<String, List<Long>>> relations, Map<Long, Masters.Tracker> trackers,
			Map<Long, VersionNode> versions, Map<Long, VersionService.Progress> progress, VersionService versionService, AccessControl access,
			Long currentProject) {
		// line_for_project: the project's start and due dates
		LocalDate[] range = projectRange(p.id());
		Coords c = Coords.NONE;
		String label = null;
		if (range[0] != null && range[1] != null) {
			c = coordinates(r.w, range[0], range[1], null, r.today);
			label = p.name();
		}
		Set<String> classes = new LinkedHashSet<>();
		if (p.status() == AccessControl.PROJECT_ACTIVE && range[1] != null && range[1].isBefore(r.today)) {
			classes.add("overdue");
		}
		if (!r.add(new Row("project", p.id(), level, p.name(), p.identifier(), true, c, true, label, classes, null, null))) {
			throw new Stop();
		}
		// the issues without a version, then the versions and their issues
		renderIssues(r, issues.stream().filter(i -> i.fixedVersionId() == null).toList(), level + 1, issues, tree, sortKeys, relations,
				trackers);
		List<VersionNode> vs = issues.stream().map(IssueQueryService.Row::fixedVersionId).filter(Objects::nonNull).distinct()
				.map(versions::get).filter(Objects::nonNull).sorted(Comparator.comparing(VersionNode::version, VersionService.ORDER)).toList();
		for (VersionNode v : vs) {
			Masters.Version ver = v.version();
			VersionService.Progress pr = progress.computeIfAbsent(ver.id(), id -> versionService.progress(id, access));
			LocalDate start = versionStart(ver.id());
			Coords vc = Coords.NONE;
			String vlabel = null;
			if (ver.effectiveDate() != null && start != null) {
				vc = coordinates(r.w, start, ver.effectiveDate(), pr.completedPercent(), r.today);
				vlabel = ver.name() + " " + Math.round(pr.completedPercent()) + "%";
				if (currentProject == null || currentProject != ver.projectId()) {
					vlabel = v.projectName() + " -" + vlabel; // h("#{version.project} -") + label
				}
			}
			Set<String> vclasses = new LinkedHashSet<>();
			if (pr.completedPercent() != 100 && behindSchedule(start, ver.effectiveDate(), pr.completedPercent(), r.today)) {
				vclasses.add("behind-schedule");
			}
			if (ver.effectiveDate() != null && ver.effectiveDate().isBefore(r.today) && openCount(ver.id()) > 0) {
				vclasses.add("overdue");
			}
			if (!"open".equals(ver.status())) {
				vclasses.add("closed");
			}
			boolean hasIssues = db.queryOne(PreparedSql.of("select count(*) from issues where fixed_version_id = ?", ver.id()),
					x -> x.getLong(1)).orElse(0L) > 0;
			if (!r.add(new Row("version", ver.id(), level + 1, v.projectName() + " - " + ver.name(), v.projectIdentifier(), hasIssues, vc,
					true, vlabel, vclasses, null, null))) {
				throw new Stop();
			}
			renderIssues(r, issues.stream().filter(i -> Objects.equals(i.fixedVersionId(), ver.id())).toList(), level + 2, issues, tree,
					sortKeys, relations, trackers);
		}
	}

	/** {@code render_issues}: sorted by {@code sort_issue_logic}, nested under their ancestors among them. */
	private void renderIssues(Render r, List<IssueQueryService.Row> list, int level, List<IssueQueryService.Row> projectIssues,
			Map<Long, Tree> tree, Map<Long, List<Object[]>> sortKeys, Map<Long, Map<String, List<Long>>> relations,
			Map<Long, Masters.Tracker> trackers) {
		List<IssueQueryService.Row> sorted = new ArrayList<>(list);
		sorted.sort((a, b) -> compareKeys(sortKeys.get(a.id()), sortKeys.get(b.id())));
		List<Tree> ancestors = new ArrayList<>();
		for (IssueQueryService.Row i : sorted) {
			Tree t = tree.get(i.id());
			while (!ancestors.isEmpty() && !t.descendantOf(ancestors.get(ancestors.size() - 1))) {
				ancestors.remove(ancestors.size() - 1);
			}
			int depth = level + ancestors.size();
			// line_for_issue: due_before (the due date, else the version's)
			LocalDate dueBefore = i.dueDate();
			if (dueBefore == null && i.fixedVersionId() != null) {
				dueBefore = db.queryOne(PreparedSql.of("select effective_date from versions where id = ?", i.fixedVersionId()),
						x -> x.getLocalDate("effective_date")).orElse(null);
			}
			int done = i.doneRatio() == null ? 0 : i.doneRatio();
			Coords c = Coords.NONE;
			String label = null;
			if (dueBefore != null) {
				c = coordinates(r.w, i.startDate(), dueBefore, (double) done, r.today);
				label = i.statusName();
				Masters.Tracker tr = trackers.get(i.trackerId());
				if (tr == null || !tr.disabledCoreFields().contains("done_ratio")) {
					label += " " + done + "%";
				}
			}
			Set<String> classes = new LinkedHashSet<>();
			if (i.dueDate() != null && i.dueDate().isBefore(r.today) && !i.statusClosed()) {
				classes.add("overdue");
			}
			if (behindSchedule(i.startDate(), i.dueDate(), done, r.today)) {
				classes.add("behind-schedule");
			}
			if (i.statusClosed()) {
				classes.add("closed");
			}
			// has_children: children among the project's issues with the same version
			boolean hasChildren = !t.leaf() && projectIssues.stream().anyMatch(x -> Objects.equals(x.parentId(), i.id())
					&& Objects.equals(x.fixedVersionId(), i.fixedVersionId()));
			IssueInfo info = new IssueInfo(i.id(), i.trackerName(), i.subject(), i.statusName(), i.statusClosed(), i.closedOn(),
					i.priorityName(), i.assignedToName(), i.startDate(), i.dueDate(), done, i.projectId(), i.projectName());
			if (!r.add(new Row("issue", i.id(), depth, i.subject(), null, hasChildren, c, !t.leaf(), label, classes, info,
					relations.getOrDefault(i.id(), Map.of())))) {
				throw new Stop();
			}
			if (!t.leaf()) {
				ancestors.add(t);
			}
		}
	}

	/**
	 * {@code Issue#behind_schedule?}: the done ratio's date has come ({@code Version#behind_schedule?}
	 * is false at 100% besides; the caller checks that).
	 */
	static boolean behindSchedule(LocalDate start, LocalDate due, double percent, LocalDate today) {
		if (start == null || due == null) {
			return false;
		}
		long days = due.toEpochDay() - start.toEpochDay() + 1;
		LocalDate done = start.plusDays((long) Math.floor(days * percent / 100));
		return !done.isAfter(today);
	}

	/**
	 * {@code Gantt#coordinates} in pixels ({@code zoom} = 2^zoom per day). The progress date
	 * keeps its fraction of a day, as Ruby's {@code Date + Float} does.
	 */
	static Coords coordinates(Window w, LocalDate start, LocalDate end, Double progress, LocalDate today) {
		if (start == null || end == null || start.isAfter(w.dateTo()) || end.isBefore(w.dateFrom())) {
			return Coords.NONE;
		}
		double from = w.dateFrom().toEpochDay();
		double to = w.dateTo().toEpochDay();
		double s = start.toEpochDay();
		double e = end.toEpochDay();
		Double cStart = null;
		Double cEnd = null;
		double barStart;
		double barEnd;
		Double barProgressEnd = null;
		Double barLateEnd = null;
		if (s >= from) {
			cStart = s - from;
			barStart = s - from;
		} else {
			barStart = 0;
		}
		if (e <= to) {
			cEnd = e - from + 1;
			barEnd = e - from + 1;
		} else {
			barEnd = to - from + 1;
		}
		if (progress != null) {
			double progressDate = s + (e - s + 1) * (progress / 100.0);
			if (progressDate > from && progressDate > s) {
				barProgressEnd = progressDate < to ? progressDate - from : to - from + 1;
			}
			double t = today.toEpochDay();
			if (progressDate <= t) {
				double late = Math.min(t, e) + 1;
				if (late > from && late > s) {
					barLateEnd = late < to ? late - from : to - from + 1;
				}
			}
		}
		int zoom = w.dayWidth();
		return new Coords(px(cStart, zoom), px(cEnd, zoom), px(barStart, zoom), px(barEnd, zoom), px(barProgressEnd, zoom),
				px(barLateEnd, zoom));
	}

	private static Integer px(Double days, int zoom) {
		return days == null ? null : (int) Math.floor(days * zoom);
	}

	// ---- data -----------------------------------------------------------------------------------

	private Map<Long, Tree> trees(List<IssueQueryService.Row> issues) {
		Map<Long, Tree> out = new HashMap<>();
		for (List<Long> chunk : chunks(issues.stream().map(IssueQueryService.Row::id).toList())) {
			db.queryList(SqlFragment.in("id", chunk).toSql("select id, root_id, lft, rgt from issues where"),
					r -> new Tree(r.getLong(1), r.getLong(2), r.getInt(3), r.getInt(4))).forEach(t -> out.put(t.id(), t));
		}
		return out;
	}

	/**
	 * {@code sort_issue_logic}: [start date (or the Julian epoch), id] of each ancestor (all of
	 * them, seen or not) and of the issue, from the root.
	 */
	private Map<Long, List<Object[]>> sortKeys(List<IssueQueryService.Row> issues, Map<Long, Tree> tree) {
		Map<Long, List<Object[]>> out = new HashMap<>();
		for (IssueQueryService.Row i : issues) {
			Tree t = tree.get(i.id());
			List<Object[]> keys = new ArrayList<>(db.queryList(PreparedSql.of("select start_date, id from issues where root_id = ? and lft < ?"
					+ " and rgt > ? order by lft", t.rootId(), t.lft(), t.rgt()), r -> new Object[] { r.getLocalDate("start_date"), r.getLong(2) }));
			keys.add(new Object[] { i.startDate(), i.id() });
			out.put(i.id(), keys);
		}
		return out;
	}

	/** Ruby's Array#<=> of [[date, id], ...] (no date: {@code Date.new}, before any). */
	static int compareKeys(List<Object[]> a, List<Object[]> b) {
		for (int k = 0; k < Math.min(a.size(), b.size()); k++) {
			LocalDate da = (LocalDate) a.get(k)[0];
			LocalDate db = (LocalDate) b.get(k)[0];
			int c = da == null ? (db == null ? 0 : -1) : db == null ? 1 : da.compareTo(db);
			if (c != 0) {
				return c;
			}
			c = Long.compare((Long) a.get(k)[1], (Long) b.get(k)[1]);
			if (c != 0) {
				return c;
			}
		}
		return Integer.compare(a.size(), b.size());
	}

	/** {@code Gantt#relations}: blocks and precedes between the issues shown, by the issue they start from. */
	private Map<Long, Map<String, List<Long>>> relations(List<IssueQueryService.Row> issues) {
		List<Long> ids = issues.stream().map(IssueQueryService.Row::id).toList();
		Map<Long, Map<String, List<Long>>> out = new HashMap<>();
		if (ids.isEmpty()) {
			return out;
		}
		Set<Long> shown = Set.copyOf(ids);
		for (List<Long> chunk : chunks(ids)) {
			db.queryList(SqlFragment.join("AND", List.of(SqlFragment.in("issue_from_id", chunk), SqlFragment.of("relation_type in (?, ?)", DRAW_TYPES.get(0), DRAW_TYPES.get(1))))
					.toSql("select issue_from_id, issue_to_id, relation_type from issue_relations where").append("order by id"),
					r -> new Object[] { r.getLong(1), r.getLong(2), r.getString(3) }).forEach(x -> {
						if (shown.contains((Long) x[1])) {
							out.computeIfAbsent((Long) x[0], k -> new LinkedHashMap<>()).computeIfAbsent((String) x[2], k -> new ArrayList<>())
									.add((Long) x[1]);
						}
					});
		}
		return out;
	}

	/**
	 * {@code Gantt#projects}: the visible projects that are the issues' projects or their
	 * ancestors, by {@code lft}.
	 */
	private List<ProjectNode> projects(Set<Long> ids, AccessControl access) {
		return db.queryList(SqlFragment.join("AND", List.of(access.projectCondition("view_project"), SqlFragment.in("child.id", ids)))
				.toSql("select distinct projects.id, projects.name, projects.identifier, projects.lft, projects.rgt, projects.status from projects"
						+ " join projects child on projects.lft <= child.lft and projects.rgt >= child.rgt where")
				.append("order by projects.lft ASC"),
				r -> new ProjectNode(r.getLong(1), r.getString(2), r.getString(3), r.getInt(4), r.getInt(5), r.getInt(6)));
	}

	/** {@code Version.where(id: ...)}: the versions of the issues, with their projects. */
	private Map<Long, VersionNode> versions(List<IssueQueryService.Row> issues) {
		List<Long> ids = issues.stream().map(IssueQueryService.Row::fixedVersionId).filter(Objects::nonNull).distinct().toList();
		Map<Long, VersionNode> out = new HashMap<>();
		if (ids.isEmpty()) {
			return out;
		}
		db.queryList(SqlFragment.in("v.id", ids).toSql("select v.id, v.project_id, v.name, v.description, v.effective_date, v.created_on,"
				+ " v.updated_on, v.wiki_page_title, v.status, v.sharing, p.name, p.identifier from versions v join projects p on p.id = v.project_id where"),
				r -> new VersionNode(new Masters.Version(r.getLong(1), r.getLong(2), r.getString(3), r.getString(4), r.getLocalDate("effective_date"),
						r.getInstant("created_on"), r.getInstant("updated_on"), r.getString(8), r.getString(9), r.getString(10)), r.getString(11),
						r.getString(12))).forEach(v -> out.put(v.version().id(), v));
		return out;
	}

	/** {@code Version#start_date}: the earliest start date of its issues. */
	private LocalDate versionStart(long versionId) {
		return db.queryOne(PreparedSql.of("select min(start_date) from issues where fixed_version_id = ?", versionId),
				r -> r.getLocalDate(1)).orElse(null);
	}

	private int openCount(long versionId) {
		return db.queryOne(PreparedSql.of("select count(*) from issues i join issue_statuses s on s.id = i.status_id"
				+ " where i.fixed_version_id = ? and s.is_closed = ?", versionId, false), r -> r.getInt(1)).orElse(0);
	}

	/**
	 * {@code Project#start_date} / {@code due_date}: from its issues, its shared versions' dates
	 * and the issues of those versions.
	 */
	private LocalDate[] projectRange(long projectId) {
		List<LocalDate> starts = new ArrayList<>();
		List<LocalDate> dues = new ArrayList<>();
		db.queryOne(PreparedSql.of("select min(start_date), max(due_date) from issues where project_id = ?", projectId), r -> {
			add(starts, r.getLocalDate(1));
			add(dues, r.getLocalDate(2));
			return null;
		});
		List<Masters.Version> shared = new MasterRepository(db).sharedVersions(projectId);
		shared.stream().map(Masters.Version::effectiveDate).filter(Objects::nonNull).min(Comparator.naturalOrder()).ifPresent(starts::add);
		shared.stream().map(Masters.Version::effectiveDate).filter(Objects::nonNull).max(Comparator.naturalOrder()).ifPresent(dues::add);
		List<Long> ids = shared.stream().map(Masters.Version::id).toList();
		if (!ids.isEmpty()) {
			db.queryOne(SqlFragment.in("fixed_version_id", ids).toSql("select min(start_date), max(due_date) from issues where"), r -> {
				add(starts, r.getLocalDate(1));
				add(dues, r.getLocalDate(2));
				return null;
			});
		}
		return new LocalDate[] { starts.stream().min(Comparator.naturalOrder()).orElse(null), dues.stream().max(Comparator.naturalOrder()).orElse(null) };
	}

	private static void add(List<LocalDate> list, LocalDate d) {
		if (d != null) {
			list.add(d);
		}
	}

	private static List<List<Long>> chunks(List<Long> ids) {
		List<List<Long>> out = new ArrayList<>();
		for (int i = 0; i < ids.size(); i += 500) {
			out.add(ids.subList(i, Math.min(ids.size(), i + 500)));
		}
		return out;
	}

	/** Ruby's {@code String#to_i}: the leading integer, else 0. */
	static long rubyToI(String s) {
		if (s == null) {
			return 0;
		}
		java.util.regex.Matcher x = java.util.regex.Pattern.compile("\\A\\s*([+-]?\\d+)").matcher(s);
		if (!x.find()) {
			return 0;
		}
		try {
			return Long.parseLong(x.group(1));
		} catch (NumberFormatException e) {
			return x.group(1).startsWith("-") ? Long.MIN_VALUE : Long.MAX_VALUE;
		}
	}
}
