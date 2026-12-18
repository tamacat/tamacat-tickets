/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.imports;

import static org.tamacat.tickets.imports.ImportSupport.date;
import static org.tamacat.tickets.imports.ImportSupport.value;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.imports.ImportSupport.Failed;
import org.tamacat.tickets.imports.ImportSupport.Imp;
import org.tamacat.tickets.imports.ImportSupport.Progress;
import org.tamacat.tickets.imports.ImportSupport.ProjectOption;
import org.tamacat.tickets.issue.edit.IssueEditService.Option;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.master.Masters.Version;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.timelog.TimeEntryService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;

/**
 * Redmine 7.0.3's time entry import ({@code TimeEntryImport}, T-503), with the file kept in the
 * browser as the issue import (T-502, {@link ImportSupport}).
 * <p>
 * Each row is built as {@code TimeEntryImport#build_object} builds it: the activity (fixed, or by
 * name among the project's activities), the user (fixed or {@code Principal.detect_by_keyword}
 * among the project's members who may log time, only with {@code log_time_for_other_users}; else
 * the importing user), the issue (its project when allowed, else the mapped project), the date in
 * the date format, hours, comment and custom fields ({@code value_from_keyword}); then saved with
 * {@code safe_attributes} and the validations of a time entry.
 */
public final class TimeEntryImportService {

	public static final String TYPE = "TimeEntryImport";

	/** {@code TimeEntryImport::AUTO_MAPPABLE_FIELDS} and their labels (en, ja). */
	private static final Map<String, String[]> AUTO_MAPPABLE = autoMappable();

	private static Map<String, String[]> autoMappable() {
		Map<String, String[]> m = new LinkedHashMap<>();
		m.put("activity", new String[] { "Activity", "作業分類" });
		m.put("user", new String[] { "User", "ユーザー" });
		m.put("issue_id", new String[] { "Issue", "チケット" });
		m.put("spent_on", new String[] { "Date", "日付" });
		m.put("hours", new String[] { "Hours", "時間" });
		m.put("comments", new String[] { "Comment", "コメント" });
		return m;
	}

	/** The mapping keys a request may set. */
	private static final Pattern MAPPING_KEY = Pattern.compile("project_id|activity|user|issue_id|spent_on|hours|comments|cf_\\d{1,9}");

	private final Database db;
	private final TimeEntryService entries;
	private final MasterRepository masters;
	private final ImportSupport support;

	public TimeEntryImportService(Database db, SettingsRepository settings, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.entries = new TimeEntryService(db, settings, clock);
		this.masters = new MasterRepository(db);
		this.support = new ImportSupport(db, settings, clock);
	}

	// =========================================================================================
	// authorization and the steps before the run
	// =========================================================================================

	/** {@code TimeEntryImport.authorized?}: {@code import_time_entries} and {@code log_time} in some project. */
	public static boolean authorized(AccessControl access) {
		return access.allowedToGlobally("import_time_entries") && access.allowedToGlobally("log_time");
	}

	private static void authorize(AccessControl access) {
		if (!authorized(access)) {
			throw new ForbiddenException();
		}
	}

	/** {@code Import#set_default_settings}. */
	public ImportSettings defaults(AccessControl access, UserAccount user, byte[] file, Long projectId) {
		authorize(access);
		return support.defaults(user, file, projectId);
	}

	/** What the mapping page shows. */
	public record Mapping(ImportSettings settings, int total, List<List<String>> preview, List<String> headers, List<ProjectOption> projects,
			Long projectId, List<Option> activities, List<Option> users, boolean otherUsers, Long currentUserId, List<Option> customFields) {
	}

	/**
	 * The mapping page for the file: the headers and the first rows, the projects where the user may
	 * log time, the project's activities, the users when the user may log time for others, the
	 * custom fields of time entries, and the mapping with the fields not mapped yet found by their
	 * name or label in the headers ({@code auto_map_fields}).
	 */
	public Mapping mapping(AccessControl access, UserAccount user, byte[] file, ImportSettings s, String uiLanguage) {
		authorize(access);
		List<List<String>> rows = ImportSupport.rows(file, s);
		List<ProjectOption> projects = projects(access);
		Long projectId = ImportSupport.project(projects, s.mapping.get("project_id"));
		List<Option> activities = List.of();
		List<Option> users = List.of();
		boolean others = false;
		if (projectId != null) {
			activities = activities(projectId);
			others = access.allowedTo("log_time_for_other_users", projectId);
			if (others) {
				users = users(projectId, user);
			}
		}
		List<Option> fields = customFields().stream().map(f -> new Option(String.valueOf(f.id()), f.name())).toList();
		ImportSupport.autoMap(s, rows.get(0), AUTO_MAPPABLE, fields, uiLanguage); // l(): the language of the request
		List<String> headers = rows.get(0).stream().map(h -> h == null ? "" : h).toList();
		return new Mapping(s, rows.size() - 1, rows.subList(0, Math.min(4, rows.size())), headers, projects, projectId, activities, users, others,
				user.id(), fields);
	}

