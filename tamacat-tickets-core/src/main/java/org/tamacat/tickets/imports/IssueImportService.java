/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.imports;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.issue.edit.IssueEditService.FieldDef;
import org.tamacat.tickets.issue.edit.IssueEditService.Option;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.version.CategoryService;
import org.tamacat.tickets.version.VersionEditService;
import org.tamacat.tickets.imports.ImportSupport.Failed;
import org.tamacat.tickets.imports.ImportSupport.Imp;
import org.tamacat.tickets.imports.ImportSupport.Progress;
import org.tamacat.tickets.imports.ImportSupport.ProjectOption;

import static org.tamacat.tickets.imports.ImportSupport.date;
import static org.tamacat.tickets.imports.ImportSupport.project;
import static org.tamacat.tickets.imports.ImportSupport.rubyToI;
import static org.tamacat.tickets.imports.ImportSupport.value;

/**
 * Redmine 7.0.3's issue import ({@code IssueImport}, {@code ImportsController}, T-502).
 * <p>
 * The file stays in the browser: it sends the file with each step and each run, and nothing is
 * stored on the server but the {@code imports} row (settings, total, finished; created when the
 * import starts) and its {@code import_items} (one per row: the issue or the error messages). A
 * run imports rows for at most {@link #MAX_TIME} and the browser runs again from where it stopped
 * ({@code Import#run} with {@code max_time}), so a large file does not need one long request.
 * <p>
 * Each row is built as {@code IssueImport#build_object} builds it: the project of the mapping,
 * the tracker (fixed or by name among the allowed trackers), status, priority, category (created
 * when asked and allowed), assignee ({@code Principal.detect_by_keyword} among the assignable
 * users), target version (created when asked and allowed), private ({@code general_text_yes} or
 * "1"), parent ("#id", a row's position, or its unique id; later rows wait as callbacks), dates in
 * the date format, estimated time, % done, custom fields ({@code value_from_keyword}); then saved
 * with {@code safe_attributes} as a new issue of the user. Relations follow the saved issue.
 */
public final class IssueImportService {

	private static final Logger LOG = LoggerFactory.getLogger(IssueImportService.class);

	public static final String TYPE = "IssueImport";

	/** The largest file (the browser sends it with each request). */
	public static final int MAX_FILE_SIZE = ImportSupport.MAX_FILE_SIZE;

	/** {@code IssueRelation::TYPES}, in their order. */
	public static final List<String> RELATION_TYPES = List.of("relates", "duplicates", "duplicated", "blocks", "blocked", "precedes", "follows",
			"copied_to", "copied_from");

	/** {@code IssueImport::AUTO_MAPPABLE_FIELDS} and their labels (en, ja). */
	private static final Map<String, String[]> AUTO_MAPPABLE = autoMappable();

	private static Map<String, String[]> autoMappable() {
		Map<String, String[]> m = new LinkedHashMap<>();
		m.put("tracker", new String[] { "Tracker", "トラッカー" });
		m.put("subject", new String[] { "Subject", "題名" });
		m.put("description", new String[] { "Description", "説明" });
		m.put("status", new String[] { "Status", "ステータス" });
		m.put("priority", new String[] { "Priority", "優先度" });
		m.put("category", new String[] { "Category", "カテゴリ" });
		m.put("assigned_to", new String[] { "Assignee", "担当者" });
		m.put("fixed_version", new String[] { "Target version", "対象バージョン" });
		m.put("is_private", new String[] { "Private", "プライベート" });
		m.put("parent_issue_id", new String[] { "Parent task", "親チケット" });
		m.put("start_date", new String[] { "Start date", "開始日" });
		m.put("due_date", new String[] { "Due date", "期日" });
		m.put("estimated_hours", new String[] { "Estimated time", "予定工数" });
		m.put("done_ratio", new String[] { "% Done", "進捗率" });
		m.put("unique_id", new String[] { "Unique ID", "Unique ID" });
		m.put("relation_duplicates", new String[] { "Is duplicate of", "次のチケットと重複" });
		m.put("relation_duplicated", new String[] { "Has duplicate", "次のチケットが重複" });
		m.put("relation_blocks", new String[] { "Blocks", "ブロック先" });
		m.put("relation_blocked", new String[] { "Blocked by", "ブロック元" });
		m.put("relation_relates", new String[] { "Related to", "関連している" });
		m.put("relation_precedes", new String[] { "Precedes", "次のチケットに先行" });
		m.put("relation_follows", new String[] { "Follows", "次のチケットに後続" });
		m.put("relation_copied_to", new String[] { "Copied to", "コピー先" });
		m.put("relation_copied_from", new String[] { "Copied from", "コピー元" });
		return m;
	}

