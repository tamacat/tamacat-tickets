/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.version;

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
import java.util.Optional;
import java.util.Set;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.master.Masters.Tracker;
import org.tamacat.tickets.master.Masters.Version;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.AccountService;
import org.tamacat.tickets.user.UserAccount;

/**
 * The roadmap and the version page as Redmine 7.0.3's {@code VersionsController#index / #show}
 * (T-204, DESIGN.md 5.11): the versions the project uses (shared ones and, with subprojects, the
 * subprojects' visible ones) in {@code Version#<=>} order, completed versions apart, the related
 * issues of the selected trackers, and the progress of the visible issues of a version
 * ({@code FixedIssuesExtension}: closed and done ratio weighted by the estimated time).
 */
public final class VersionService {

	public record ProjectRef(long id, String identifier, String name) {
	}

	/** A related issue: the subject line of {@code link_to_issue}. */
	public record IssueItem(long id, ProjectRef project, String tracker, String subject, String status, boolean closed, Long assignedToId,
			String assignedToName) {
	}

	/**
	 * The issues of a version: counts, and the percentages of {@code closed_percent} /
	 * {@code completed_percent} (fractions as Redmine computes them; the page shows {@code %i}).
	 */
	public record Progress(int total, int open, int closed, double closedPercent, double completedPercent) {
	}

	public record CustomValue(long fieldId, String name, String value) {
	}

	/**
	 * A version as the roadmap shows it. {@code completed}: {@code Version#completed?};
	 * {@code wikiPageTitle}: the title of the found page of {@code wiki_page_title} (or null).
	 */
	public record VersionItem(Version version, ProjectRef project, boolean completed, Progress progress, boolean manageable,
			String wikiPageTitle, Long wikiPageId, List<CustomValue> customValues) {
	}

	public record Roadmap(ProjectRef project, List<Tracker> trackers, List<Long> selectedTrackerIds, boolean withSubprojects,
			boolean subprojectsOption, boolean showCompleted, List<VersionItem> versions, List<VersionItem> completedVersions,
			Map<Long, List<IssueItem>> issues, boolean canManage) {
	}

	/** One row of "Issues by": the group (null: none), the issues and the open ones. */
	public record StatusBy(Long id, String name, int total, int open) {
		public int closed() {
			return total - open;
		}
	}

	/** The version page. {@code spentHours} is null when the user may not view all time entries. */
	public record Detail(VersionItem item, ProjectRef project, boolean showTimeTracking, double estimatedHours,
			double estimatedRemainingHours, Double spentHours, String statusByCriteria, List<StatusBy> statusBy,
			List<IssueItem> issues, boolean canAddIssue, boolean wikiEditable) {
	}

	/** {@code STATUS_BY_CRITERIAS}. */
	public static final List<String> STATUS_BY_CRITERIA = List.of("tracker", "status", "priority", "author", "assigned_to", "category");

	private final Database db;
	private final SettingsRepository settings;
	private final Clock clock;
	private final MasterRepository masters;

	public VersionService(Database db, SettingsRepository settings, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.masters = new MasterRepository(db);
	}

	// ---- the user's today (User#today, read lazily: User#pref saves the preferences row) ----------

	private final class Today {
		final UserAccount user;
		LocalDate date;

		Today(UserAccount user) {
			this.user = user;
		}

		LocalDate get() {
			if (date == null) {
				if (user != null) {
					new AccountService(db, settings, clock).ensurePreferences(user.id());
				}
				date = QueryContext.of(db, settings, user, null, clock).today();
			}
			return date;
		}
	}

	// ---- reading ---------------------------------------------------------------------------------

	/** A version by id, or 404. */
	public Version find(long id) {
		return db.queryOne(PreparedSql.of("select v.id, v.project_id, v.name, v.description, v.effective_date, v.created_on, v.updated_on,"
				+ " v.wiki_page_title, v.status, v.sharing from versions v where v.id = ?", id), VersionService::version)
				.orElseThrow(() -> new NotFoundException("version " + id));
	}