	/** {@code allowed_target_projects}: {@code log_time}, in tree order. */
	public List<ProjectOption> projects(AccessControl access) {
		return support.projects(Set.copyOf(access.allowedProjectIds("log_time")));
	}

	/** {@code allowed_target_activities.sorted}: the project's activities. */
	private List<Option> activities(long projectId) {
		return entries.activities(projectId).stream().map(o -> new Option(String.valueOf(o.id()), o.name())).toList();
	}

	/** {@code allowed_target_users}: the project's active members who may log time, and the user. */
	private List<Option> users(long projectId, UserAccount user) {
		return entries.assignableUsers(projectId, user).stream().map(o -> new Option(String.valueOf(o.id()), o.name())).toList();
	}

	/** {@code mappable_custom_fields}: all the custom fields of time entries. */
	private List<CustomField> customFields() {
		return masters.customFields("TimeEntryCustomField");
	}

	/** The mapping of a request: the known keys only, short values. */
	public static Map<String, String> cleanMapping(Map<String, String> mapping) {
		Map<String, String> m = new LinkedHashMap<>();
		mapping.forEach((k, v) -> {
			if (k != null && MAPPING_KEY.matcher(k).matches() && v != null && v.length() <= 30) {
				m.put(k, v);
			}
		});
		return m;
	}

	// =========================================================================================
	// the import and its runs
	// =========================================================================================

	private Optional<Imp> find(UserAccount user, String filename) {
		return support.find(user, filename).filter(i -> TYPE.equals(i.type()));
	}

	/** Starts an import of the file with the settings and the mapping and runs it for at most {@link ImportSupport#MAX_TIME}. */
	public Progress start(AccessControl access, UserAccount user, byte[] file, ImportSettings s, String uiLanguage,
			Function<Map<String, String>, String> errorText) {
		authorize(access);
		s.validate();
		List<List<String>> rows = ImportSupport.rows(file, s);
		Long projectId = ImportSupport.project(projects(access), s.mapping.get("project_id"));
		if (projectId == null || !String.valueOf(projectId).equals(s.mapping.get("project_id"))) {
			throw ValidationException.of("project_id", "error.blank");
		}
		Imp imp = support.create(user, TYPE, file, s, rows.size() - 1);
		return run(access, user, imp, rows, uiLanguage, errorText);
	}

	/** Runs an unfinished import of the user again with the same file, from where it stopped. */
	public Progress resume(AccessControl access, UserAccount user, String filename, byte[] file, String uiLanguage,
			Function<Map<String, String>, String> errorText) {
		authorize(access);
		Imp imp = find(user, filename).orElseThrow(() -> new NotFoundException("import " + filename));
		if (imp.finished()) {
			return ImportSupport.done(imp);
		}
		ImportSupport.sameFile(imp, file);
		return run(access, user, imp, ImportSupport.rows(file, imp.settings()), uiLanguage, errorText);
	}

	/** The state of the run of one request. */
	private final class Run {
		final UserAccount user;
		final Imp imp;
		final ImportSettings s;
		final Function<Map<String, String>, String> errorText;
		final String uiLanguage;
		final long projectId;
		final List<Option> activities;
		final Long fixedActivityId;
		final boolean others;
		final List<Option> users;
		final Long fixedUserId;
		final List<CustomField> fields;
		final Set<Long> allowedProjects;
		final Map<Long, Optional<Long>> issueProjects = new HashMap<>();

