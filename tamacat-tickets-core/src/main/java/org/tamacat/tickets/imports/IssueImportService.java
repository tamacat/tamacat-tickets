/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.imports;

import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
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
import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.issue.edit.IssueEditService.FieldDef;
import org.tamacat.tickets.issue.edit.IssueEditService.Option;
import org.tamacat.tickets.issue.query.CsvLocale;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.version.CategoryService;
import org.tamacat.tickets.version.VersionEditService;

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
	public static final int MAX_FILE_SIZE = 5 * 1024 * 1024;

	/** {@code ImportsController#run}: {@code max_time => 10.seconds}. */
	public static final Duration MAX_TIME = Duration.ofSeconds(10);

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
	private final SecureRandom random = new SecureRandom();

	public IssueImportService(Database db, SettingsRepository settings, Clock clock, IssueEditService issues) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.issues = Objects.requireNonNull(issues, "issues");
		this.masters = new MasterRepository(db);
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

	private static String ui(String language) {
		return language != null && language.startsWith("ja") ? "ja" : "en";
	}

	/** {@code lu(user, ...)}: the user's language, else {@code default_language}. */
	private String language(UserAccount user) {
		String l = user.language();
		if (l == null || l.isBlank()) {
			l = settings.raw("default_language").orElse("en");
		}
		return l.startsWith("ja") ? "ja" : "en";
	}

	/**
	 * {@code Import#set_default_settings}: the separator, wrapper, line end and encoding guessed
	 * from the head of the file, the date format of the user's language, no notifications, and
	 * the project when given.
	 */
	public ImportSettings defaults(AccessControl access, UserAccount user, byte[] file, Long projectId) {
		authorize(access);
		CsvLocale loc = CsvLocale.of(language(user));
		ImportSettings s = new ImportSettings();
		s.encoding = loc.encoding();
		if (file != null && file.length > 0) {
			byte[] head = head(file);
			String text = new String(head, java.nio.charset.StandardCharsets.ISO_8859_1);
			s.separator = count(text, ';') > count(text, ',') ? ";" : ",";
			s.newline = text.contains("\r\n") ? "\r\n" : "";
			s.wrapper = count(text, '\'') > count(text, '"') ? "'" : "\"";
			s.encoding = guessEncoding(head).orElse(loc.encoding());
		}
		s.dateFormat = language(user).equals("ja") ? "%Y/%m/%d" : "%m/%d/%Y";
		s.notifications = "0";
		if (projectId != null && db.queryOne(PreparedSql.of("select id from projects where id = ?", projectId), r -> r.getLong(1)).isPresent()) {
			s.mapping.put("project_id", String.valueOf(projectId));
		}
		return s;
	}

	/** {@code read_file_head}: 4 KiB, cut after the last line feed. */
	private static byte[] head(byte[] file) {
		if (file.length <= 4096) {
			return file;
		}
		int end = 4096;
		for (int i = 4095; i >= 0; i--) {
			if (file[i] == '\n') {
				end = i + 1;
				break;
			}
		}
		return java.util.Arrays.copyOf(file, end);
	}

	private static int count(String s, char c) {
		int n = 0;
		for (int i = 0; i < s.length(); i++) {
			if (s.charAt(i) == c) {
				n++;
			}
		}
		return n;
	}

	/** {@code Redmine::CodesetUtil.guess_encoding} over {@code repositories_encodings}, as one of {@code Setting::ENCODINGS}. */
	private Optional<String> guessEncoding(byte[] head) {
		List<String> encodings = new ArrayList<>();
		for (String e : settings.raw("repositories_encodings").orElse("").split(",")) {
			if (!e.isBlank()) {
				encodings.add(e.strip());
			}
		}
		if (encodings.isEmpty()) {
			encodings.add("UTF-8");
		}
		for (String e : encodings) {
			Charset cs = CsvFile.charset(e);
			if (cs == null) {
				try {
					cs = Charset.forName(e);
				} catch (IllegalArgumentException ex) {
					continue;
				}
			}
			if (CsvFile.valid(head, cs)) {
				Charset found = cs;
				return CsvFile.ENCODINGS.stream().filter(x -> x.equalsIgnoreCase(e)).findFirst()
						.or(() -> CsvFile.ENCODINGS.stream().filter(x -> found.equals(CsvFile.charset(x))).findFirst());
			}
		}
		return Optional.empty();
	}

	/** The rows of the file with the settings, the header first; at least one row after it. */
	public static List<List<String>> rows(byte[] file, ImportSettings s) {
		List<List<String>> rows = CsvFile.parse(CsvFile.decode(file, s.encoding), s.separator, s.wrapper, s.newline);
		if (rows.size() < 2) {
			throw ImportFileException.noData();
		}
		return rows;
	}

	/** A project for the mapping's list: indented by its level among the listed ones. */
	public record ProjectOption(long id, String name, int level) {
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
		autoMap(s, rows.get(0), fields, ui(uiLanguage)); // l(): the language of the request
		List<String> headers = rows.get(0).stream().map(h -> h == null ? "" : h).toList();
		return new Mapping(s, rows.size() - 1, rows.subList(0, Math.min(4, rows.size())), headers, projects, projectId, trackers, fields,
				categories, versions);
	}

	/** {@code allowed_target_projects}: {@code import_issues} (and {@code add_issues}, to save the issues), in tree order. */
	public List<ProjectOption> projects(AccessControl access) {
		Set<Long> allowed = new HashSet<>(access.allowedProjectIds("import_issues"));
		allowed.retainAll(access.allowedProjectIds("add_issues"));
		record P(long id, String name, long lft, long rgt) {
		}
		List<P> list = db.queryList(PreparedSql.of("select id, name, lft, rgt from projects order by lft"),
				r -> new P(r.getLong(1), r.getString(2), r.getLong(3), r.getLong(4))).stream().filter(p -> allowed.contains(p.id())).toList();
		List<ProjectOption> out = new ArrayList<>();
		List<P> ancestors = new ArrayList<>();
		for (P p : list) {
			while (!ancestors.isEmpty() && ancestors.get(ancestors.size() - 1).rgt() < p.rgt()) {
				ancestors.remove(ancestors.size() - 1);
			}
			out.add(new ProjectOption(p.id(), p.name(), ancestors.size()));
			ancestors.add(p);
		}
		return out;
	}

	/** {@code IssueImport#project}: the mapped project if allowed, else the first allowed one. */
	private static Long project(List<ProjectOption> projects, String mapped) {
		if (mapped != null && mapped.matches("\\d{1,18}")) {
			long id = Long.parseLong(mapped);
			if (projects.stream().anyMatch(p -> p.id() == id)) {
				return id;
			}
		}
		return projects.isEmpty() ? null : projects.get(0).id();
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
		Matcher m = mapped == null ? null : Pattern.compile("\\Avalue:(\\d{1,18})\\z").matcher(mapped);
		if (m != null && m.matches()) {
			String id = m.group(1);
			if (trackers.stream().anyMatch(t -> t.id().equals(id))) {
				return Long.parseLong(id);
			}
		}
		return null;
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

	/** {@code auto_map_fields}: a field not in the mapping yet takes the column with its name or label (case ignored). */
	private static void autoMap(ImportSettings s, List<String> header, List<Option> fields, String language) {
		if (CsvFile.blank(s.encoding)) {
			return;
		}
		List<String> headers = header.stream().map(h -> h == null ? null : h.toLowerCase(Locale.ROOT)).toList();
		int lang = language.equals("ja") ? 1 : 0;
		AUTO_MAPPABLE.forEach((field, labels) -> {
			if (s.mapping.containsKey(field)) {
				return;
			}
			int i = headers.indexOf(field);
			if (i < 0) {
				i = headers.indexOf(labels[lang].toLowerCase(Locale.ROOT));
			}
			if (i >= 0) {
				s.mapping.put(field, String.valueOf(i));
			}
		});
		for (Option f : fields) {
			String key = "cf_" + f.id();
			if (s.mapping.containsKey(key)) {
				continue;
			}
			int i = headers.indexOf(key);
			if (i < 0) {
				i = headers.indexOf(f.name().toLowerCase(Locale.ROOT));
			}
			if (i >= 0) {
				s.mapping.put(key, String.valueOf(i));
			}
		}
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

	/** The state of an import after a run. */
	public record Progress(String id, int current, int total, boolean finished) {
	}

	private record Imp(long id, String filename, long userId, ImportSettings settings, Integer totalItems, boolean finished) {
	}

	private Optional<Imp> find(UserAccount user, String filename) {
		if (filename == null || !filename.matches("[0-9a-f]{1,64}")) {
			return Optional.empty();
		}
		return db.queryOne(PreparedSql.of("select id, filename, user_id, settings, total_items, finished from imports"
				+ " where user_id = ? and filename = ? and type = ?", user.id(), filename, TYPE),
				r -> new Imp(r.getLong(1), r.getString(2), r.getLong(3), ImportSettings.fromYaml(r.getString(4)),
						r.getNullableInt(5), r.getBoolean(6)));
	}

	private static String digest(byte[] file) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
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
		s.digest = digest(file);
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		byte[] name = new byte[16];
		random.nextBytes(name);
		String filename = HexFormat.of().formatHex(name);
		int total = rows.size() - 1;
		long id = db.inTransaction(tx -> tx.insertAndGetKey(PreparedSql.of("insert into imports (type, user_id, filename, settings, total_items,"
				+ " finished, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)", TYPE, user.id(), filename, s.toYaml(), total, false, now,
				now)));
		return run(access, user, new Imp(id, filename, user.id(), s, total, false), rows, uiLanguage, errorText);
	}

	/** Runs an unfinished import of the user again with the same file, from where it stopped. */
	public Progress resume(AccessControl access, UserAccount user, String filename, byte[] file, String uiLanguage,
			Function<Map<String, String>, String> errorText) {
		authorize(access);
		Imp imp = find(user, filename).orElseThrow(() -> new NotFoundException("import " + filename));
		if (imp.finished()) {
			return new Progress(imp.filename(), imp.totalItems() == null ? 0 : imp.totalItems(), imp.totalItems() == null ? 0 : imp.totalItems(),
					true);
		}
		if (imp.settings().digest != null && !imp.settings().digest.equals(digest(file))) {
			throw new ConflictException("error.import.otherFile");
		}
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
			this.language = language(user);
			this.uiLanguage = ui(uiLanguage);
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
		int resumeAfter = db.queryOne(PreparedSql.of("select max(position) from import_items where import_id = ?", imp.id()),
				r -> r.getNullableInt(1) == null ? 0 : r.getNullableInt(1)).orElse(0);
		Instant started = clock.instant();
		int imported = 0;
		int current = 0;
		boolean interrupted = false;
		for (int position = 1; position < rows.size(); position++) {
			if (Duration.between(started, clock.instant()).compareTo(MAX_TIME) >= 0) {
				interrupted = true;
				break;
			}
			if (position > resumeAfter) {
				importRow(run, rows.get(position), position);
				imported++;
			}
			current = position;
		}
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		boolean finished = imported == 0 || !interrupted;
		int cur = current;
		db.inTransaction(tx -> {
			if (run.settingsChanged) {
				tx.update(PreparedSql.of("update imports set settings = ?, updated_at = ? where id = ?", run.s.toYaml(), now, imp.id()));
			}
			if (finished) {
				if (imp.totalItems() == null) {
					tx.update(PreparedSql.of("update imports set total_items = ? where id = ?", cur, imp.id()));
				}
				tx.update(PreparedSql.of("update imports set finished = ?, updated_at = ? where id = ?", true, now, imp.id()));
			}
			return null;
		});
		int total = imp.totalItems() == null ? cur : imp.totalItems();
		return new Progress(imp.filename(), current, total, finished);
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
		long saved = issueId == null ? 0 : issueId;
		String msg = message;
		db.update(PreparedSql.of("insert into import_items (import_id, position, obj_id, message, unique_id) values (?, ?, ?, ?, ?)",
				run.imp.id(), position, issueId == null ? BindValue.ofNull(java.sql.Types.INTEGER) : (Object) saved,
				msg == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : msg,
				uniqueId == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : uniqueId));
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

	/** {@code row_value}: the mapped column's value, null when blank. */
	private static String value(ImportSettings s, List<String> row, String key) {
		String index = s.mapping.get(key);
		if (CsvFile.blank(index)) {
			return null;
		}
		long i = rubyToI(index);
		if (i < 0) {
			i += row.size();
		}
		if (i < 0 || i >= row.size()) {
			return null;
		}
		return CsvFile.presence(row.get((int) i));
	}

	/** Ruby's {@code String#to_i}. */
	private static long rubyToI(String s) {
		Matcher m = Pattern.compile("\\A\\s*([+-]?\\d{1,9})").matcher(s);
		return m.find() ? Long.parseLong(m.group(1)) : 0;
	}

	/** {@code row_date}: the date in the date format ("YYYY-MM-DD"), or the value as it is. */
	private static String date(ImportSettings s, List<String> row, String key) {
		String v = value(s, row, key);
		if (v == null) {
			return null;
		}
		String format = ImportSettings.DATE_FORMATS.contains(s.dateFormat) ? s.dateFormat : ImportSettings.DATE_FORMATS.get(0);
		LocalDate d = strptime(v, format);
		return d == null ? v : d.toString();
	}

	/** {@code Date.strptime} for the formats of {@code DATE_FORMATS}. */
	static LocalDate strptime(String v, String format) {
		StringBuilder re = new StringBuilder("\\A");
		List<Character> order = new ArrayList<>();
		for (int i = 0; i < format.length(); i++) {
			char c = format.charAt(i);
			if (c == '%' && i + 1 < format.length()) {
				char d = format.charAt(++i);
				re.append(d == 'Y' ? "([+-]?\\d+)" : "(\\d{1,2})");
				order.add(d);
			} else {
				re.append(Pattern.quote(String.valueOf(c)));
			}
		}
		Matcher m = Pattern.compile(re.append("\\z").toString()).matcher(v);
		if (!m.matches()) {
			return null;
		}
		try {
			int y = 0;
			int mo = 0;
			int d = 0;
			for (int i = 0; i < order.size(); i++) {
				int n = Integer.parseInt(m.group(i + 1));
				switch (order.get(i)) {
				case 'Y' -> y = n;
				case 'm' -> mo = n;
				default -> d = n;
				}
			}
			return LocalDate.of(y, mo, d);
		} catch (RuntimeException e) {
			return null;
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
			detectByKeyword(form.assignees(), assignee).ifPresent(id -> params.put("assigned_to_id", String.valueOf(id)));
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
					cfs.put(String.valueOf(f.id()), valueFromKeyword(run, f, v));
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

	/** Ruby's {@code casecmp == 0}: equal with ASCII letters' case ignored. */
	private static boolean casecmp(String a, String b) {
		if (a == null || b == null || a.length() != b.length()) {
			return false;
		}
		for (int i = 0; i < a.length(); i++) {
			char x = a.charAt(i);
			char y = b.charAt(i);
			if (x != y && !(x < 128 && y < 128 && Character.toLowerCase(x) == Character.toLowerCase(y))) {
				return false;
			}
		}
		return true;
	}

	private record Principal(long id, String type, String login, String mail, String firstname, String lastname, String name) {
	}

	/** {@code Principal.detect_by_keyword}: login, mail, "first last", then the name, among the given principals (in their order). */
	private Optional<Long> detectByKeyword(List<Option> principals, String keyword) {
		if (CsvFile.blank(keyword) || principals.isEmpty()) {
			return Optional.empty();
		}
		List<Long> ids = principals.stream().map(o -> Long.parseLong(o.id())).toList();
		Map<Long, Principal> byId = new HashMap<>();
		Map<Long, String> mails = new HashMap<>();
		db.queryList(SqlFragment.of("is_default = ?", true).and(SqlFragment.in("user_id", new ArrayList<>(ids)))
				.toSql("select user_id, address from email_addresses where").append("order by id"), r -> new Object[] { r.getLong(1), r.getString(2) })
				.forEach(x -> mails.putIfAbsent((Long) x[0], (String) x[1]));
		db.queryList(SqlFragment.in("id", new ArrayList<>(ids)).toSql("select id, type, login, firstname, lastname from users where"),
				r -> new Principal(r.getLong("id"), r.getString("type"), r.getString("login"), mails.get(r.getLong("id")), r.getString("firstname"),
						r.getString("lastname"), null))
				.forEach(p -> byId.put(p.id(), p));
		List<Principal> list = new ArrayList<>();
		for (Option o : principals) {
			Principal p = byId.get(Long.parseLong(o.id()));
			if (p != null) {
				list.add(new Principal(p.id(), p.type(), p.login(), p.mail(), p.firstname(), p.lastname(), o.name()));
			}
		}
		Optional<Principal> found = list.stream().filter(p -> casecmp(keyword, p.login() == null ? "" : p.login())).findFirst();
		if (found.isEmpty()) {
			found = list.stream().filter(p -> casecmp(keyword, p.mail() == null ? "" : p.mail())).findFirst();
		}
		if (found.isEmpty() && keyword.contains(" ")) {
			String[] parts = keyword.strip().split("\\s+");
			if (parts.length >= 2) {
				found = list.stream().filter(p -> "User".equals(p.type()) && casecmp(parts[0], p.firstname() == null ? "" : p.firstname())
						&& casecmp(parts[1], p.lastname() == null ? "" : p.lastname())).findFirst();
			}
		}
		if (found.isEmpty()) {
			found = list.stream().filter(p -> casecmp(keyword, p.name())).findFirst();
		}
		return found.map(Principal::id);
	}

	/**
	 * {@code CustomField#value_from_keyword}: a list's value, a key/value list's id (by name), a
	 * user ({@code detect_by_keyword}), a version (by name), a boolean ("Yes" / "No" of the language);
	 * other formats take the text. A multiple field splits on commas (a value may contain commas).
	 * A value that matches nothing is blank.
	 */
	private Object valueFromKeyword(Run run, FieldDef f, String keyword) {
		String format = f.format() == null ? "string" : f.format();
		Function<String, String> lookup = switch (format) {
		case "enumeration" -> k -> db.queryOne(PreparedSql.of("select id from custom_field_enumerations where custom_field_id = ?"
				+ " and LOWER(name) LIKE LOWER(?) order by id", f.id(), k), r -> String.valueOf(r.getLong(1))).orElse(null);
		case "user" -> k -> detectByKeyword(f.options(), k).map(String::valueOf).orElse(null);
		case "bool" -> {
			CsvLocale loc = CsvLocale.of(run.uiLanguage);
			yield k -> casecmp(k, loc.yes()) ? "1" : casecmp(k, loc.no()) ? "0" : null;
		}
		case "list", "version" -> {
			if (f.options().isEmpty()) {
				yield null;
			}
			yield k -> f.options().stream().filter(o -> casecmp(k, o.name())).map(Option::id).findFirst().orElse(null);
		}
		default -> null;
		};
		if (lookup == null) {
			return keyword;
		}
		if (!f.multiple()) {
			String v = lookup.apply(keyword.strip());
			return v == null ? "" : v;
		}
		// parse_keyword: the longest prefix (cut at commas) that matches, then the rest
		List<String> values = new ArrayList<>();
		String rest = keyword;
		while (!rest.isEmpty()) {
			String k = rest;
			while (true) {
				String v = lookup.apply(k.strip());
				if (v != null) {
					values.add(v);
					break;
				}
				int comma = k.lastIndexOf(',');
				if (comma < 0) {
					break;
				}
				k = k.substring(0, comma);
			}
			// keyword.slice!(/\A#{k},?/)
			if (rest.startsWith(k)) {
				rest = rest.substring(k.length());
				if (rest.startsWith(",")) {
					rest = rest.substring(1);
				}
			} else {
				break;
			}
		}
		return values;
	}

	// =========================================================================================
	// the result
	// =========================================================================================

	/** A saved issue of the import ({@code saved_objects}). */
	public record SavedIssue(int position, long issueId, String tracker, String status, String subject) {
	}

	/** An unsaved row ({@code unsaved_items}): its position and the messages. */
	public record Failed(int position, String message) {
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
		List<Failed> failed = db.queryList(PreparedSql.of("select position, message from import_items where import_id = ? and obj_id is null"
				+ " order by id", imp.id()), r -> new Failed(r.getInt(1), r.getString(2)));
		return new Result(imp.filename(), imp.totalItems() == null ? 0 : imp.totalItems(), imp.finished(), saved, failed);
	}
}