	/** A version the user may see ({@code view_issues} in its project), or 404 / 403. */
	public Version visible(long id, AccessControl access) {
		Version v = find(id);
		if (!access.allowedTo("view_issues", v.projectId())) {
			throw new ForbiddenException();
		}
		return v;
	}

	static Version version(org.tamacat.sql.Row r) throws java.sql.SQLException {
		return new Version(r.getLong("id"), r.getLong("project_id"), r.getString("name"), r.getString("description"),
				r.getLocalDate("effective_date"), r.getInstant("created_on"), r.getInstant("updated_on"), r.getString("wiki_page_title"),
				r.getString("status"), r.getString("sharing"));
	}

	ProjectRef projectRef(long id) {
		return db.queryOne(PreparedSql.of("select id, identifier, name from projects where id = ?", id),
				r -> new ProjectRef(r.getLong(1), r.getString(2), r.getString(3))).orElse(new ProjectRef(id, "", ""));
	}

	/** {@code Version#<=>}: by date (none last), then name, then id. */
	public static final Comparator<Version> ORDER = (a, b) -> {
		if (a.effectiveDate() != null && b.effectiveDate() != null) {
			int c = a.effectiveDate().compareTo(b.effectiveDate());
			if (c != 0) {
				return c;
			}
		} else if (a.effectiveDate() != null) {
			return -1;
		} else if (b.effectiveDate() != null) {
			return 1;
		}
		int c = rubyCompare(a.name(), b.name());
		return c != 0 ? c : Long.compare(a.id(), b.id());
	};

	/** Ruby's String#<=> (bytes of UTF-8: the order of the code points). */
	static int rubyCompare(String a, String b) {
		return java.util.Arrays.compare(a.codePoints().toArray(), b.codePoints().toArray());
	}

	/** {@code Version#completed?}: closed, or the date passed and no open issues. */
	private boolean completed(Version v, Today today) {
		if ("closed".equals(v.status())) {
			return true;
		}
		return v.effectiveDate() != null && v.effectiveDate().isBefore(today.get()) && openCount(v.id()) == 0;
	}

	private int openCount(long versionId) {
		return db.queryOne(PreparedSql.of("select count(*) from issues i join issue_statuses s on s.id = i.status_id"
				+ " where i.fixed_version_id = ? and s.is_closed = ?", versionId, false), r -> r.getInt(1)).orElse(0);
	}