		Run(AccessControl access, UserAccount user, Imp imp, String uiLanguage, Function<Map<String, String>, String> errorText) {
			this.user = user;
			this.imp = imp;
			this.s = imp.settings();
			this.errorText = errorText;
			this.uiLanguage = ImportSupport.ui(uiLanguage);
			this.projectId = Long.parseLong(s.mapping.get("project_id"));
			this.activities = activities(projectId);
			this.fixedActivityId = ImportSupport.fixedValue(s.mapping.get("activity"), activities);
			this.others = access.allowedTo("log_time_for_other_users", projectId);
			this.users = others ? users(projectId, user) : List.of();
			// user_value: any id of "value:{id}" (the validation checks it)
			String u = s.mapping.get("user");
			this.fixedUserId = u != null && u.matches("\\Avalue:\\d{1,18}\\z") ? Long.valueOf(u.substring(6)) : null;
			this.fields = customFields();
			this.allowedProjects = Set.copyOf(access.allowedProjectIds("log_time"));
		}
	}

	private Progress run(AccessControl access, UserAccount user, Imp imp, List<List<String>> rows, String uiLanguage,
			Function<Map<String, String>, String> errorText) {
		String mapped = imp.settings().mapping.get("project_id");
		if (mapped == null || !mapped.matches("\\d{1,18}") || projects(access).stream().noneMatch(p -> String.valueOf(p.id()).equals(mapped))) {
			throw new ForbiddenException();
		}
		Run run = new Run(access, user, imp, uiLanguage, errorText);
		return support.run(imp, rows, (row, position) -> importRow(run, row, position));
	}

	/** One row: the time entry, or the errors. */
	private void importRow(Run run, List<String> row, int position) {
		Long entryId = null;
		String message = null;
		try {
			Long[] project = new Long[1];
			Map<String, Object> params = build(run, row, project);
			entryId = run.s.notifies() ? entries.importEntry(run.user, project[0], params)
					: MailEvents.without(() -> entries.importEntry(run.user, project[0], params));
		} catch (ValidationException e) {
			message = run.errorText.apply(e.fieldErrors());
		} catch (ForbiddenException | NotFoundException e) {
			message = run.errorText.apply(Map.of("base", "error.forbidden"));
		}
		support.item(run.imp.id(), position, entryId, message, null);
	}

	/** {@code TimeEntryImport#build_object}: the attributes of a row; {@code project[0]} is the entry's project. */
	private Map<String, Object> build(Run run, List<String> row, Long[] project) {
		ImportSettings s = run.s;
		Map<String, Object> params = new LinkedHashMap<>();
		Long activityId = run.fixedActivityId;
		if (activityId == null) {
			String name = value(s, row, "activity");
			if (name != null) {
				// allowed_target_activities.named(name).first: LOWER(name) = LOWER(?), the first by id
				Set<String> ids = new java.util.HashSet<>(run.activities.stream().map(Option::id).toList());
				activityId = db.queryList(PreparedSql.of("select id from enumerations where type = 'TimeEntryActivity' and LOWER(name) = LOWER(?)"
						+ " order by id", name), r -> r.getLong(1)).stream().filter(id -> ids.contains(String.valueOf(id))).findFirst().orElse(null);
			}
		}
		params.put("activity_id", activityId == null ? null : String.valueOf(activityId));
		Long userId;
		if (run.others) {
			if (run.fixedUserId != null) {
				userId = run.fixedUserId;
			} else {
				String name = value(s, row, "user");
				userId = name == null ? null : support.detectByKeyword(run.users, name).orElse(null);
			}
		} else {
			userId = run.user.id();
		}
		params.put("user_id", userId == null ? null : String.valueOf(userId));
		params.put("spent_on", date(s, row, "spent_on"));
		params.put("hours", value(s, row, "hours"));
		params.put("comments", value(s, row, "comments"));
		String issue = value(s, row, "issue_id");
		if (issue != null) {
			params.put("issue_id", issue);
			project[0] = issueProject(run, issue);
		} else {
			params.put("project_id", String.valueOf(run.projectId));
			project[0] = run.projectId;
		}
		Map<String, Object> cfs = new LinkedHashMap<>();
		for (CustomField f : run.fields) {
			String key = "cf_" + f.id();
			String v = "date".equals(f.fieldFormat()) ? date(s, row, key) : value(s, row, key);
			if (v != null) {
				Object x = support.valueFromKeyword(new ImportSupport.Field(f.id(), f.fieldFormat(), f.multiple(), options(f, project[0])), v,
						run.uiLanguage);
				// the time entry form takes one value per field
				cfs.put(String.valueOf(f.id()), x instanceof List<?> l ? (l.isEmpty() ? "" : String.valueOf(l.get(0))) : x);
			}
		}
		if (!cfs.isEmpty()) {
			params.put("custom_field_values", cfs);
		}
		return params;
	}