	/** The mapping keys a request may set. */
	private static final Pattern MAPPING_KEY = Pattern.compile(
			"project_id|tracker|status|subject|description|priority|category|assigned_to|fixed_version|is_private|parent_issue_id|start_date"
					+ "|due_date|estimated_hours|done_ratio|unique_id|create_categories|create_versions|cf_\\d{1,9}|relation_[a-z_]{1,20}");

	/** The issue relation declarations ({@code IssueImport#relation_values}). */
	private static final Pattern RELATION = Pattern.compile("\\A(?<uid>(?<isid>#)?(?<id>\\d+)|.+?)(?:\\s+(?<delay>-?\\d+)d)?\\z");

	private final Database db;
	private final SettingsRepository settings;
	private final Clock clock;
	private final IssueEditService issues;
	private final MasterRepository masters;
	private final ImportSupport support;

	public IssueImportService(Database db, SettingsRepository settings, Clock clock, IssueEditService issues) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.issues = Objects.requireNonNull(issues, "issues");
		this.masters = new MasterRepository(db);
		this.support = new ImportSupport(db, settings, clock);
	}

	// =========================================================================================
	// authorization and the steps before the run
	// =========================================================================================

	/** {@code IssueImport.authorized?}: {@code import_issues} and {@code add_issues} in some project. */
	public static boolean authorized(AccessControl access) {
		return access.allowedToGlobally("import_issues") && access.allowedToGlobally("add_issues");
	}

	private static void authorize(AccessControl access) {
		if (!authorized(access)) {
			throw new ForbiddenException();
		}
	}

	/**
	 * {@code Import#set_default_settings}: the separator, wrapper, line end and encoding guessed
	 * from the head of the file, the date format of the user's language, no notifications, and
	 * the project when given.
	 */
	public ImportSettings defaults(AccessControl access, UserAccount user, byte[] file, Long projectId) {
		authorize(access);
		return support.defaults(user, file, projectId);
	}

	/** The rows of the file with the settings, the header first; at least one row after it. */
	public static List<List<String>> rows(byte[] file, ImportSettings s) {
		return ImportSupport.rows(file, s);
	}

	/** What the mapping page shows ({@code ImportsController#mapping}). */
	public record Mapping(ImportSettings settings, int total, List<List<String>> preview, List<String> headers, List<ProjectOption> projects,
			Long projectId, List<Option> trackers, List<Option> customFields, boolean canCreateCategories, boolean canCreateVersions) {
	}

	/**
	 * The mapping page for the file: the headers and the first rows, the projects with
	 * {@code import_issues} (and {@code add_issues}), the trackers of the project, the custom
	 * fields to map, and the mapping with the fields not mapped yet found by their name or label
	 * in the headers ({@code auto_map_fields}).
	 */
	public Mapping mapping(AccessControl access, UserAccount user, byte[] file, ImportSettings s, String uiLanguage) {
		authorize(access);
		List<List<String>> rows = rows(file, s);
		List<ProjectOption> projects = projects(access);
		Long projectId = project(projects, s.mapping.get("project_id"));
		List<Option> trackers = List.of();
		List<Option> fields = List.of();
		boolean categories = false;
		boolean versions = false;
		if (projectId != null) {
			trackers = trackers(user, projectId);
			Long trackerId = fixedTracker(s.mapping.get("tracker"), trackers);
			fields = customFields(access, user, projectId, trackerId);
			categories = access.allowedTo("manage_categories", projectId);
			versions = access.allowedTo("manage_versions", projectId);
		}
		ImportSupport.autoMap(s, rows.get(0), AUTO_MAPPABLE, fields, uiLanguage); // l(): the language of the request
		List<String> headers = rows.get(0).stream().map(h -> h == null ? "" : h).toList();
		return new Mapping(s, rows.size() - 1, rows.subList(0, Math.min(4, rows.size())), headers, projects, projectId, trackers, fields,
				categories, versions);
	}

	/** {@code allowed_target_projects}: {@code import_issues} (and {@code add_issues}, to save the issues), in tree order. */
	public List<ProjectOption> projects(AccessControl access) {
		Set<Long> allowed = new HashSet<>(access.allowedProjectIds("import_issues"));
		allowed.retainAll(access.allowedProjectIds("add_issues"));
		return support.projects(allowed);
	}

	/** {@code allowed_target_trackers} of a new issue in the project. */
	private List<Option> trackers(UserAccount user, long projectId) {
		try {
			return issues.form(user, null, Map.of("project_id", String.valueOf(projectId))).trackers();
		} catch (ForbiddenException e) {
			return List.of();
		}
	}

	/** {@code IssueImport#tracker}: "value:{id}" of an allowed tracker. */
	private static Long fixedTracker(String mapped, List<Option> trackers) {
		return ImportSupport.fixedValue(mapped, trackers);
	}

	/**
	 * {@code mappable_custom_fields}: with a fixed tracker, the fields the user may set on a new issue;
	 * else the project's issue custom fields (those the user may see).
	 */
	private List<Option> customFields(AccessControl access, UserAccount user, long projectId, Long trackerId) {
		if (trackerId != null) {
			try {
				return issues.form(user, null, Map.of("project_id", String.valueOf(projectId), "tracker_id", String.valueOf(trackerId)))
						.customFields().stream().map(f -> new Option(String.valueOf(f.id()), f.name())).toList();
			} catch (ForbiddenException e) {
				return List.of();
			}
		}
		return masters.issueCustomFields(projectId).stream().filter(f -> masters.visibleBy(f, projectId, access))
				.map(f -> new Option(String.valueOf(f.id()), f.name())).toList();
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

	/** An issue import of the user. */
	private Optional<Imp> find(UserAccount user, String filename) {
		return support.find(user, filename).filter(i -> TYPE.equals(i.type()));
	}

	/**
	 * Starts an import of the file with the settings and the mapping (the {@code imports} row) and
	 * runs it for at most {@link #MAX_TIME}. {@code errorText} turns field errors into the item's
	 * message (Rails' {@code full_messages} joined with new lines).
	 */
	public Progress start(AccessControl access, UserAccount user, byte[] file, ImportSettings s, String uiLanguage,
			Function<Map<String, String>, String> errorText) {
		authorize(access);
		s.validate();
		List<List<String>> rows = rows(file, s);
		Long projectId = project(projects(access), s.mapping.get("project_id"));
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
		return run(access, user, imp, rows(file, imp.settings()), uiLanguage, errorText);
	}

	/** The state of the run of one request. */
	private final class Run {
		final AccessControl access;
		final UserAccount user;
		final Imp imp;
		final ImportSettings s;
		final Function<Map<String, String>, String> errorText;
		/** {@code lu(user)}: "yes" of the private column */
		final String language;
		/** {@code l()}: the request's language (Yes / No of a boolean field) */
		final String uiLanguage;
		final long projectId;
		final List<Option> trackers;
		final Long fixedTrackerId;
		final boolean createCategories;
		final boolean createVersions;
		final Map<String, IssueEditService.Form> forms = new HashMap<>();
		boolean settingsChanged;

		Run(AccessControl access, UserAccount user, Imp imp, String uiLanguage, Function<Map<String, String>, String> errorText) {
			this.access = access;
			this.user = user;
			this.imp = imp;
			this.s = imp.settings();
			this.errorText = errorText;
			this.language = support.language(user);
			this.uiLanguage = ImportSupport.ui(uiLanguage);
			this.projectId = Long.parseLong(s.mapping.get("project_id"));
			this.trackers = trackers(user, projectId);
			this.fixedTrackerId = fixedTracker(s.mapping.get("tracker"), trackers);
			this.createCategories = access.allowedTo("manage_categories", projectId) && "1".equals(s.mapping.get("create_categories"));
			this.createVersions = access.allowedTo("manage_versions", projectId) && "1".equals(s.mapping.get("create_versions"));
		}
	}

	/** {@code Import#run}: the rows after the last imported one, until the time is up. */
	private Progress run(AccessControl access, UserAccount user, Imp imp, List<List<String>> rows, String uiLanguage,
			Function<Map<String, String>, String> errorText) {
		String mapped = imp.settings().mapping.get("project_id");
		if (mapped == null || !mapped.matches("\\d{1,18}") || projects(access).stream().noneMatch(p -> String.valueOf(p.id()).equals(mapped))) {
			throw new ForbiddenException();
		}
		Run run = new Run(access, user, imp, uiLanguage, errorText);
		return support.run(imp, rows, new ImportSupport.RowImporter() {
			@Override
			public void importRow(List<String> row, int position) {
				IssueImportService.this.importRow(run, row, position);
			}

			@Override
			public boolean settingsChanged() {
				return run.settingsChanged;
			}
		});
	}

	/** One row: the issue (or the errors), the item, the relations and the callbacks waiting for this row. */
	private void importRow(Run run, List<String> row, int position) {
		ImportSettings s = run.s;
		String uniqueId = s.useUniqueId() ? value(s, row, "unique_id") : null;
		Long issueId = null;
		String message = null;
		try {
			Map<String, Object> params = build(run, row, position);
			if (params.get("tracker_id") == null) {
				// the tracker is not one of the allowed ones: issue.tracker_id = nil, so no default status either
				Map<String, String> errors = new LinkedHashMap<>();
				if (value(s, row, "subject") == null) {
					errors.put("subject", "error.blank");
				}
				errors.put("tracker", "error.blank");
				errors.put("status", "error.blank"); // no tracker: no status is allowed
				message = run.errorText.apply(errors);
			} else {
				issueId = s.notifies() ? issues.create(run.user, params).issueId()
						: MailEvents.without(() -> issues.create(run.user, params).issueId());
			}
		} catch (ValidationException e) {
			message = run.errorText.apply(e.fieldErrors());
		} catch (ForbiddenException | NotFoundException e) {
			message = run.errorText.apply(Map.of("base", "error.forbidden"));
		}
		support.item(run.imp.id(), position, issueId, message, uniqueId);
		if (issueId != null) {
			Long id = issueId;
			withNotifications(run, () -> relations(run, row, position, id));
		}
		Object key = s.useUniqueId() ? uniqueId : (Object) (long) position;
		Long id = issueId;
		withNotifications(run, () -> callbacks(run, key, id));
	}

	private void withNotifications(Run run, Runnable work) {
		if (run.s.notifies()) {
			work.run();
		} else {
			MailEvents.without(() -> {
				work.run();
				return null;
			});
		}
	}

	/** The form of a new issue for the project, tracker and status (the choices: assignees, custom fields), cached. */
	private IssueEditService.Form form(Run run, Long trackerId, Long statusId) {
		String key = trackerId + "/" + statusId;
		return run.forms.computeIfAbsent(key, k -> {
			Map<String, Object> p = new LinkedHashMap<>();
			p.put("project_id", String.valueOf(run.projectId));
			p.put("tracker_id", String.valueOf(trackerId));
			if (statusId != null) {
				p.put("status_id", String.valueOf(statusId));
			}
			return issues.form(run.user, null, p);
		});
	}

	private Optional<Long> named(String sql, Object... args) {
		return db.queryOne(PreparedSql.of(sql, args), r -> r.getLong(1));
	}

	/** {@code IssueImport#build_object}: the {@code issue[...]} parameters of a row. */
	private Map<String, Object> build(Run run, List<String> row, int position) {
		ImportSettings s = run.s;
		Map<String, Object> params = new LinkedHashMap<>();
		params.put("project_id", String.valueOf(run.projectId));
		Long trackerId = run.fixedTrackerId;
		if (trackerId == null) {
			String name = value(s, row, "tracker");
			if (name != null) {
				String n = name.strip();
				trackerId = run.trackers.stream().filter(t -> t.name().toLowerCase(Locale.ROOT).equals(n.toLowerCase(Locale.ROOT))).findFirst()
						.map(t -> Long.parseLong(t.id())).orElse(null);
			}
		}
		params.put("tracker_id", trackerId == null ? null : String.valueOf(trackerId));
		if (trackerId == null) {
			return params;
		}
		putIfPresent(params, "subject", value(s, row, "subject"));
		putIfPresent(params, "description", value(s, row, "description"));
		Long statusId = null;
		String status = value(s, row, "status");
		if (status != null) {
			statusId = named("select id from issue_statuses where LOWER(name) = LOWER(?) order by id", status.strip()).orElse(null);
			if (statusId != null) {
				params.put("status_id", String.valueOf(statusId));
			}
		}
		String priority = value(s, row, "priority");
		if (priority != null) {
			named("select id from enumerations where type = ? and active = ? and LOWER(name) = LOWER(?) order by id", "IssuePriority", true,
					priority.strip()).ifPresent(id -> params.put("priority_id", String.valueOf(id)));
		}
		String category = value(s, row, "category");
		if (category != null) {
			Optional<Long> c = named("select id from issue_categories where project_id = ? and LOWER(name) = LOWER(?) order by name",
					run.projectId, category.strip());
			if (c.isEmpty() && run.createCategories) {
				try {
					c = Optional.of(new CategoryService(db, settings).create(run.projectId, run.user, Map.of("name", category)));
				} catch (ValidationException | ForbiddenException e) {
					LOG.debug("Category {} not created: {}", category, e.getMessage());
				}
			}
			c.ifPresent(id -> params.put("category_id", String.valueOf(id)));
		}
		IssueEditService.Form form;
		try {
			form = form(run, trackerId, statusId);
		} catch (ForbiddenException | NotFoundException e) {
			form = null;
		}
		String assignee = value(s, row, "assigned_to");
		if (assignee != null && form != null) {
			support.detectByKeyword(form.assignees(), assignee).ifPresent(id -> params.put("assigned_to_id", String.valueOf(id)));
		}
		String version = value(s, row, "fixed_version");
		if (version != null) {
			Optional<Long> v = named("select id from versions where project_id = ? and LOWER(name) = LOWER(?) order by id", run.projectId,
					version.strip());
			if (v.isEmpty()) {
				String n = version.strip().toLowerCase(Locale.ROOT);
				v = masters.sharedVersions(run.projectId).stream().filter(x -> x.name().toLowerCase(Locale.ROOT).equals(n)).map(x -> x.id())
						.findFirst();
			}
			if (v.isEmpty() && run.createVersions) {
				try {
					v = Optional.of(new VersionEditService(db, settings, clock).create(run.projectId, run.user, Map.of("name", version)));
				} catch (ValidationException | ForbiddenException e) {
					LOG.debug("Version {} not created: {}", version, e.getMessage());
				}
			}
			v.ifPresent(id -> params.put("fixed_version_id", String.valueOf(id)));
		}
		String isPrivate = value(s, row, "is_private");
		if (isPrivate != null && (isPrivate.equals(run.language.equals("ja") ? "はい" : "yes") || isPrivate.equals("1"))) {
			params.put("is_private", "1");
		}
		String parent = value(s, row, "parent_issue_id");
		if (parent != null) {
			if (parent.startsWith("#")) {
				params.put("parent_issue_id", parent.substring(1));
			} else if (s.useUniqueId()) {
				Optional<Long> id = itemObject("unique_id", parent, run.imp.id());
				if (id.isPresent()) {
					params.put("parent_issue_id", String.valueOf(id.get()));
				} else {
					addCallback(run, parent, "set_as_parent", List.of((long) position));
				}
			} else if (parent.matches("\\d+")) {
				long p = rubyToI(parent);
				if (p > position) {
					addCallback(run, p, "set_as_parent", List.of((long) position));
				} else {
					itemObject("position", p, run.imp.id()).ifPresent(id -> params.put("parent_issue_id", String.valueOf(id)));
				}
			} else {
				params.put("parent_issue_id", parent); // something is odd: the validation says so
			}
		}
		putIfPresent(params, "start_date", date(s, row, "start_date"));
		putIfPresent(params, "due_date", date(s, row, "due_date"));
		putIfPresent(params, "estimated_hours", value(s, row, "estimated_hours"));
		putIfPresent(params, "done_ratio", value(s, row, "done_ratio"));
		if (form != null) {
			Map<String, Object> cfs = new LinkedHashMap<>();
			for (FieldDef f : form.customFields()) {
				String key = "cf_" + f.id();
				String v = "date".equals(f.format()) ? date(s, row, key) : value(s, row, key);
				if (v != null) {
					cfs.put(String.valueOf(f.id()), support.valueFromKeyword(new ImportSupport.Field(f.id(), f.format(), f.multiple(), f.options()), v,
							run.uiLanguage));
				}
			}
			if (!cfs.isEmpty()) {
				params.put("custom_field_values", cfs);
			}
		}
		return params;
	}

	private static void putIfPresent(Map<String, Object> params, String key, String value) {
		if (value != null) {
			params.put(key, value);
		}
	}

	/** The issue of an item of this import (by position or unique id), if saved. */
	private Optional<Long> itemObject(String column, Object value, long importId) {
		return db.queryOne(PreparedSql.of("select obj_id from import_items where import_id = ? and " + column + " = ? order by id", importId,
				value), r -> r.getNullableLong(1));
	}

	private void addCallback(Run run, Object key, String name, List<Object> args) {
		if (run.s.callbacks == null) {
			run.s.callbacks = new LinkedHashMap<>();
		}
		run.s.callbacks.computeIfAbsent(key, k -> new ArrayList<>()).add(new ArrayList<>(List.of(name, new ArrayList<>(args))));
		run.settingsChanged = true;
	}

	/** {@code do_callbacks}: the callbacks waiting for this row (its position or unique id). */
	private void callbacks(Run run, Object key, Long issueId) {
		if (key == null || run.s.callbacks == null) {
			return;
		}
		List<List<Object>> list = run.s.callbacks.remove(key);
		if (list == null) {
			return;
		}
		run.settingsChanged = true;
		for (List<Object> cb : list) {
			if (cb.size() < 2 || !(cb.get(1) instanceof List<?> args) || args.isEmpty() || issueId == null) {
				continue; // set_relation_callback returns for an unsaved issue; set_as_parent then sets no parent
			}
			Optional<Long> other = itemObject("position", ((Number) args.get(0)).longValue(), run.imp.id());
			if (other.isEmpty()) {
				continue;
			}
			if ("set_as_parent".equals(cb.get(0))) {
				issues.importParent(run.user, other.get(), issueId);
			} else if ("set_relation".equals(cb.get(0)) && args.size() >= 2) {
				issues.importRelation(run.user, other.get(), String.valueOf(args.get(1)), issueId,
						args.size() >= 3 && args.get(2) != null ? String.valueOf(args.get(2)) : null);
			}
		}
	}

	/** {@code build_relations}: the relations of the columns, to issues ("#id") or rows (position or unique id). */
	private void relations(Run run, List<String> row, int position, long issueId) {
		for (String type : RELATION_TYPES) {
			boolean hasDelay = type.equals("precedes") || type.equals("follows");
			String content = value(run.s, row, "relation_" + type);
			if (content == null) {
				continue;
			}
			for (String declaration : content.split(",")) {
				Matcher m = RELATION.matcher(declaration.strip());
				if (!m.matches()) {
					continue;
				}
				String delay = m.group("delay");
				if (delay != null && !hasDelay) {
					continue;
				}
				Long toId = null;
				if (m.group("isid") != null && m.group("id") != null) {
					toId = parseId(m.group("id"));
					if (toId == null) {
						continue;
					}
				} else if (run.s.useUniqueId() && m.group("uid") != null) {
					String uid = m.group("uid");
					Optional<Long> found = itemObject("unique_id", uid, run.imp.id());
					if (found.isEmpty()) {
						addCallback(run, uid, "set_relation", new ArrayList<>(java.util.Arrays.asList((long) position, type, delay)));
						continue;
					}
					toId = found.get();
				} else if (m.group("id") != null) {
					long pos = rubyToI(m.group("id"));
					if (pos > position) {
						addCallback(run, pos, "set_relation", new ArrayList<>(java.util.Arrays.asList((long) position, type, delay)));
						continue;
					}
					toId = itemObject("position", pos, run.imp.id()).orElse(null);
				} else {
					continue;
				}
				if (toId != null) {
					issues.importRelation(run.user, issueId, type, toId, delay);
				}
			}
		}
	}

	private static Long parseId(String s) {
		try {
			return Long.parseLong(s);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	// =========================================================================================
	// the result
	// =========================================================================================

	/** A saved issue of the import ({@code saved_objects}). */
	public record SavedIssue(int position, long issueId, String tracker, String status, String subject) {
	}

	public record Result(String id, int total, boolean finished, List<SavedIssue> saved, List<Failed> failed) {
	}

	/** {@code ImportsController#show}: an import of the user (also one made with Redmine). */
	public Result result(AccessControl access, UserAccount user, String filename) {
		authorize(access);
		Imp imp = find(user, filename).orElseThrow(() -> new NotFoundException("import " + filename));
		List<SavedIssue> saved = db.queryList(PreparedSql.of("select ii.position, i.id, t.name, s.name, i.subject from import_items ii"
				+ " join issues i on i.id = ii.obj_id left join trackers t on t.id = i.tracker_id left join issue_statuses s on s.id = i.status_id"
				+ " where ii.import_id = ? order by i.id", imp.id()),
				r -> new SavedIssue(r.getInt(1), r.getLong(2), r.getString(3), r.getString(4), r.getString(5)));
		List<Failed> failed = support.failed(imp.id());
		return new Result(imp.filename(), imp.totalItems() == null ? 0 : imp.totalItems(), imp.finished(), saved, failed);
	}
}