	/**
	 * The roadmap of a project ({@code VersionsController#index}). {@code trackerIds} null: the
	 * project's trackers shown in the roadmap; {@code withSubprojects} null: the
	 * {@code display_subprojects_issues} setting; {@code showCompleted}: the {@code completed} parameter.
	 */
	public Roadmap roadmap(long projectId, List<Long> trackerIds, Boolean withSubprojects, boolean showCompleted, AccessControl access,
			UserAccount user) {
		if (!access.allowedTo("view_issues", projectId)) {
			throw new ForbiddenException();
		}
		Project project = new ProjectRepository(db).findById(projectId).orElseThrow(() -> new NotFoundException("project"));
		Today today = new Today(user);
		List<Tracker> trackers = masters.trackers(projectId);
		List<Long> selected = trackerIds != null ? trackerIds : trackers.stream().filter(Tracker::isInRoadmap).map(Tracker::id).toList();
		boolean withSub = withSubprojects != null ? withSubprojects : settings.getInt("display_subprojects_issues", 1) == 1;
		List<Long> projectIds = withSub
				? db.queryList(PreparedSql.of("select id from projects where lft >= ? and rgt <= ? order by lft", project.lft(), project.rgt()),
						r -> r.getLong(1))
				: List.of(projectId);

		Map<Long, Version> byId = new LinkedHashMap<>();
		masters.sharedVersions(projectId).forEach(v -> byId.putIfAbsent(v.id(), v));
		if (withSub) {
			// rolled_up_versions.visible
			db.queryList(access.projectCondition("view_issues").toSql("select v.id, v.project_id, v.name, v.description, v.effective_date,"
					+ " v.created_on, v.updated_on, v.wiki_page_title, v.status, v.sharing from versions v"
					+ " join projects on projects.id = v.project_id where")
					.append("and projects.lft >= ? and projects.rgt <= ? and projects.status <> ?", project.lft(), project.rgt(),
							AccessControl.PROJECT_ARCHIVED),
					VersionService::version)
					.forEach(v -> byId.putIfAbsent(v.id(), v));
		}
		List<Version> versions = new ArrayList<>(byId.values());
		versions.sort(ORDER);
		List<Version> completedVersions = new ArrayList<>();
		if (!showCompleted) {
			for (Version v : versions) {
				if (completed(v, today)) {
					completedVersions.add(0, v); // select(&:completed?).reverse
				}
			}
			versions.removeAll(completedVersions);
		}
		Map<Long, List<IssueItem>> issues = new LinkedHashMap<>();
		if (!selected.isEmpty() && !versions.isEmpty()) {
			SqlFragment where = access.issueVisibleCondition()
					.and(SqlFragment.in("issues.tracker_id", selected))
					.and(SqlFragment.in("issues.project_id", projectIds))
					.and(SqlFragment.in("issues.fixed_version_id", versions.stream().map(Version::id).toList()));
			for (Object[] row : db.queryList(where.toSql(ISSUE_SELECT + " where").append("order by projects.lft, trackers.position, issues.id"),
					VersionService::issueRow)) {
				issues.computeIfAbsent((Long) row[0], k -> new ArrayList<>()).add((IssueItem) row[1]);
			}
		}
		versions.removeIf(v -> !projectIds.contains(v.projectId()) && !issues.containsKey(v.id()));
		boolean subOption = db.queryOne(access.projectCondition("view_issues").toSql("select count(*) from projects where")
				.append("and projects.lft > ? and projects.rgt < ?", project.lft(), project.rgt()), r -> r.getInt(1)).orElse(0) > 0;
		Map<Long, ProjectRef> refs = new HashMap<>();
		List<VersionItem> items = versions.stream().map(v -> item(v, refs, access, today, true)).toList();
		List<VersionItem> done = completedVersions.stream().map(v -> item(v, refs, access, today, false)).toList();
		return new Roadmap(new ProjectRef(project.id(), project.identifier(), project.name()), trackers, selected, withSub, subOption,
				showCompleted, items, done, issues, access.allowedTo("manage_versions", projectId));
	}

	private static final String ISSUE_SELECT = "select issues.fixed_version_id, issues.id, projects.id, projects.identifier, projects.name,"
			+ " trackers.name, issues.subject, issue_statuses.name, issue_statuses.is_closed, issues.assigned_to_id, u.type, u.firstname,"
			+ " u.lastname, u.login from issues join projects on projects.id = issues.project_id"
			+ " join trackers on trackers.id = issues.tracker_id join issue_statuses on issue_statuses.id = issues.status_id"
			+ " left join users u on u.id = issues.assigned_to_id";

	private static Object[] issueRow(org.tamacat.sql.Row r) throws java.sql.SQLException {
		Long assignee = r.getNullableLong(10);
		String name = assignee == null ? null : principalName(r.getString(11), r.getString(12), r.getString(13), r.getString(14));
		return new Object[] { r.getLong(1), new IssueItem(r.getLong(2), new ProjectRef(r.getLong(3), r.getString(4), r.getString(5)),
				r.getString(6), r.getString(7), r.getString(8), r.getBoolean(9), assignee, name) };
	}