	/** {@code issue_project}: the issue's project when the user may log time there. */
	private Long issueProject(Run run, String issue) {
		// the integer type of Rails: nil for a value not starting with a number, else to_i
		if (!issue.matches("(?s)\\A\\s*[+-]?\\d.*")) {
			return null;
		}
		long id = ImportSupport.rubyToI(issue);
		return run.issueProjects.computeIfAbsent(id, k -> db.queryOne(PreparedSql.of("select project_id from issues where id = ?", k),
				r -> r.getLong(1)).filter(run.allowedProjects::contains)).orElse(null);
	}

	/** The choices of a list, user or version field ({@code possible_values_options}) in the entry's project. */
	private List<Option> options(CustomField f, Long projectId) {
		String format = f.fieldFormat() == null ? "" : f.fieldFormat();
		switch (format) {
		case "list" -> {
			return f.possibleValues().stream().map(v -> new Option(v, v)).toList();
		}
		case "user" -> {
			if (projectId == null) {
				return List.of();
			}
			List<String> roles = strings(f.formatStore().get("user_role"));
			String extra = roles.isEmpty() ? "" : " and m.id in (select mr.member_id from member_roles mr where mr.role_id in ("
					+ String.join(",", roles.stream().map(x -> String.valueOf(ImportSupport.rubyToI(x))).toList()) + "))";
			UserNames names = UserNames.of(db);
			return db.queryList(PreparedSql.of("select distinct u.id, u.firstname, u.lastname, u.login from users u join members m on m.user_id = u.id"
					+ " where m.project_id = ? and u.type = ? and u.status = ?" + extra + " order by " + String.join(", ", names.order("u")), projectId, "User", 1),
					r -> new Option(String.valueOf(r.getLong(1)), names.name(r.getString(2), r.getString(3), r.getString(4))));
		}
		case "version" -> {
			if (projectId == null) {
				return List.of();
			}
			List<String> statuses = strings(f.formatStore().get("version_status"));
			List<Option> out = new ArrayList<>();
			for (Version v : masters.sharedVersions(projectId)) {
				if (statuses.isEmpty() || statuses.contains(v.status())) {
					out.add(new Option(String.valueOf(v.id()), v.name()));
				}
			}
			return out;
		}
		default -> {
			return List.of();
		}
		}
	}

	private static List<String> strings(Object o) {
		List<String> out = new ArrayList<>();
		if (o instanceof List<?> l) {
			l.forEach(x -> {
				if (x != null && !String.valueOf(x).isBlank()) {
					out.add(String.valueOf(x));
				}
			});
		}
		return out;
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}

	// =========================================================================================
	// the result
	// =========================================================================================

	/** A saved time entry of the import ({@code saved_objects}). */
	public record SavedEntry(long id, long projectId, String projectName, String projectIdentifier, long userId, String userName, String activity,
			Long issueId, String issueTracker, String issueSubject, String spentOn, double hours, String comments) {
	}

	public record Result(String id, int total, boolean finished, List<SavedEntry> saved, List<Failed> failed) {
	}

	/** {@code ImportsController#show}: an import of the user (also one made with Redmine). */
	public Result result(AccessControl access, UserAccount user, String filename) {
		authorize(access);
		Imp imp = find(user, filename).orElseThrow(() -> new NotFoundException("import " + filename));
		UserNames names = UserNames.of(db);
		List<SavedEntry> saved = db.queryList(PreparedSql.of("select t.id, t.project_id, p.name, p.identifier, t.user_id, u.firstname, u.lastname,"
				+ " u.login, e.name, t.issue_id, tr.name, i.subject, t.spent_on, t.hours, t.comments from import_items ii"
				+ " join time_entries t on t.id = ii.obj_id join projects p on p.id = t.project_id left join users u on u.id = t.user_id"
				+ " left join enumerations e on e.id = t.activity_id left join issues i on i.id = t.issue_id left join trackers tr on tr.id = i.tracker_id"
				+ " where ii.import_id = ? order by t.id", imp.id()),
				r -> new SavedEntry(r.getLong(1), r.getLong(2), r.getString(3), r.getString(4), r.getLong(5),
						names.name(r.getString(6), r.getString(7), r.getString(8)), r.getString(9), r.getNullableLong(10), r.getString(11),
						r.getString(12), String.valueOf(r.getLocalDate(13)), r.getDouble(14), r.getString(15)));
		List<Failed> failed = support.failed(imp.id());
		return new Result(imp.filename(), imp.totalItems() == null ? 0 : imp.totalItems(), imp.finished(), saved, failed);
	}
}