	/** A user's "Firstname Lastname" (default {@code user_format}) or login, a group's name. */
	static String principalName(String type, String first, String last, String login) {
		if (type != null && !type.equals("User") && !type.equals("AnonymousUser")) {
			return last == null ? "" : last;
		}
		String n = ((first == null ? "" : first) + " " + (last == null ? "" : last)).strip();
		return n.isEmpty() ? (login == null ? "" : login) : n;
	}

	private VersionItem item(Version v, Map<Long, ProjectRef> refs, AccessControl access, Today today, boolean progress) {
		ProjectRef p = refs.computeIfAbsent(v.projectId(), this::projectRef);
		Long pageId = null;
		String pageTitle = null;
		if (v.wikiPageTitle() != null && !v.wikiPageTitle().isBlank()) {
			Optional<Object[]> page = wikiPage(v.projectId(), v.wikiPageTitle());
			if (page.isPresent()) {
				pageId = (Long) page.get()[0];
				pageTitle = (String) page.get()[1];
			}
		}
		return new VersionItem(v, p, completed(v, today), progress ? progress(v.id(), access) : null,
				access.allowedTo("manage_versions", v.projectId()), pageTitle, pageId, customValues(v, access));
	}

	/** {@code project.wiki.find_page(wiki_page_title)}: the page id and title (redirects followed). */
	private Optional<Object[]> wikiPage(long projectId, String title) {
		var wikis = new org.tamacat.tickets.wiki.WikiService(db);
		return wikis.wiki(projectId).flatMap(w -> wikis.find(w, title, true)).map(f -> new Object[] { f.page().id(), f.page().title() });
	}

	/** The visible custom values with a value ({@code render_custom_field_values}). */
	private List<CustomValue> customValues(Version v, AccessControl access) {
		List<CustomValue> list = new ArrayList<>();
		Map<Long, String> values = new HashMap<>();
		db.queryList(PreparedSql.of("select custom_field_id, `value` from custom_values where customized_type = ? and customized_id = ?"
				+ " order by id", "Version", v.id()), r -> new Object[] { r.getLong(1), r.getString(2) })
				.forEach(o -> values.putIfAbsent((Long) o[0], (String) o[1]));
		for (CustomField cf : masters.customFields("VersionCustomField")) {
			String value = values.get(cf.id());
			if (value != null && !value.isEmpty() && masters.visibleBy(cf, v.projectId(), access)) {
				list.add(new CustomValue(cf.id(), cf.name(), value));
			}
		}
		return list;
	}

	// ---- progress (FixedIssuesExtension on fixed_issues.visible) ---------------------------------

	private record FixedIssue(long id, boolean closed, Integer doneRatio, Double estimatedHours, long rootId, int lft, int rgt) {
	}

	private List<FixedIssue> visibleFixedIssues(long versionId, AccessControl access) {
		return db.queryList(access.issueVisibleCondition().toSql("select issues.id, issue_statuses.is_closed, issues.done_ratio,"
				+ " issues.estimated_hours, issues.root_id, issues.lft, issues.rgt from issues join projects on projects.id = issues.project_id"
				+ " join issue_statuses on issue_statuses.id = issues.status_id where").append("and issues.fixed_version_id = ? order by issues.id",
						versionId),
				r -> new FixedIssue(r.getLong(1), r.getBoolean(2), r.getNullableInt(3), nullableDouble(r, 4), r.getLong(5), r.getInt(6),
						r.getInt(7)));
	}

	private static Double nullableDouble(org.tamacat.sql.Row r, int i) throws java.sql.SQLException {
		Object o = r.resultSet().getObject(i);
		return o == null ? null : ((Number) o).doubleValue();
	}

	/** {@code Issue#total_estimated_hours}: a leaf's own, else the sum over its visible subtree. */
	private double totalEstimatedHours(FixedIssue i, AccessControl access) {
		if (i.rgt() - i.lft() == 1) {
			return i.estimatedHours() == null ? 0.0 : i.estimatedHours();
		}
		return db.queryOne(access.issueVisibleCondition().toSql("select sum(issues.estimated_hours) from issues"
				+ " join projects on projects.id = issues.project_id where").append("and issues.root_id = ? and issues.lft >= ?"
						+ " and issues.rgt <= ?", i.rootId(), i.lft(), i.rgt()),
				r -> {
					Object o = r.resultSet().getObject(1);
					return o == null ? 0.0 : ((Number) o).doubleValue();
				}).orElse(0.0);
	}

	/** The progress of the issues of a version the user may see. */
	public Progress progress(long versionId, AccessControl access) {
		List<FixedIssue> issues = visibleFixedIssues(versionId, access);
		int closed = (int) issues.stream().filter(FixedIssue::closed).count();
		int open = issues.size() - closed;
		if (issues.isEmpty()) {
			return new Progress(0, 0, 0, 0, 0);
		}
		if (open == 0) {
			return new Progress(issues.size(), 0, closed, 100, 100);
		}
		Map<Long, Double> totals = new HashMap<>();
		for (FixedIssue i : issues) {
			totals.put(i.id(), totalEstimatedHours(i, access));
		}
		// estimated_average: the average of the positive totals, else 1
		List<Double> positive = issues.stream().map(i -> totals.get(i.id())).filter(h -> h > 0.0).toList();
		double average = positive.isEmpty() ? 1.0 : rubySum(positive) / positive.size();
		double closedProgress = issuesProgress(issues, totals, average, false);
		double openProgress = issuesProgress(issues, totals, average, true);
		return new Progress(issues.size(), open, closed, closedProgress, closedProgress + openProgress);
	}

	private static double issuesProgress(List<FixedIssue> issues, Map<Long, Double> totals, double average, boolean open) {
		List<Double> parts = new ArrayList<>();
		for (FixedIssue c : issues) {
			if (c.closed() == open) {
				continue;
			}
			double estimated = totals.get(c.id());
			if (!(estimated > 0.0)) {
				estimated = average;
			}
			int ratio = open ? (c.doneRatio() == null ? 0 : c.doneRatio()) : 100;
			parts.add(estimated * ratio);
		}
		double done = parts.isEmpty() ? 0 : rubySum(parts);
		return done / (average * issues.size());
	}

	/** Ruby's Array#sum of Floats (Kahan-Babuska compensated summation). */
	static double rubySum(List<Double> values) {
		double f = 0.0;
		double c = 0.0;
		for (double x : values) {
			double t = f + x;
			if (Math.abs(f) >= Math.abs(x)) {
				c += (f - t) + x;
			} else {
				c += (x - t) + f;
			}
			f = t;
		}
		return f + c;
	}

	// ---- the version page --------------------------------------------------------------------------

	/** {@code VersionsController#show}. {@code statusBy}: one of {@link #STATUS_BY_CRITERIA} (else tracker). */
	public Detail detail(long versionId, String statusBy, AccessControl access, UserAccount user) {
		Version v = visible(versionId, access);
		Today today = new Today(user);
		VersionItem item = item(v, new HashMap<>(), access, today, true);
		long pid = v.projectId();
		double estimated = sumVisible(versionId, access, "issues.estimated_hours");
		double remaining = sumVisible(versionId, access,
				"coalesce(issues.estimated_hours, 0) * (100 - coalesce(issues.done_ratio, 0)) / 100");
		boolean timeTracking = estimated > 0 || access.allowedTo("view_time_entries", pid);
		Double spent = null;
		if (access.allowedToViewAllTimeEntries(pid)) {
			spent = db.queryOne(PreparedSql.of("select sum(t.hours) from time_entries t join issues i on i.id = t.issue_id"
					+ " where i.fixed_version_id = ?", versionId), r -> {
						Object o = r.resultSet().getObject(1);
						return o == null ? 0.0 : ((Number) o).doubleValue();
					}).orElse(0.0);
		}
		String criteria = statusBy != null && STATUS_BY_CRITERIA.contains(statusBy) ? statusBy : "tracker";
		boolean any = db.queryOne(PreparedSql.of("select count(*) from issues where fixed_version_id = ?", versionId), r -> r.getInt(1))
				.orElse(0) > 0;
		List<StatusBy> by = any ? statusBy(versionId, criteria, access) : null;
		List<IssueItem> issues = db.queryList(access.issueVisibleCondition().toSql(ISSUE_SELECT + " where")
				.append("and issues.fixed_version_id = ? order by trackers.position, issues.id", versionId), VersionService::issueRow)
				.stream().map(o -> (IssueItem) o[1]).toList();
		boolean canAdd = "open".equals(v.status()) && access.allowedTo("add_issues", pid);
		boolean wikiEditable = item.version().wikiPageTitle() != null && !item.version().wikiPageTitle().isBlank()
				&& new org.tamacat.tickets.wiki.WikiService(db).wiki(pid).isPresent() && access.allowedTo("edit_wiki_pages", pid);
		return new Detail(item, item.project(), timeTracking, estimated, remaining, spent, criteria, by, issues, canAdd, wikiEditable);
	}

	private double sumVisible(long versionId, AccessControl access, String expression) {
		return db.queryOne(access.issueVisibleCondition().toSql("select sum(" + expression + ") from issues"
				+ " join projects on projects.id = issues.project_id where").append("and issues.fixed_version_id = ?", versionId), r -> {
					Object o = r.resultSet().getObject(1);
					return o == null ? 0.0 : ((Number) o).doubleValue();
				}).orElse(0.0);
	}

	private record Group(Long id, String name, Object sortKey) {
	}

	/** {@code render_issue_status_by}: the visible issues by a criteria, total and open, sorted as Redmine (none last). */
	public List<StatusBy> statusBy(long versionId, String criteria, AccessControl access) {
		String column = switch (criteria) {
		case "tracker" -> "issues.tracker_id";
		case "status" -> "issues.status_id";
		case "priority" -> "issues.priority_id";
		case "author" -> "issues.author_id";
		case "assigned_to" -> "issues.assigned_to_id";
		case "category" -> "issues.category_id";
		default -> throw new IllegalArgumentException(criteria);
		};
		Map<Long, int[]> counts = new LinkedHashMap<>();
		db.queryList(access.issueVisibleCondition().toSql("select " + column + ", issue_statuses.is_closed, count(*) from issues"
				+ " join projects on projects.id = issues.project_id join issue_statuses on issue_statuses.id = issues.status_id where")
				.append("and issues.fixed_version_id = ? group by " + column + ", issue_statuses.is_closed", versionId),
				r -> new Object[] { r.getNullableLong(1), r.getBoolean(2), r.getInt(3) })
				.forEach(o -> {
					int[] c = counts.computeIfAbsent((Long) o[0], k -> new int[2]);
					c[0] += (Integer) o[2];
					if (!(Boolean) o[1]) {
						c[1] += (Integer) o[2];
					}
				});
		List<Group> groups = new ArrayList<>();
		Set<Long> ids = new LinkedHashSet<>(counts.keySet());
		ids.remove(null);
		for (Long id : ids) {
			groups.add(group(criteria, id));
		}
		groups.sort((a, b) -> compareKeys(criteria, a, b));
		List<StatusBy> result = new ArrayList<>();
		for (Group g : groups) {
			int[] c = counts.get(g.id());
			result.add(new StatusBy(g.id(), g.name(), c[0], c[1]));
		}
		if (counts.containsKey(null)) {
			int[] c = counts.get(null);
			result.add(new StatusBy(null, null, c[0], c[1]));
		}
		return result;
	}

	private Group group(String criteria, long id) {
		return switch (criteria) {
		case "tracker" -> db.queryOne(PreparedSql.of("select name, position from trackers where id = ?", id),
				r -> new Group(id, r.getString(1), r.getInt(2))).orElse(new Group(id, "", 0));
		case "status" -> db.queryOne(PreparedSql.of("select name, position from issue_statuses where id = ?", id),
				r -> new Group(id, r.getString(1), r.getInt(2))).orElse(new Group(id, "", 0));
		case "priority" -> db.queryOne(PreparedSql.of("select name, position from enumerations where id = ?", id),
				r -> new Group(id, r.getString(1), r.getInt(2))).orElse(new Group(id, "", 0));
		case "category" -> db.queryOne(PreparedSql.of("select name from issue_categories where id = ?", id),
				r -> new Group(id, r.getString(1), r.getString(1))).orElse(new Group(id, "", ""));
		default -> db.queryOne(PreparedSql.of("select type, firstname, lastname, login from users where id = ?", id), r -> {
			String name = principalName(r.getString(1), r.getString(2), r.getString(3), r.getString(4));
			return new Group(id, name, new String[] { r.getString(1), name });
		}).orElse(new Group(id, "", new String[] { "User", "" }));
		};
	}

	/** Tracker, IssueStatus, Enumeration: by position; IssueCategory: by name; Principal: users before groups, casecmp of the names. */
	private static int compareKeys(String criteria, Group a, Group b) {
		return switch (criteria) {
		case "tracker", "status", "priority" -> Integer.compare((Integer) a.sortKey(), (Integer) b.sortKey());
		case "category" -> rubyCompare((String) a.sortKey(), (String) b.sortKey());
		default -> {
			String[] x = (String[]) a.sortKey();
			String[] y = (String[]) b.sortKey();
			String cx = principalClass(x[0]);
			String cy = principalClass(y[0]);
			yield cx.equals(cy) ? casecmp(x[1], y[1]) : rubyCompare(cy, cx);
		}
		};
	}

	private static String principalClass(String type) {
		return type == null ? "User" : type;
	}

	/** Ruby's String#casecmp: ASCII letters folded, then the bytes. */
	static int casecmp(String a, String b) {
		return rubyCompare(asciiLower(a), asciiLower(b));
	}

	private static String asciiLower(String s) {
		StringBuilder sb = new StringBuilder(s.length());
		s.codePoints().forEach(c -> sb.appendCodePoint(c >= 'A' && c <= 'Z' ? c + 32 : c));
		return sb.toString();
	}

	// ---- the versions tab of the project settings ---------------------------------------------------

	/** {@code shared_versions.status(status).like(name).sorted}. {@code status} blank: all. */
	public List<Version> settingsVersions(long projectId, String status, String name) {
		String like = name == null ? "" : name.strip().toLowerCase(java.util.Locale.ROOT);
		return masters.sharedVersions(projectId).stream()
				.filter(v -> status == null || status.isBlank() || status.equals(v.status()))
				.filter(v -> like.isEmpty() || v.name().toLowerCase(java.util.Locale.ROOT).contains(like)).toList();
	}

	/** {@code project.default_version_id}. */
	public Long defaultVersionId(long projectId) {
		return db.queryOne(PreparedSql.of("select default_version_id from projects where id = ?", projectId), r -> r.getNullableLong(1))
				.orElse(null);
	}

	/** The roadmap tab of the project menu: shared versions, or versions of subprojects when they are shown. */
	public boolean hasRoadmap(long projectId) {
		if (!masters.sharedVersions(projectId).isEmpty()) {
			return true;
		}
		if (settings.getInt("display_subprojects_issues", 1) != 1) {
			return false;
		}
		Project p = new ProjectRepository(db).findById(projectId).orElse(null);
		return p != null && db.queryOne(PreparedSql.of("select count(*) from versions v join projects pr on pr.id = v.project_id"
				+ " where pr.lft >= ? and pr.rgt <= ? and pr.status <> ?", p.lft(), p.rgt(), AccessControl.PROJECT_ARCHIVED),
				r -> r.getInt(1)).orElse(0) > 0;
	}
}
