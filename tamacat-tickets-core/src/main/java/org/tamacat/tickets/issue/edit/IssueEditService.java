/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.edit;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.master.Masters.IssueStatus;
import org.tamacat.tickets.master.Masters.Tracker;
import org.tamacat.tickets.master.Masters.Version;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.Role;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;
import org.tamacat.tickets.user.UserRepository;
import org.tamacat.tickets.yaml.RubySymbol;
import org.tamacat.tickets.yaml.RubyYaml;
import org.tamacat.tickets.yaml.UnsupportedYamlException;

/**
 * Creates and updates issues as Redmine 7.0.3's {@code IssuesController#create / #update} and the
 * {@code Issue} model do (T-106, DESIGN.md 5.2): the safe attributes of the user's roles and the
 * workflow, validation, the journal of the changes, custom values, the nested set of subtasks, the
 * derived attributes of the parents, the "child" journals of the parents, closing duplicates,
 * rescheduling following issues and the automatic watchers.
 * <p>
 * Parameters are Redmine's {@code issue[...]} form values: strings, a map for
 * {@code custom_field_values} (id to a string or a list) and lists for {@code watcher_user_ids}.
 * Moving an issue to another project (T-209) moves its time entries and the subtasks of the same
 * project, and deletes its relations unless {@code cross_project_issue_relations}.
 */
public final class IssueEditService {

	/** The largest delay of a relation, in days (about 2700 years). */
	static final int MAX_DELAY = 1_000_000;
	private static final Logger LOG = LoggerFactory.getLogger(IssueEditService.class);

	/** The saved issue and its lock version (for the next edit). */
	public record Saved(long issueId, int lockVersion, Long journalId) {
	}

	private final Database db;
	private final SettingsRepository settingsRepository;
	private final Clock clock;
	private final MasterRepository masters;
	private final Workflow workflow;
	private final AttachmentService attachments;

	public IssueEditService(Database db, SettingsRepository settings, Clock clock) {
		this(db, settings, clock, null);
	}

	/** With attachments: the {@code uploads} parameter attaches uploaded files (T-108). */
	public IssueEditService(Database db, SettingsRepository settings, Clock clock, AttachmentService attachments) {
		this.db = Objects.requireNonNull(db, "db");
		this.settingsRepository = Objects.requireNonNull(settings, "settings");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.masters = new MasterRepository(db);
		this.workflow = new Workflow(db);
		this.attachments = attachments;
	}

	// =========================================================================================
	// the state of one edit
	// =========================================================================================

	/** A custom field value while editing: a String, or a List of Strings for a multiple field. */
	private static final class Cf {
		final CustomField field;
		Object value;
		/** the value of the CustomValue built for a field without rows (autosaved first), or none */
		boolean built;
		String builtValue;

		Cf(CustomField field, Object value) {
			this.field = field;
			this.value = value;
		}
	}

	private record StoredCv(long id, long fieldId, String value) {
	}

	private final class Edit {
		final UserAccount user;
		final AccessControl access;
		final IssueSettings st;
		IssueRecord r;
		IssueRecord before; // null for a new issue
		Map<Long, Cf> cf = new LinkedHashMap<>(); // available fields, by position
		Map<Long, Object> cfBefore; // the journal's start (update)
		List<StoredCv> stored = new ArrayList<>();
		boolean cfChanged;
		boolean parentAssigned; // parent_issue_id= was called
		Long parentIssueId;
		String invalidParent;
		boolean journal; // init_journal was called
		long journalUserId;
		String notes = "";
		boolean privateNotes;
		List<Long> watcherIds = List.of();
		Integer lockVersionParam;
		final List<AttachmentService.Attachment> uploads = new ArrayList<>(); // save_attachments: to attach
		int failedUploads;
		final List<String[]> attachmentDetails = new ArrayList<>();
		/** copy_from: the attachments of the copied issue to copy ({@code Attachment#copy}) */
		final List<Long> copiedAttachmentIds = new ArrayList<>();
		/** copy_from: the lock version of the copied issue (kept by the insert) */
		Integer copiedLockVersion;
		/** the journal saved with the copy, if any (relation_added reuses it) */
		Long copyJournalId;
		/** the parent's "subtask" journals wait for the outer copy (its after_commit) */
		List<long[]> deferredParentJournals;
		/** after_project_change: the moved parent (not read from the database yet) */
		IssueRecord knownParent;
		/** after_project_change: the subtask's custom values were not loaded (project= does not reassign them) */
		boolean keepCustomValues;
		final ValidationException.Collector errors = new ValidationException.Collector();
		Map<String, String> rules; // workflow rules (cached per tracker/status)
		Long rulesKey;
		final Map<String, String> invalidDates = new LinkedHashMap<>();
		String invalidEstimated;

		Edit(UserAccount user, AccessControl access, IssueSettings st) {
			this.user = user;
			this.access = access;
			this.st = st;
		}

		boolean isNew() {
			return before == null;
		}
	}

	// =========================================================================================
	// entry points
	// =========================================================================================

	/** Creates an issue ({@code POST /projects/x/issues}). The project is {@code project_id} (an id or an identifier). */
	public Saved create(UserAccount user, Map<String, Object> params) {
		IssueSettings st = IssueSettings.of(settingsRepository);
		AccessControl access = AccessControl.forUser(db, user);
		Edit e = new Edit(user, access, st);
		e.r = new IssueRecord();
		e.r.priorityId = masters.defaultPriority().map(p -> p.id()).orElse(null);
		Long projectId = resolveProject(params.get("project_id"));
		if (projectId == null || access.rolesInProject(projectId).isEmpty() && !access.admin()) {
			throw new NotFoundException("project");
		}
		setProject(e, projectId);
		e.r.authorId = user.id();
		LocalDate today = QueryContext.of(db, settingsRepository, user, clock.getZone(), clock).today();
		if (st.startDateToday() && e.r.startDate == null) {
			e.r.startDate = today;
		}
		if (st.dueDateOffset() != null && e.r.dueDate == null) {
			e.r.dueDate = today.plusDays(st.dueDateOffset());
		}
		Map<String, Object> attrs = new LinkedHashMap<>(params);
		if ("me".equals(attrs.get("assigned_to_id"))) {
			attrs.put("assigned_to_id", String.valueOf(user.id()));
		}
		takeUploads(e, attrs);
		safeAttributes(e, attrs);
		if (e.r.trackerId == null) {
			List<Tracker> allowed = allowedTargetTrackers(e);
			if (allowed.isEmpty()) {
				throw new ForbiddenException();
			}
			setTracker(e, allowed.get(0).id());
		}
		if (e.r.statusId == null) {
			throw ValidationException.of("status_id", "error.issue.noDefaultStatus");
		}
		if (!access.allowedTo("add_issues", e.r.projectId)) {
			throw new ForbiddenException();
		}
		return save(e);
	}

	// =========================================================================================
	// copy (T-209)
	// =========================================================================================

	/** A setting "yes" / "no" / "ask" ({@code link_copied_issue}, {@code copy_attachments_on_issue_copy}). */
	private boolean askSetting(String name, String param) {
		return switch (settingsRepository.raw(name).orElse("ask").strip()) {
			case "yes" -> true;
			case "no" -> false;
			default -> "1".equals(param);
		};
	}

	/**
	 * {@code POST /projects/x/issues?copy_from=id} ({@code IssuesController#build_new_issue_from_params}
	 * and {@code create}): the copy of a visible issue ({@code copy_issues} in its project) into the
	 * project {@code project_id}, with the parameters applied over it. {@code options}:
	 * {@code link_copy}, {@code copy_attachments} ("1" when the settings ask), {@code copy_subtasks}.
	 * The copy is linked ("copied to") when asked and the projects allow the relation, and the
	 * subtasks are copied under it.
	 */
	public Saved copy(UserAccount user, long fromId, Map<String, Object> params, Map<String, String> options) {
		Map<String, Object> attrs = new LinkedHashMap<>(params);
		CopyPlan plan = buildCopy(user, fromId, attrs, options);
		Edit e = plan.e();
		if ("me".equals(attrs.get("assigned_to_id"))) {
			attrs.put("assigned_to_id", String.valueOf(user.id()));
		}
		takeUploads(e, attrs);
		safeAttributes(e, attrs);
		if (e.r.statusId == null) {
			throw ValidationException.of("status_id", "error.issue.noDefaultStatus");
		}
		Saved saved = save(e);
		e.copyJournalId = saved.journalId();
		List<long[]> deferred = new ArrayList<>();
		e.deferredParentJournals = deferred;
		afterCreateFromCopy(e, plan.src(), plan.link(), plan.subtasks(), plan.attachments(), plan.watchers());
		// after_commit of the copied subtasks: their parents' "subtask" journals
		Instant at = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		for (long[] childJournal : deferred) {
			db.inTransaction(tx -> {
				addChildJournal(tx, e, childJournal[0], childJournal[1] == 0 ? null : childJournal[1],
						childJournal[2] == 0 ? null : childJournal[2], at);
				return null;
			});
		}
		return new Saved(saved.issueId(), IssueRecord.load(db, saved.issueId()).map(x -> x.lockVersion).orElse(saved.lockVersion()),
				saved.journalId());
	}

	private record CopyPlan(Edit e, IssueRecord src, boolean link, boolean subtasks, boolean attachments, boolean watchers) {
	}

	/**
	 * {@code build_new_issue_from_params} with {@code copy_from}: the new issue copied from a visible
	 * issue into the project {@code project_id} (removed from {@code attrs}), before the parameters.
	 */
	private CopyPlan buildCopy(UserAccount user, long fromId, Map<String, Object> attrs, Map<String, String> options) {
		IssueSettings st = IssueSettings.of(settingsRepository);
		AccessControl access = AccessControl.forUser(db, user);
		Long projectId = resolveProject(attrs.get("project_id"));
		if (projectId == null || access.rolesInProject(projectId).isEmpty() && !access.admin()) {
			throw new NotFoundException("project");
		}
		if (!access.allowedTo("add_issues", projectId)) {
			throw new ForbiddenException();
		}
		IssueRecord src = IssueRecord.load(db, fromId).orElseThrow(() -> new NotFoundException("issue " + fromId));
		if (!visible(db, access, fromId)) {
			throw new NotFoundException("issue " + fromId);
		}
		if (!access.allowedTo("copy_issues", src.projectId)) {
			throw new ForbiddenException();
		}
		Map<String, String> o = options == null ? Map.of() : options;
		boolean link = askSetting("link_copied_issue", o.get("link_copy"));
		boolean attachments = askSetting("copy_attachments_on_issue_copy", o.get("copy_attachments"));
		boolean subtasks = present(o.get("copy_subtasks"));
		boolean watchers = access.allowedTo("add_issue_watchers", projectId);
		Edit e = new Edit(user, access, st);
		e.r = new IssueRecord();
		e.journal = true; // init_journal(User.current)
		e.journalUserId = user.id();
		copyFrom(e, src, attachments, watchers);
		e.parentAssigned = true;
		e.parentIssueId = src.parentId;
		setProject(e, projectId);
		LocalDate today = QueryContext.of(db, settingsRepository, user, clock.getZone(), clock).today();
		if (st.startDateToday() && e.r.startDate == null) {
			e.r.startDate = today;
		}
		if (st.dueDateOffset() != null && e.r.dueDate == null) {
			e.r.dueDate = today.plusDays(st.dueDateOffset());
		}
		return new CopyPlan(e, src, link, subtasks, attachments, watchers);
	}

	/** {@code Issue#copy_from}: the attributes but the status and dates of creation, the custom values, the author. */
	private void copyFrom(Edit e, IssueRecord src, boolean attachments, boolean watchers) {
		setTracker(e, src.trackerId);
		setProject(e, src.projectId);
		IssueRecord r = e.r;
		r.subject = src.subject;
		r.description = src.description;
		r.dueDate = src.dueDate;
		r.categoryId = src.categoryId;
		r.assignedToId = src.assignedToId;
		r.priorityId = src.priorityId;
		r.fixedVersionId = src.fixedVersionId;
		r.startDate = src.startDate;
		r.doneRatio = src.doneRatio;
		r.estimatedHours = src.estimatedHours;
		r.isPrivate = src.isPrivate;
		r.authorId = e.user.id();
		e.copiedLockVersion = src.lockVersion;
		// custom_field_values = the copied issue's values
		Edit se = editOf(e.user, e.access, e.st, src);
		loadCustomValues(se);
		reassignCustomFieldValues(e);
		se.cf.forEach((id, cf) -> {
			Cf target = e.cf.get(id);
			if (target != null) {
				// custom_field_values= : a nil value is saved as ""
				target.value = cf.value instanceof List<?> l ? new ArrayList<>(l.stream().map(x -> x == null ? "" : x).toList())
						: cf.value == null ? "" : cf.value;
			}
		});
		e.cfChanged = true;
		if (attachments) {
			e.copiedAttachmentIds.addAll(db.queryList(PreparedSql.of("select id from attachments where container_type = 'Issue'"
					+ " and container_id = ? order by id", src.id), x -> x.getLong(1)));
		}
		if (watchers) {
			// visible_watcher_users (all with view_issue_watchers, else the user), active
			List<Long> ids = db.queryList(PreparedSql.of("select w.user_id from watchers w join users u on u.id = w.user_id"
					+ " where w.watchable_type = 'Issue' and w.watchable_id = ? and u.status = 1 order by w.id", src.id), x -> x.getLong(1));
			if (!e.access.allowedTo("view_issue_watchers", src.projectId)) {
				ids = ids.stream().filter(id -> id == e.user.id()).toList();
			}
			e.watcherIds = List.copyOf(new LinkedHashSet<>(ids));
		}
	}

	/**
	 * {@code Issue#after_create_from_copy}: the "copied to" relation (same project, or
	 * {@code cross_project_issue_relations}), with a journal on both issues; then the visible
	 * subtasks, copied under the copy (not their subtasks of issues that were not copied).
	 */
	private void afterCreateFromCopy(Edit e, IssueRecord src, boolean link, boolean subtasks, boolean attachments, boolean watchers) {
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		IssueRecord copy = IssueRecord.load(db, e.r.id).orElseThrow();
		if (link && (Objects.equals(src.projectId, copy.projectId) || e.st.crossProjectRelations())) {
			db.inTransaction(tx -> {
				tx.insertAndGetKey(PreparedSql.of("insert into issue_relations (issue_from_id, issue_to_id, relation_type, delay) values (?, ?, ?, ?)",
						src.id, copy.id, "copied_to", org.tamacat.dao.BindValue.ofNull(java.sql.Types.INTEGER)));
				relationJournal(tx, e.user, e.access, e.st, IssueRecord.load(tx, src.id).orElseThrow(), "copied_to", null, copy.id, null, now);
				relationJournal(tx, e.user, e.access, e.st, IssueRecord.load(tx, copy.id).orElseThrow(), "copied_from", null, src.id,
						e.copyJournalId, now);
				return null;
			});
		}
		IssueRecord from = IssueRecord.load(db, src.id).orElseThrow();
		if (!subtasks || from.rgt == null || from.lft == null || from.rgt - from.lft <= 1) {
			return;
		}
		Map<Long, Long> copied = new LinkedHashMap<>();
		copied.put(from.id, copy.id);
		for (IssueRecord child : db.queryList(PreparedSql.of("select id from issues where root_id = ? and lft > ? and rgt < ? order by lft",
				from.rootId, from.lft, from.rgt), x -> x.getLong(1)).stream().map(id -> IssueRecord.load(db, id).orElseThrow()).toList()) {
			if (child.id.equals(copy.id) || !copied.containsKey(child.parentId) || !visible(db, e.access, child.id)) {
				continue;
			}
			Edit ce = new Edit(e.user, e.access, e.st);
			ce.r = new IssueRecord();
			ce.journal = true;
			ce.journalUserId = e.user.id();
			ce.deferredParentJournals = e.deferredParentJournals;
			copyFrom(ce, child, attachments, watchers);
			ce.r.authorId = copy.authorId;
			setProject(ce, copy.projectId);
			ce.parentAssigned = true;
			ce.parentIssueId = copied.get(child.parentId);
			if (child.fixedVersionId == null || !"open".equals(db.queryOne(PreparedSql.of("select status from versions where id = ?",
					child.fixedVersionId), x -> x.getString(1)).orElse(""))) {
				ce.r.fixedVersionId = null;
			}
			if (child.assignedToId == null || db.queryOne(PreparedSql.of("select status from users where id = ?", child.assignedToId),
					x -> x.getInt(1)).orElse(0) != 1) {
				ce.r.assignedToId = null;
			}
			try {
				ce.copyJournalId = save(ce).journalId();
			} catch (ValidationException ex) {
				LOG.debug("subtask {} not copied: {}", child.id, ex.fieldErrors());
				continue;
			}
			copied.put(child.id, ce.r.id);
			afterCreateFromCopy(ce, child, link, false, attachments, watchers);
		}
	}

	// =========================================================================================
	// the form (Redmine's issues/new, issues/edit and update_form)
	// =========================================================================================

	/** A choice in the form. */
	public record Option(String id, String name) {
	}

	/** An editable custom field: its options for lists ({@code id} is the stored value). */
	public record FieldDef(long id, String name, String format, boolean multiple, boolean required, boolean fullWidth,
			String description, List<Option> options, Object value) {
	}

	/**
	 * What the form shows for the current values: the values after the given changes, the fields the
	 * user may change ({@code safe}), the required ones, and the choices.
	 */
	public record Form(Long issueId, int lockVersion, long projectId, Map<String, Object> values, Set<String> safe, Set<String> required,
			List<Option> trackers, List<Option> statuses, List<Option> priorities, List<Option> assignees, List<Option> categories,
			List<Option> versions, List<FieldDef> customFields, boolean notes, boolean privateNotes, List<Option> watchers,
			List<Option> projects) {
	}

	/**
	 * The form for a new issue ({@code issueId} null, {@code project_id} in the parameters) or an
	 * existing one, with the parameters applied as {@code safe_attributes=} would.
	 */
	public Form form(UserAccount user, Long issueId, Map<String, Object> params) {
		IssueSettings st = IssueSettings.of(settingsRepository);
		AccessControl access = AccessControl.forUser(db, user);
		Edit e = new Edit(user, access, st);
		Map<String, Object> attrs = new LinkedHashMap<>(params);
		Object copyFrom = attrs.remove("copy_from");
		if (issueId == null && copyFrom != null && String.valueOf(copyFrom).matches("\\d{1,18}")) {
			e = buildCopy(user, Long.parseLong(String.valueOf(copyFrom)), attrs, Map.of()).e();
			attrs.remove("project_id");
		} else if (issueId == null) {
			e.r = new IssueRecord();
			e.r.priorityId = masters.defaultPriority().map(p -> p.id()).orElse(null);
			Long projectId = resolveProject(attrs.remove("project_id"));
			if (projectId == null || !access.allowedTo("add_issues", projectId)) {
				throw new ForbiddenException();
			}
			setProject(e, projectId);
			e.r.authorId = user.id();
			LocalDate today = QueryContext.of(db, settingsRepository, user, clock.getZone(), clock).today();
			if (st.startDateToday()) {
				e.r.startDate = today;
			}
			if (st.dueDateOffset() != null) {
				e.r.dueDate = today.plusDays(st.dueDateOffset());
			}
		} else {
			IssueRecord found = IssueRecord.load(db, issueId).orElseThrow(() -> new NotFoundException("issue " + issueId));
			if (!visible(db, access, issueId)) {
				throw new ForbiddenException();
			}
			e.before = found;
			e.r = found.copy();
			if (!attributesEditable(e) && !notesAddable(e)) {
				throw new ForbiddenException();
			}
			loadCustomValues(e);
			e.cfBefore = snapshot(e.cf);
			e.journal = true;
			e.journalUserId = user.id();
		}
		if ("me".equals(attrs.get("assigned_to_id"))) {
			attrs.put("assigned_to_id", String.valueOf(user.id()));
		}
		safeAttributes(e, attrs);
		if (e.r.trackerId == null) {
			List<Tracker> allowed = allowedTargetTrackers(e);
			if (allowed.isEmpty()) {
				throw new ForbiddenException();
			}
			setTracker(e, allowed.get(0).id());
		}
		IssueRecord r = e.r;
		Map<String, Object> values = new LinkedHashMap<>();
		values.put("project_id", r.projectId);
		values.put("tracker_id", r.trackerId);
		values.put("status_id", r.statusId);
		values.put("priority_id", r.priorityId);
		values.put("subject", r.subject);
		values.put("description", r.description);
		values.put("assigned_to_id", r.assignedToId);
		values.put("category_id", r.categoryId);
		values.put("fixed_version_id", r.fixedVersionId);
		values.put("parent_issue_id", e.parentAssigned ? e.parentIssueId : r.parentId);
		values.put("start_date", r.startDate);
		values.put("due_date", r.dueDate);
		values.put("done_ratio", r.doneRatio);
		values.put("estimated_hours", r.estimatedHours);
		values.put("is_private", r.isPrivate);

		Set<String> safe = safeNames(e);
		safe.removeAll(disabledCoreFields(e));
		Set<String> required = new LinkedHashSet<>(List.of("subject", "tracker_id", "status_id", "priority_id"));
		rules(e, user.id()).forEach((k, v) -> {
			if (Workflow.REQUIRED.equals(v)) {
				required.add(k);
			}
		});
		List<Option> trackers = allowedTargetTrackers(e).stream().map(t -> new Option(String.valueOf(t.id()), t.name())).toList();
		List<Option> statuses = newStatusesAllowed(e).stream().map(s -> new Option(String.valueOf(s.id()), s.name())).toList();
		if (statuses.isEmpty() && r.statusId != null) {
			IssueStatus s = status(r.statusId);
			statuses = s == null ? List.of() : List.of(new Option(String.valueOf(s.id()), s.name()));
		}
		List<Option> priorities = masters.priorities().stream().filter(p -> p.active() || Objects.equals(p.id(), r.priorityId))
				.map(p -> new Option(String.valueOf(p.id()), p.name())).toList();
		List<Option> assignees = principals(assignableUsers(e));
		List<Option> categories = masters.categories(r.projectId).stream().map(c -> new Option(String.valueOf(c.id()), c.name())).toList();
		Set<Long> versionIds = assignableVersions(e);
		List<Option> versions = masters.sharedVersions(r.projectId).stream().filter(v -> versionIds.contains(v.id()))
				.map(v -> new Option(String.valueOf(v.id()), v.name())).toList();
		currentProjectId = r.projectId;
		List<FieldDef> fields = new ArrayList<>();
		for (CustomField f : editableCustomFields(e, user.id())) {
			Cf cf = e.cf.get(f.id());
			fields.add(new FieldDef(f.id(), f.name(), f.fieldFormat(), f.multiple(),
					f.isRequired() || Workflow.REQUIRED.equals(rules(e, user.id()).get(String.valueOf(f.id()))),
					"text".equals(f.fieldFormat()) && "1".equals(String.valueOf(f.formatStore().get("full_width_layout"))),
					f.description(), cfOptions(cf), cf == null ? null : cf.value));
		}
		List<Option> watchers = List.of();
		if (e.isNew() && safe.contains("watcher_user_ids")) {
			watchers = principals(new LinkedHashSet<>(db.queryList(PreparedSql.of("select distinct u.id from users u join members m"
					+ " on m.user_id = u.id where m.project_id = ? and u.status = ? and u.type in (?, ?)", r.projectId, 1, "User", "Group"),
					x -> x.getLong(1))));
		}
		// allowed_target_projects (T-209: moving an issue, the project of a copy), in tree order
		Set<Long> targets = allowedTargetProjects(e);
		List<Option> projects = db.queryList(PreparedSql.of("select id, name from projects order by lft"),
				x -> new Option(String.valueOf(x.getLong(1)), x.getString(2))).stream().filter(o -> targets.contains(Long.parseLong(o.id())))
				.toList();
		return new Form(r.id, r.lockVersion, r.projectId, values, safe, required, trackers, statuses, priorities, assignees, categories,
				versions, fields, safe.contains("notes"), safe.contains("private_notes"), watchers, projects);
	}

	/** Names of users and groups, users first, sorted by name ({@code principals_options_for_select}). */
	private List<Option> principals(Set<Long> ids) {
		if (ids.isEmpty()) {
			return List.of();
		}
		UserNames names = UserNames.of(db);
		Set<String> groupIds = new HashSet<>();
		return db.queryList(SqlFragment.in("id", new ArrayList<>(ids)).toSql("select id, type, firstname, lastname, login from users where")
				.append("order by id"), x -> {
					String id = String.valueOf(x.getLong("id"));
					if (!"User".equals(x.getString("type"))) {
						groupIds.add(id);
					}
					return new Option(id, names.principal(x.getString("type"), x.getString("firstname"), x.getString("lastname"),
							x.getString("login")));
				}).stream().sorted(UserNames.byName((Option o) -> groupIds.contains(o.id()), Option::name)).toList();
	}

	/** The users to choose from in a user field ({@code User.sorted}). */
	private List<Option> users(Set<String> ids) {
		if (ids.isEmpty()) {
			return List.of();
		}
		UserNames names = UserNames.of(db);
		return db.queryList(SqlFragment.in("id", ids.stream().map(Long::valueOf).toList()).toSql(
				"select id, firstname, lastname, login from users where").append("order by " + String.join(", ", names.orderIgnoreCase("users"))),
				x -> new Option(String.valueOf(x.getLong("id")), names.name(x.getString("firstname"), x.getString("lastname"), x.getString("login"))));
	}

	private List<Option> cfOptions(Cf cf) {
		if (cf == null) {
			return List.of();
		}
		CustomField f = cf.field;
		String format = f.fieldFormat() == null ? "string" : f.fieldFormat();
		return switch (format) {
		case "list" -> f.possibleValues().stream().map(v -> new Option(v, v)).toList();
		case "bool" -> List.of(new Option("1", "1"), new Option("0", "0"));
		case "enumeration" -> db.queryList(PreparedSql.of("select id, name from custom_field_enumerations where custom_field_id = ?"
				+ " and active = ? order by position", f.id(), true), x -> new Option(String.valueOf(x.getLong(1)), x.getString(2)));
		case "user", "version" -> {
			Set<String> ids = recordOptions(cf, format, null);
			if (format.equals("user")) {
				yield users(ids);
			}
			yield masters.sharedVersions(currentProjectId).stream().filter(v -> ids.contains(String.valueOf(v.id())))
					.map(v -> new Option(String.valueOf(v.id()), v.name())).toList();
		}
		default -> List.of();
		};
	}

	/** Updates an issue ({@code PUT /issues/{id}}): changes and / or notes. */
	public Saved update(long id, UserAccount user, Map<String, Object> params) {
		IssueSettings st = IssueSettings.of(settingsRepository);
		AccessControl access = AccessControl.forUser(db, user);
		IssueRecord found = IssueRecord.load(db, id).orElseThrow(() -> new NotFoundException("issue " + id));
		if (!visible(db, access, id)) {
			throw new ForbiddenException();
		}
		Edit e = new Edit(user, access, st);
		e.before = found;
		e.r = found.copy();
		if (!attributesEditable(e) && !notesAddable(e)) {
			throw new ForbiddenException();
		}
		loadCustomValues(e);
		// init_journal: the journal starts with the current values
		e.journal = true;
		e.journalUserId = user.id();
		e.cfBefore = snapshot(e.cf);
		Map<String, Object> attrs = new LinkedHashMap<>(params);
		if ("me".equals(attrs.get("assigned_to_id"))) {
			attrs.put("assigned_to_id", String.valueOf(user.id()));
		}
		takeUploads(e, attrs); // attachments_addable?: may edit or add notes (checked above)
		safeAttributes(e, attrs);
		if (e.lockVersionParam != null && e.lockVersionParam != found.lockVersion) {
			throw new ConflictException("error.issue.stale");
		}
		return save(e);
	}

	/**
	 * {@code Issue.update_versions_from_sharing_change} (T-204): after a version's sharing was
	 * narrowed, the issues of other projects that no longer share it lose it, each saved with a
	 * journal by {@code user} (Redmine's {@code User.current}). An issue that does not validate is
	 * left as it is ({@code issue.save} returning false).
	 */
	public void unassignUnsharedVersion(UserAccount user, long versionId) {
		updateVersions(user, SqlFragment.of("i.fixed_version_id = ?", versionId));
	}

	/**
	 * {@code Issue.update_versions(conditions)} (T-208, also after a project moved in the tree):
	 * the issues of the condition ({@code i} issues, {@code v} their versions) whose target version
	 * of another project is no longer shared with theirs lose it, saved with a journal.
	 */
	public void updateVersions(UserAccount user, SqlFragment condition) {
		IssueSettings st = IssueSettings.of(settingsRepository);
		AccessControl access = user == null ? AccessControl.anonymous(db) : AccessControl.forUser(db, user);
		List<Long> ids = db.queryList(condition.toSql("select i.id from issues i join projects p on p.id = i.project_id"
				+ " join versions v on v.id = i.fixed_version_id where i.project_id <> v.project_id and v.sharing <> 'system' and")
				.append("order by i.id"), r -> r.getLong(1));
		for (long id : ids) {
			IssueRecord found = IssueRecord.load(db, id).orElse(null);
			if (found == null || found.fixedVersionId == null || found.projectId == null) {
				continue;
			}
			long versionId = found.fixedVersionId;
			if (masters.sharedVersions(found.projectId).stream().anyMatch(v -> v.id() == versionId)) {
				continue;
			}
			Edit e = new Edit(user, access, st);
			e.before = found;
			e.r = found.copy();
			loadCustomValues(e);
			e.journal = true;
			e.journalUserId = user == null ? 0 : user.id();
			e.cfBefore = snapshot(e.cf);
			e.r.fixedVersionId = null;
			try {
				save(e);
			} catch (ValidationException ex) {
				LOG.debug("issue {} keeps version {}: {}", id, versionId, ex.fieldErrors());
			}
		}
	}

	// =========================================================================================
	// permissions
	// =========================================================================================

	/** {@code user_tracker_permission?}: the permission for the issue's tracker in its project. */
	private boolean trackerPermission(Edit e, String permission) {
		if (e.r.projectId == null) {
			return false;
		}
		if (!e.access.allowedTo(permission, e.r.projectId)) {
			return false;
		}
		if (e.access.admin()) {
			return true;
		}
		long trackerId = e.r.trackerId == null ? -1 : e.r.trackerId;
		return e.access.rolesInProject(e.r.projectId).stream().filter(r -> r.allowedTo(permission))
				.anyMatch(r -> r.permissionsAllTrackers(permission) || r.hasPermission(permission)
						&& r.permissionsTrackerIds(permission).contains(trackerId));
	}

	private boolean attributesEditable(Edit e) {
		return trackerPermission(e, "edit_issues")
				|| (trackerPermission(e, "edit_own_issues") && Objects.equals(e.r.authorId, e.user.id()));
	}

	private boolean notesAddable(Edit e) {
		return trackerPermission(e, "add_issue_notes");
	}

	private boolean allowed(Edit e, String permission) {
		return e.r.projectId != null && e.access.allowedTo(permission, e.r.projectId);
	}

	/** {@code safe_attribute_names(user)}. */
	private Set<String> safeNames(Edit e) {
		Set<String> names = new LinkedHashSet<>();
		boolean editable = e.isNew() || attributesEditable(e);
		if (editable) {
			names.addAll(List.of("project_id", "tracker_id", "status_id", "category_id", "assigned_to_id", "priority_id",
					"fixed_version_id", "subject", "description", "start_date", "due_date", "done_ratio", "estimated_hours",
					"custom_field_values", "custom_fields", "lock_version"));
		}
		if (notesAddable(e)) {
			names.add("notes");
		}
		if (!e.isNew() && allowed(e, "set_notes_private")) {
			names.add("private_notes");
		}
		if (e.isNew() && allowed(e, "add_issue_watchers")) {
			names.add("watcher_user_ids");
		}
		if (allowed(e, "set_issues_private") || (Objects.equals(e.r.authorId, e.user.id()) && allowed(e, "set_own_issues_private"))) {
			names.add("is_private");
		}
		if (editable && allowed(e, "manage_subtasks")) {
			names.add("parent_issue_id");
		}
		names.removeAll(disabledCoreFields(e));
		names.removeAll(readOnly(e));
		if (e.isNew()) {
			names.add("project_id");
		}
		if (!e.r.leaf()) {
			if (e.st.datesDerived()) {
				names.removeAll(List.of("start_date", "due_date"));
			}
			if (e.st.priorityDerived()) {
				names.remove("priority_id");
			}
			if (e.st.doneRatioDerived()) {
				names.remove("done_ratio");
			}
		}
		return names;
	}

	private List<String> disabledCoreFields(Edit e) {
		return tracker(e.r.trackerId).map(Tracker::disabledCoreFields).orElse(List.of());
	}

	/** {@code workflow_rule_by_attribute(user)} for the issue's current tracker and status. */
	private Map<String, String> rules(Edit e, long userId) {
		if (e.r.trackerId == null || e.r.projectId == null) {
			return Map.of();
		}
		long key = e.r.trackerId * 1_000_003L + (e.r.statusId == null ? 0 : e.r.statusId) * 31 + userId;
		if (e.rules != null && e.rulesKey == key) {
			return e.rules;
		}
		AccessControl access = userId == e.user.id() ? e.access
				: new UserRepository(db).findById(userId).map(u -> AccessControl.forUser(db, u)).orElse(e.access);
		e.rules = workflow.rules(workflow.rolesForWorkflow(access, e.r.projectId), e.r.trackerId,
				e.r.statusId == null ? 0 : e.r.statusId);
		e.rulesKey = key;
		return e.rules;
	}

	private Set<String> readOnly(Edit e) {
		Set<String> s = new HashSet<>();
		rules(e, e.user.id()).forEach((k, v) -> {
			if (Workflow.READONLY.equals(v)) {
				s.add(k);
			}
		});
		return s;
	}

	// =========================================================================================
	// assigning attributes (Issue#safe_attributes=)
	// =========================================================================================

	@SuppressWarnings("unchecked")
	private void safeAttributes(Edit e, Map<String, Object> attrs) {
		Object p = attrs.remove("project_id");
		if (p != null && safeNames(e).contains("project_id")) {
			Long pid = resolveProject(p);
			if (pid != null && allowedTargetProjects(e).contains(pid)) {
				Long categoryWas = e.before == null ? null : e.before.categoryId;
				Long projectWas = e.r.projectId;
				setProject(e, pid);
				if (!Objects.equals(projectWas, e.r.projectId) && present(attrs.get("category_id"))
						&& String.valueOf(attrs.get("category_id")).equals(String.valueOf(categoryWas))) {
					attrs.remove("category_id");
				}
			}
		}
		Object t = attrs.remove("tracker_id");
		if (t != null && safeNames(e).contains("tracker_id")) {
			long tid = toLong(t);
			if (allowedTargetTrackers(e).stream().anyMatch(x -> x.id() == tid)) {
				setTracker(e, tid);
			}
		}
		if (e.r.projectId != null && e.r.trackerId == null) {
			List<Tracker> allowedTrackers = allowedTargetTrackers(e);
			Tracker chosen = null;
			if (present(attrs.get("parent_issue_id"))) {
				chosen = allowedTrackers.stream().filter(x -> x.coreFields().contains("parent_issue_id")).findFirst().orElse(null);
			}
			if (chosen == null && !allowedTrackers.isEmpty()) {
				chosen = allowedTrackers.get(0);
			}
			if (chosen != null) {
				setTracker(e, chosen.id());
			}
		}
		List<IssueStatus> statusesAllowed = newStatusesAllowed(e);
		Object s = attrs.remove("status_id");
		if (s != null && safeNames(e).contains("status_id")) {
			long sid = toLong(s);
			if (statusesAllowed.stream().anyMatch(x -> x.id() == sid)) {
				e.r.statusId = sid;
			}
		}
		if (e.isNew() && statusesAllowed.stream().noneMatch(x -> Objects.equals(x.id(), e.r.statusId))) {
			e.r.statusId = statusesAllowed.isEmpty() ? defaultStatus(e) : statusesAllowed.get(0).id();
		}
		if (e.isNew() && tracker(e.r.trackerId).map(Tracker::privateByDefault).orElse(false) && !attrs.containsKey("is_private")
				&& safeNames(e).contains("is_private")) {
			attrs.put("is_private", "1");
		}
		Object u = attrs.remove("assigned_to_id");
		if (u != null && safeNames(e).contains("assigned_to_id")) {
			e.r.assignedToId = toNullableLong(u);
		}
		Set<String> safe = safeNames(e);
		attrs.keySet().removeIf(k -> !safe.contains(k));
		if (attrs.isEmpty()) {
			return;
		}
		if (present(attrs.get("parent_issue_id"))) {
			Matcher m = Pattern.compile("\\A#?(\\d+)\\z").matcher(String.valueOf(attrs.get("parent_issue_id")).strip());
			if (!(m.matches() && (m.group(1).equals(String.valueOf(e.r.parentId))
					|| visible(db, e.access, Long.parseLong(m.group(1)))))) {
				e.invalidParent = String.valueOf(attrs.remove("parent_issue_id"));
				e.parentAssigned = true;
			}
		}
		if (attrs.get("custom_field_values") instanceof Map<?, ?> m && !m.isEmpty()) {
			Set<String> editable = new HashSet<>();
			editableCustomFields(e, e.user.id()).forEach(f -> editable.add(String.valueOf(f.id())));
			Map<String, Object> filtered = new LinkedHashMap<>();
			((Map<Object, Object>) m).forEach((k, v) -> {
				if (editable.contains(String.valueOf(k))) {
					filtered.put(String.valueOf(k), v);
				}
			});
			attrs.put("custom_field_values", filtered);
		}
		attrs.forEach((k, v) -> assign(e, k, v));
	}

	@SuppressWarnings("unchecked")
	private void assign(Edit e, String name, Object v) {
		switch (name) {
		case "subject" -> e.r.subject = v == null ? null : String.valueOf(v);
		case "description" -> e.r.description = v == null ? null : String.valueOf(v).replaceAll("\r\n|\n|\r", "\r\n");
		case "start_date" -> e.r.startDate = date(e, "start_date", v);
		case "due_date" -> e.r.dueDate = date(e, "due_date", v);
		case "done_ratio" -> e.r.doneRatio = present(v) ? (int) rubyToI(String.valueOf(v)) : null;
		case "estimated_hours" -> {
			e.invalidEstimated = null;
			if (!present(v)) {
				e.r.estimatedHours = null;
			} else {
				Double h = toHours(String.valueOf(v));
				if (h == null) {
					e.invalidEstimated = String.valueOf(v);
					e.r.estimatedHours = null;
				} else {
					e.r.estimatedHours = h;
				}
			}
		}
		case "category_id" -> e.r.categoryId = toNullableLong(v);
		case "priority_id" -> e.r.priorityId = toNullableLong(v);
		case "fixed_version_id" -> e.r.fixedVersionId = toNullableLong(v);
		case "is_private" -> e.r.isPrivate = toBool(v);
		case "parent_issue_id" -> {
			e.parentAssigned = true;
			String str = v == null ? "" : String.valueOf(v).strip();
			Matcher m = Pattern.compile("\\A#?(\\d+)\\z").matcher(str);
			if (m.matches() && IssueRecord.load(db, Long.parseLong(m.group(1))).isPresent()) {
				e.parentIssueId = Long.parseLong(m.group(1));
				e.invalidParent = null;
			} else if (str.isEmpty()) {
				e.parentIssueId = null;
				e.invalidParent = null;
			} else {
				e.parentIssueId = null;
				e.invalidParent = str;
			}
		}
		case "custom_field_values" -> {
			if (v instanceof Map<?, ?> m) {
				((Map<Object, Object>) m).forEach((k, x) -> {
					Cf cf = e.cf.get(toLong(k));
					if (cf != null) {
						cf.value = normalizeCf(cf.field, x);
					}
				});
				e.cfChanged = true;
			}
		}
		case "watcher_user_ids" -> {
			List<Long> ids = new ArrayList<>();
			if (v instanceof Collection<?> c) {
				c.forEach(x -> {
					if (present(x)) {
						ids.add(toLong(x));
					}
				});
			}
			e.watcherIds = List.copyOf(new LinkedHashSet<>(ids));
		}
		case "notes" -> e.notes = v == null ? null : String.valueOf(v);
		case "private_notes" -> e.privateNotes = toBool(v);
		case "lock_version" -> e.lockVersionParam = present(v) ? (int) rubyToI(String.valueOf(v)) : null;
		default -> {
			// custom_fields (API form) and others are not used by this form
		}
		}
	}

	/** {@code set_custom_field_value}: lists without blanks (or [""]), floats with "." as separator. */
	private static Object normalizeCf(CustomField f, Object v) {
		if (v instanceof Collection<?> c) {
			List<String> out = new ArrayList<>();
			for (Object x : c) {
				String s = x == null ? "" : String.valueOf(x);
				if (!s.isEmpty() && !out.contains(s)) {
					out.add(s);
				}
			}
			if (out.isEmpty()) {
				out.add("");
			}
			return out;
		}
		return v == null ? "" : String.valueOf(v);
	}

	private LocalDate date(Edit e, String field, Object v) {
		e.invalidDates.remove(field);
		if (!present(v)) {
			return null;
		}
		String s = String.valueOf(v).strip();
		Matcher m = Pattern.compile("\\A(\\d{4}-\\d{2}-\\d{2})( 00:00:00)?\\z").matcher(s);
		if (m.matches()) {
			try {
				return LocalDate.parse(m.group(1));
			} catch (DateTimeParseException ex) {
				// falls through
			}
		}
		e.invalidDates.put(field, s);
		return null;
	}

	/** Issue#project= : the default version of a new issue (if open and shared). */
	private void setProject(Edit e, long projectId) {
		setProject(e, projectId, false);
	}

	/** {@code Issue#project=(project, keep_tracker)}. */
	private void setProject(Edit e, long projectId, boolean keepTracker) {
		Long was = e.r.projectId;
		e.r.projectId = projectId;
		if (was != null && was != projectId) {
			if (!keepTracker && e.r.trackerId != null && masters.trackers(projectId).stream().noneMatch(t -> t.id() == e.r.trackerId)) {
				List<Tracker> ts = masters.trackers(projectId);
				setTracker(e, ts.isEmpty() ? null : ts.get(0).id());
			}
			if (e.r.categoryId != null) {
				String name = masters.categories(was).stream().filter(c -> c.id() == e.r.categoryId).map(c -> c.name()).findFirst()
						.orElse(null);
				e.r.categoryId = masters.categories(projectId).stream().filter(c -> c.name().equals(name)).map(c -> c.id()).findFirst()
						.orElse(null);
			}
			// a new issue (a copy) loses an assignee who may not be assigned in the new project
			if (e.isNew() && e.r.assignedToId != null && !assignableUsers(e).contains(e.r.assignedToId)) {
				e.r.assignedToId = null;
			}
			if (e.r.fixedVersionId != null && masters.sharedVersions(projectId).stream().noneMatch(v -> v.id() == e.r.fixedVersionId)) {
				e.r.fixedVersionId = null;
			}
			// the parent task is cleared when it is no longer valid (cross_project_subtasks)
			Long parentId = e.parentAssigned ? e.parentIssueId : e.r.parentId;
			if (parentId != null) {
				IssueRecord parent = e.knownParent != null && parentId.equals(e.knownParent.id) ? e.knownParent
						: IssueRecord.load(db, parentId).orElse(null);
				if (parent != null && !validParentProject(e, parent)) {
					e.parentAssigned = true;
					e.parentIssueId = null;
					e.invalidParent = null;
				}
			}
			if (!e.keepCustomValues) {
				reassignCustomFieldValues(e);
			}
		}
		if (e.isNew() && e.r.fixedVersionId == null) {
			Long dv = db.queryOne(PreparedSql.of("select default_version_id from projects where id = ?", projectId),
					r -> r.getNullableLong(1)).orElse(null);
			if (dv != null && masters.sharedVersions(projectId).stream().anyMatch(v -> v.id() == dv && "open".equals(v.status()))) {
				e.r.fixedVersionId = dv;
			}
		}
		if (was == null) {
			reassignCustomFieldValues(e);
		}
	}

	/** Issue#tracker= : the status falls back to the tracker's default. */
	private void setTracker(Edit e, Long trackerId) {
		Long was = e.r.trackerId;
		e.r.trackerId = trackerId;
		if (!Objects.equals(was, trackerId)) {
			Long wasDefault = tracker(was).map(Tracker::defaultStatusId).orElse(null);
			if (e.r.statusId != null && Objects.equals(e.r.statusId, wasDefault)) {
				e.r.statusId = null;
			} else if (e.r.statusId != null && trackerId != null && !trackerStatusIds(trackerId).contains(e.r.statusId)) {
				e.r.statusId = null;
			}
			reassignCustomFieldValues(e);
		}
		if (e.r.statusId == null) {
			e.r.statusId = defaultStatus(e);
		}
	}

	private Long defaultStatus(Edit e) {
		return tracker(e.r.trackerId).map(Tracker::defaultStatusId).orElse(null);
	}

	/** Tracker#issue_status_ids: the statuses of its transitions (empty for a new tracker). */
	private Set<Long> trackerStatusIds(long trackerId) {
		Set<Long> ids = new HashSet<>();
		db.queryList(PreparedSql.of("select distinct old_status_id, new_status_id from workflows where type = ? and tracker_id = ?"
				+ " and old_status_id <> new_status_id", "WorkflowTransition", trackerId), r -> {
					ids.add(r.getLong(1));
					ids.add(r.getLong(2));
					return null;
				});
		return ids;
	}

	private Optional<Tracker> tracker(Long id) {
		return id == null ? Optional.empty() : masters.trackers().stream().filter(t -> t.id() == id).findFirst();
	}

	/** {@code allowed_target_projects}: where the user may add issues (or the current project), with trackers. */
	private Set<Long> allowedTargetProjects(Edit e) {
		SqlFragment cond = e.access.projectCondition("add_issues");
		if (e.r.projectId != null) {
			cond = SqlFragment.of("((" + cond.sql() + ") OR projects.id = ?)", concat(cond.args(), e.r.projectId));
		}
		return new HashSet<>(db.queryList(cond.toSql("select projects.id from projects where")
				.append("and exists (select 1 from projects_trackers pt where pt.project_id = projects.id)"), r -> r.getLong(1)));
	}

	private static Object[] concat(List<Object> args, Object last) {
		List<Object> all = new ArrayList<>(args);
		all.add(last);
		return all.toArray();
	}

	/** {@code allowed_target_trackers}: the project's trackers the user may add issues with (and the current one). */
	private List<Tracker> allowedTargetTrackers(Edit e) {
		if (e.r.projectId == null) {
			return List.of();
		}
		List<Tracker> trackers = masters.trackers(e.r.projectId);
		if (e.access.admin()) {
			return trackers;
		}
		List<Role> roles = e.access.rolesInProject(e.r.projectId).stream().filter(r -> r.allowedTo("add_issues")).toList();
		if (roles.stream().anyMatch(r -> r.permissionsAllTrackers("add_issues"))) {
			return trackers;
		}
		Set<Long> ids = new HashSet<>();
		roles.forEach(r -> ids.addAll(r.permissionsTrackerIds("add_issues")));
		if (e.before != null && e.before.trackerId != null) {
			ids.add(e.before.trackerId);
		}
		return trackers.stream().filter(t -> ids.contains(t.id())).toList();
	}

	/** Issue#new_statuses_allowed_to(user). */
	private List<IssueStatus> newStatusesAllowed(Edit e) {
		if (e.r.trackerId == null || e.r.projectId == null) {
			return List.of();
		}
		Long initial = null;
		if (!e.isNew()) {
			if (!Objects.equals(e.r.trackerId, e.before.trackerId)) {
				Long wasDefault = tracker(e.before.trackerId).map(Tracker::defaultStatusId).orElse(null);
				if (Objects.equals(wasDefault, e.before.statusId)) {
					initial = defaultStatus(e);
				} else if (trackerStatusIds(e.r.trackerId).contains(e.before.statusId)) {
					initial = e.before.statusId;
				} else {
					initial = defaultStatus(e);
				}
			} else {
				initial = e.before.statusId;
			}
		}
		Long initialAssignee = e.isNew() ? null
				: !Objects.equals(e.r.assignedToId, e.before.assignedToId) ? e.before.assignedToId : e.r.assignedToId;
		if (e.isNew()) {
			initialAssignee = null; // assigned_to_id_was is nil for a new record
		}
		boolean assignee = initialAssignee != null && (initialAssignee == e.user.id() || groupIds(e.user.id()).contains(initialAssignee));
		Set<Long> ids = new LinkedHashSet<>(workflow.transitions(initial, workflow.rolesForWorkflow(e.access, e.r.projectId),
				e.r.trackerId, Objects.equals(e.r.authorId, e.user.id()), assignee));
		if (!ids.isEmpty() && initial != null) {
			ids.add(initial);
		}
		if (e.isNew() && ids.isEmpty()) {
			Long d = defaultStatus(e);
			if (d != null) {
				ids.add(d);
			}
		}
		List<IssueStatus> statuses = new ArrayList<>(Workflow.sorted(masters.statuses(), ids));
		if (!e.isNew()) {
			if (!closable(e.r)) {
				statuses.removeIf(IssueStatus::isClosed);
			}
			if (!reopenable(e.r)) {
				statuses.removeIf(x -> !x.isClosed());
			}
		}
		return statuses;
	}

	/** The statuses the user may choose (the form). */
	public List<IssueStatus> allowedStatuses(long issueId, UserAccount user) {
		IssueRecord r = IssueRecord.load(db, issueId).orElseThrow(() -> new NotFoundException("issue " + issueId));
		Edit e = new Edit(user, AccessControl.forUser(db, user), IssueSettings.of(settingsRepository));
		e.before = r;
		e.r = r.copy();
		return newStatusesAllowed(e);
	}

	private boolean closable(IssueRecord r) {
		if (r.id == null) {
			return true;
		}
		if (!r.leaf() && db.queryOne(PreparedSql.of("select count(*) from issues i join issue_statuses s on s.id = i.status_id"
				+ " where i.root_id = ? and i.lft > ? and i.rgt < ? and s.is_closed = ?", r.rootId, r.lft, r.rgt, false),
				x -> x.getLong(1)).orElse(0L) > 0) {
			return false;
		}
		return db.queryOne(PreparedSql.of("select count(*) from issue_relations ir join issues f on f.id = ir.issue_from_id"
				+ " join issue_statuses s on s.id = f.status_id where ir.issue_to_id = ? and ir.relation_type = ? and s.is_closed = ?",
				r.id, "blocks", false), x -> x.getLong(1)).orElse(0L) == 0;
	}

	private boolean reopenable(IssueRecord r) {
		if (r.id == null || r.rootId == null) {
			return true;
		}
		return db.queryOne(PreparedSql.of("select count(*) from issues i join issue_statuses s on s.id = i.status_id"
				+ " where i.root_id = ? and i.lft < ? and i.rgt > ? and s.is_closed = ?", r.rootId, r.lft, r.rgt, true),
				x -> x.getLong(1)).orElse(0L) == 0;
	}

	private List<Long> groupIds(long userId) {
		return db.queryList(PreparedSql.of("select group_id from groups_users where user_id = ?", userId), r -> r.getLong(1));
	}

	// =========================================================================================
	// custom fields
	// =========================================================================================

	private void loadCustomValues(Edit e) {
		e.stored = new ArrayList<>(db.queryList(PreparedSql.of("select id, custom_field_id, `value` from custom_values"
				+ " where customized_type = ? and customized_id = ? order by id", "Issue", e.r.id),
				r -> new StoredCv(r.getLong(1), r.getLong(2), r.getString(3))));
		e.cf = buildCustomFieldValues(e, false);
	}

	/**
	 * {@code custom_field_values}: the available fields with their stored values; a field without a
	 * row gets its default value when {@code set_custom_field_default?} (new issue, or project /
	 * tracker changed), else nil.
	 */
	private Map<Long, Cf> buildCustomFieldValues(Edit e, boolean useDefault) {
		Map<Long, Cf> out = new LinkedHashMap<>();
		if (e.r.projectId == null || e.r.trackerId == null) {
			return out;
		}
		for (CustomField f : masters.availableCustomFields(e.r.projectId, e.r.trackerId)) {
			List<String> rows = e.stored.stream().filter(s -> s.fieldId() == f.id()).map(StoredCv::value).toList();
			if (f.multiple()) {
				List<String> values = new ArrayList<>(rows);
				Cf cf = new Cf(f, values);
				if (values.isEmpty()) {
					values.add(useDefault ? f.defaultValue() : null);
					cf.built = true;
					cf.builtValue = values.get(0);
				}
				out.put(f.id(), cf);
			} else {
				Cf cf = new Cf(f, rows.isEmpty() ? (useDefault ? f.defaultValue() : null) : rows.get(0));
				if (rows.isEmpty()) {
					cf.built = true;
					cf.builtValue = (String) cf.value;
				}
				out.put(f.id(), cf);
			}
		}
		return out;
	}

	/** reassign_custom_field_values: keeps the values of the fields that stay available. */
	private void reassignCustomFieldValues(Edit e) {
		Map<Long, Object> keep = new LinkedHashMap<>();
		e.cf.forEach((id, cf) -> keep.put(id, cf.value));
		boolean useDefault = e.isNew() || (e.before != null && (!Objects.equals(e.before.projectId, e.r.projectId)
				|| !Objects.equals(e.before.trackerId, e.r.trackerId)));
		e.cf = buildCustomFieldValues(e, useDefault);
		keep.forEach((id, v) -> {
			Cf cf = e.cf.get(id);
			if (cf != null) {
				cf.value = normalizeCf(cf.field, v);
			}
		});
	}

	private static Map<Long, Object> snapshot(Map<Long, Cf> cf) {
		Map<Long, Object> s = new LinkedHashMap<>();
		cf.forEach((id, c) -> s.put(id, c.value instanceof List<?> l ? new ArrayList<>(l) : c.value));
		return s;
	}

	/** editable_custom_field_values(user): visible to the user and not read-only by the workflow. */
	private List<CustomField> editableCustomFields(Edit e, long userId) {
		Set<String> readOnly = new HashSet<>();
		rules(e, userId).forEach((k, v) -> {
			if (Workflow.READONLY.equals(v)) {
				readOnly.add(k);
			}
		});
		AccessControl access = userId == e.user.id() ? e.access
				: new UserRepository(db).findById(userId).map(u -> AccessControl.forUser(db, u)).orElse(e.access);
		List<CustomField> out = new ArrayList<>();
		for (Cf cf : e.cf.values()) {
			if (masters.visibleBy(cf.field, e.r.projectId, access) && !readOnly.contains(String.valueOf(cf.field.id()))) {
				out.add(cf.field);
			}
		}
		return out;
	}

	/** CustomField#validate_custom_value, with the formats' rules. Returns a message key or null. */
	private String validateCf(Cf cf, Object valueWas) {
		CustomField f = cf.field;
		List<String> values = new ArrayList<>();
		if (cf.value instanceof List<?> l) {
			l.forEach(x -> {
				if (x != null && !String.valueOf(x).isEmpty()) {
					values.add(String.valueOf(x));
				}
			});
		} else if (cf.value != null && !String.valueOf(cf.value).isEmpty()) {
			values.add(String.valueOf(cf.value));
		}
		String format = f.fieldFormat() == null ? "string" : f.fieldFormat();
		String err = null;
		switch (format) {
		case "list" -> {
			List<String> was = valueWas instanceof List<?> l ? l.stream().map(String::valueOf).toList()
					: valueWas == null ? List.of() : List.of(String.valueOf(valueWas));
			if (values.stream().anyMatch(v -> !was.contains(v) && !f.possibleValues().contains(v))) {
				err = "error.inclusion";
			}
		}
		case "bool" -> {
			if (values.stream().anyMatch(v -> !v.equals("1") && !v.equals("0"))) {
				err = "error.inclusion";
			}
		}
		case "enumeration", "user", "version" -> {
			Set<String> options = recordOptions(cf, format, valueWas);
			if (values.stream().anyMatch(v -> !options.contains(v))) {
				err = "error.inclusion";
			}
		}
		default -> {
			for (String v : values) {
				err = validateSingle(f, format, v);
				if (err != null) {
					break;
				}
			}
		}
		}
		if (err != null) {
			return err;
		}
		if (cf.value instanceof List<?> l) {
			if (!f.multiple()) {
				return "error.invalid";
			}
			if (f.isRequired() && l.stream().noneMatch(x -> x != null && !String.valueOf(x).isBlank())) {
				return "error.blank";
			}
		} else if (f.isRequired() && (cf.value == null || String.valueOf(cf.value).isBlank())) {
			return "error.blank";
		}
		return null;
	}

	private static String validateSingle(CustomField f, String format, String v) {
		if (!format.equals("date") && !format.equals("attachment")) {
			// Unbounded (string, text, link, int, float, progressbar): regexp and lengths
			if (f.regexp() != null && !f.regexp().isBlank()) {
				try {
					if (!Pattern.compile(f.regexp()).matcher(v).find()) {
						return "error.invalid";
					}
				} catch (RuntimeException ex) {
					return "error.invalid";
				}
			}
			if (f.minLength() != null && v.length() < f.minLength()) {
				return "error.tooShort";
			}
			if (f.maxLength() != null && f.maxLength() > 0 && v.length() > f.maxLength()) {
				return "error.tooLong";
			}
		}
		switch (format) {
		case "int":
			return v.strip().matches("[+-]?\\d+") ? null : "error.notANumber";
		case "float":
			return v.strip().matches("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?") ? null : "error.invalid";
		case "progressbar":
			if (!v.strip().matches("\\d*")) {
				return "error.notANumber";
			}
			long n = rubyToI(v);
			return n >= 0 && n <= 100 ? null : "error.invalid";
		case "date":
			try {
				LocalDate.parse(v);
				return v.matches("\\d{4}-\\d{2}-\\d{2}") ? null : "error.notADate";
			} catch (DateTimeParseException ex) {
				return "error.notADate";
			}
		default:
			return null;
		}
	}

	/** RecordList#possible_custom_value_options: active enumerations, project users, shared versions; plus the previous values. */
	private Set<String> recordOptions(Cf cf, String format, Object valueWas) {
		Set<String> ids = new HashSet<>();
		CustomField f = cf.field;
		switch (format) {
		case "enumeration" -> ids.addAll(db.queryList(PreparedSql.of("select id from custom_field_enumerations where custom_field_id = ?"
				+ " and active = ?", f.id(), true), r -> String.valueOf(r.getLong(1))));
		case "user" -> {
			List<String> roles = stringList(f.formatStore().get("user_role"));
			String extra = roles.isEmpty() ? "" : " and m.id in (select mr.member_id from member_roles mr where mr.role_id in ("
					+ String.join(",", roles.stream().map(x -> String.valueOf(rubyToI(x))).toList()) + "))";
			ids.addAll(db.queryList(PreparedSql.of("select distinct u.id from users u join members m on m.user_id = u.id"
					+ " where m.project_id = ? and u.type in (?, ?) and u.status = ?" + extra, currentProject(cf), "User", "AnonymousUser", 1),
					r -> String.valueOf(r.getLong(1))));
		}
		case "version" -> {
			List<String> statuses = stringList(f.formatStore().get("version_status"));
			for (Version v : masters.sharedVersions(currentProject(cf))) {
				if (statuses.isEmpty() || statuses.contains(v.status())) {
					ids.add(String.valueOf(v.id()));
				}
			}
		}
		default -> {
		}
		}
		if (valueWas instanceof List<?> l) {
			l.forEach(x -> {
				if (x != null) {
					ids.add(String.valueOf(x));
				}
			});
		} else if (valueWas != null) {
			ids.add(String.valueOf(valueWas));
		}
		return ids;
	}

	private long currentProjectId;

	private long currentProject(Cf cf) {
		return currentProjectId;
	}

	private static List<String> stringList(Object v) {
		List<String> out = new ArrayList<>();
		if (v instanceof Collection<?> c) {
			c.forEach(x -> {
				if (x != null && !String.valueOf(x).isBlank()) {
					out.add(String.valueOf(x));
				}
			});
		}
		return out;
	}

	// =========================================================================================
	// validation
	// =========================================================================================

	private void beforeValidation(Edit e) {
		if (e.isNew()) {
			defaultAssign(e);
			if (e.cfChanged) {
				Set<Long> editable = new HashSet<>();
				editableCustomFields(e, e.r.authorId).forEach(f -> editable.add(f.id()));
				e.cf.values().forEach(cf -> {
					if (!editable.contains(cf.field.id())) {
						cf.value = cf.field.defaultValue();
					}
				});
			}
		}
		// clear_disabled_fields
		for (String f : disabledCoreFields(e)) {
			switch (f) {
			case "assigned_to_id" -> e.r.assignedToId = null;
			case "category_id" -> e.r.categoryId = null;
			case "fixed_version_id" -> e.r.fixedVersionId = null;
			case "parent_issue_id" -> {
				e.parentAssigned = true;
				e.parentIssueId = null;
				e.invalidParent = null;
			}
			case "start_date" -> e.r.startDate = null;
			case "due_date" -> e.r.dueDate = null;
			case "estimated_hours" -> e.r.estimatedHours = null;
			case "done_ratio" -> e.r.doneRatio = null;
			case "description" -> e.r.description = null;
			case "priority_id" -> e.r.priorityId = null;
			default -> {
			}
			}
		}
		if (e.r.trackerId != null) {
			if (e.r.priorityId == null) {
				e.r.priorityId = masters.defaultPriority().map(p -> p.id())
						.orElse(masters.priorities().stream().filter(p -> p.active()).map(p -> p.id()).findFirst().orElse(null));
			}
			if (e.r.doneRatio == null) {
				e.r.doneRatio = 0;
			}
		}
	}

	/** Issue#default_assign: the category's assignee, else the project's default assignee (when assignable). */
	private void defaultAssign(Edit e) {
		if (e.r.assignedToId != null) {
			return;
		}
		Long categoryAssignee = e.r.categoryId == null ? null
				: masters.categories(e.r.projectId).stream().filter(c -> c.id() == e.r.categoryId).map(c -> c.assignedToId())
						.filter(Objects::nonNull).findFirst().orElse(null);
		Set<Long> assignable = assignableUsers(e);
		if (categoryAssignee != null && assignable.contains(categoryAssignee)) {
			e.r.assignedToId = categoryAssignee;
			return;
		}
		Long projectDefault = db.queryOne(PreparedSql.of("select default_assigned_to_id from projects where id = ?", e.r.projectId),
				r -> r.getNullableLong(1)).orElse(null);
		if (projectDefault != null && assignable.contains(projectDefault)) {
			e.r.assignedToId = projectDefault;
		}
	}

	/** Issue#assignable_users: active members with an assignable role that sees the tracker, the author, the previous assignee. */
	private Set<Long> assignableUsers(Edit e) {
		Set<Long> ids = new LinkedHashSet<>();
		if (e.r.projectId == null) {
			return ids;
		}
		List<String> types = e.st.groupAssignment() ? List.of("User", "Group") : List.of("User");
		List<Long> roleIds = new ArrayList<>();
		if (e.r.trackerId != null) {
			for (Role role : new org.tamacat.tickets.permission.RoleRepository(db).findAll().values()) {
				if (role.permissionsAllTrackers("view_issues") || role.hasPermission("view_issues")
						&& role.permissionsTrackerIds("view_issues").contains(e.r.trackerId)) {
					roleIds.add(role.id());
				}
			}
		}
		SqlFragment where = SqlFragment.join("AND", List.of(
				SqlFragment.of("u.status = ? AND m.project_id = ? AND r.assignable = ?", 1, e.r.projectId, true),
				(types.size() == 2 ? SqlFragment.of("u.type IN (?, ?)", "User", "Group") : SqlFragment.of("u.type = ?", "User")),
				e.r.trackerId == null ? SqlFragment.of("1=1") : SqlFragment.in("r.id", roleIds.isEmpty() ? List.of(-1L) : roleIds)));
		ids.addAll(db.queryList(where.toSql("select distinct u.id from users u join members m on m.user_id = u.id"
				+ " join member_roles mr on mr.member_id = m.id join roles r on r.id = mr.role_id where"), r -> r.getLong(1)));
		if (e.r.authorId != null && db.queryOne(PreparedSql.of("select status from users where id = ? and type = ?", e.r.authorId, "User"),
				r -> r.getInt(1)).orElse(0) == 1) {
			ids.add(e.r.authorId);
		}
		Long was = e.before == null ? null : e.before.assignedToId;
		if (was != null && db.queryOne(PreparedSql.of("select id from users where id = ?", was), r -> r.getLong(1)).isPresent()) {
			ids.add(was);
		}
		return ids;
	}

	private void validate(Edit e) {
		ValidationException.Collector c = e.errors;
		IssueRecord r = e.r;
		boolean isNew = e.isNew();
		if (r.subject == null || r.subject.isBlank()) {
			c.add("subject", "error.blank");
		} else if (r.subject.codePointCount(0, r.subject.length()) > 255) {
			c.add("subject", "error.tooLong");
		}
		if (r.projectId == null) {
			c.add("project_id", "error.blank");
		}
		if (r.trackerId == null) {
			c.add("tracker_id", "error.blank");
		}
		if ((isNew || !Objects.equals(r.priorityId, e.before.priorityId)) && (r.priorityId == null
				|| masters.priorities().stream().noneMatch(p -> p.id() == r.priorityId))) {
			c.add("priority_id", "error.blank");
		}
		if ((isNew || !Objects.equals(r.statusId, e.before.statusId)) && (r.statusId == null || status(r.statusId) == null)) {
			c.add("status_id", "error.blank");
		}
		if (r.doneRatio == null || r.doneRatio < 0 || r.doneRatio > 100) {
			c.add("done_ratio", "error.inclusion");
		}
		if (e.invalidEstimated != null || (r.estimatedHours != null && r.estimatedHours < 0)) {
			c.add("estimated_hours", "error.invalid");
		}
		e.invalidDates.keySet().forEach(f -> c.add(f, "error.notADate"));
		// validate_issue
		boolean datesChanged = isNew || !Objects.equals(r.startDate, e.before.startDate) || !Objects.equals(r.dueDate, e.before.dueDate);
		if (r.dueDate != null && r.startDate != null && datesChanged && r.dueDate.isBefore(r.startDate)) {
			c.add("due_date", "error.greaterThanStartDate");
		}
		if (r.startDate != null && (isNew || !Objects.equals(r.startDate, e.before.startDate))) {
			LocalDate soonest = soonestStart(db, e, r);
			if (soonest != null && r.startDate.isBefore(soonest)) {
				c.add("start_date", "error.earlierThanMinimumStartDate");
			}
		}
		if (r.projectId != null && r.fixedVersionId != null) {
			Optional<Version> v = versionById(r.fixedVersionId);
			if (v.isEmpty() || !assignableVersions(e).contains(r.fixedVersionId)) {
				c.add("fixed_version_id", "error.inclusion");
			} else if (reopening(e) && "closed".equals(v.get().status())) {
				c.add("base", "error.issue.reopenOnClosedVersion");
			}
		}
		if (r.projectId != null && r.categoryId != null && masters.categories(r.projectId).stream().noneMatch(x -> x.id() == r.categoryId)) {
			c.add("category_id", "error.inclusion");
		}
		if (r.projectId != null && r.trackerId != null && (isNew || !Objects.equals(r.trackerId, e.before.trackerId))
				&& masters.trackers(r.projectId).stream().noneMatch(t -> t.id() == r.trackerId)) {
			c.add("tracker_id", "error.inclusion");
		}
		if (r.projectId != null && r.assignedToId != null && (isNew || !Objects.equals(r.assignedToId, e.before.assignedToId))
				&& !assignableUsers(e).contains(r.assignedToId)) {
			c.add("assigned_to_id", "error.invalid");
		}
		validateParent(e);
		if (e.failedUploads > 0) {
			c.add("base", "error.attachment.notSaved"); // warn_about_failed_attachments
		}
		validateRequired(e);
		// custom values (editable ones only)
		if (isNew || e.cfChanged) {
			long userId = isNew ? r.authorId : e.journalUserId;
			currentProjectId = r.projectId;
			Set<Long> editable = new HashSet<>();
			editableCustomFields(e, userId).forEach(f -> editable.add(f.id()));
			for (Cf cf : e.cf.values()) {
				if (editable.contains(cf.field.id())) {
					String err = validateCf(cf, e.cfBefore == null ? null : e.cfBefore.get(cf.field.id()));
					if (err != null) {
						c.add("custom_field_values." + cf.field.id(), err);
					}
				}
			}
		}
		c.throwIfAny();
	}

	private void validateParent(Edit e) {
		if (e.invalidParent != null && !e.invalidParent.isEmpty()) {
			e.errors.add("parent_issue_id", "error.invalid");
			return;
		}
		if (!e.parentAssigned || e.parentIssueId == null) {
			return;
		}
		IssueRecord parent = IssueRecord.load(db, e.parentIssueId).orElse(null);
		if (parent == null) {
			e.errors.add("parent_issue_id", "error.invalid");
			return;
		}
		if (!validParentProject(e, parent)) {
			e.errors.add("parent_issue_id", "error.invalid");
		} else if (!isClosed(e.r.statusId) && isClosed(parent.statusId)) {
			e.errors.add("base", "error.issue.openIssueWithClosedParent");
		} else if (!e.isNew() && !Objects.equals(parent.id, e.before.parentId)) {
			// move_possible?: not into its own subtree
			if (Objects.equals(parent.rootId, e.r.rootId) && parent.lft != null && e.r.lft != null && e.r.lft <= parent.lft
					&& parent.rgt <= e.r.rgt) {
				e.errors.add("parent_issue_id", "error.invalid");
			}
		}
	}

	private boolean validParentProject(Edit e, IssueRecord parent) {
		if (Objects.equals(parent.projectId, e.r.projectId)) {
			return true;
		}
		record P(long id, long lft, long rgt, Long parentId) {
		}
		java.util.function.Function<Long, P> load = id -> db.queryOne(PreparedSql.of("select id, lft, rgt, parent_id from projects"
				+ " where id = ?", id), x -> new P(x.getLong(1), x.getLong(2), x.getLong(3), x.getNullableLong(4))).orElseThrow();
		P pp = load.apply(parent.projectId);
		P ip = load.apply(e.r.projectId);
		return switch (e.st.crossProjectSubtasks()) {
		case "system" -> true;
		case "tree" -> rootOf(pp.lft(), pp.rgt()) == rootOf(ip.lft(), ip.rgt());
		case "hierarchy" -> (pp.lft() <= ip.lft() && ip.rgt() <= pp.rgt()) || (pp.lft() > ip.lft() && pp.rgt() < ip.rgt());
		case "descendants" -> pp.lft() <= ip.lft() && ip.rgt() <= pp.rgt();
		default -> false;
		};
	}

	private long rootOf(long lft, long rgt) {
		return db.queryOne(PreparedSql.of("select id from projects where parent_id is null and lft <= ? and rgt >= ?", lft, rgt),
				r -> r.getLong(1)).orElse(-1L);
	}

	/** validate_required_fields: for the author (new) or the journal's user. */
	private void validateRequired(Edit e) {
		long userId = e.isNew() ? e.r.authorId : e.journalUserId;
		List<String> disabled = disabledCoreFields(e);
		rules(e, userId).forEach((attr, rule) -> {
			if (!Workflow.REQUIRED.equals(rule)) {
				return;
			}
			if (attr.matches("\\d+")) {
				Cf cf = e.cf.get(Long.parseLong(attr));
				if (cf != null) {
					boolean blank = cf.value instanceof List<?> l ? l.stream().noneMatch(x -> x != null && !String.valueOf(x).isBlank())
							: cf.value == null || String.valueOf(cf.value).isBlank();
					if (blank) {
						e.errors.add("custom_field_values." + attr, "error.blank");
					}
				}
				return;
			}
			if (disabled.contains(attr)) {
				return;
			}
			Object v;
			switch (attr) {
			case "parent_issue_id" -> v = e.parentAssigned ? e.parentIssueId : e.r.parentId;
			case "tracker_id", "project_id", "subject", "description", "due_date", "category_id", "status_id", "assigned_to_id",
					"priority_id", "fixed_version_id", "author_id", "start_date", "done_ratio", "estimated_hours", "is_private" -> v = e.r
							.get(attr);
			default -> {
				return; // respond_to? false
			}
			}
			if (IssueRecord.blank(v)) {
				if (attr.equals("category_id") && masters.categories(e.r.projectId).isEmpty()) {
					return;
				}
				if (attr.equals("fixed_version_id") && assignableVersions(e).isEmpty()) {
					return;
				}
				e.errors.add(attr, "error.blank");
			}
		});
	}

	/** Issue#assignable_versions. */
	private Set<Long> assignableVersions(Edit e) {
		Set<Long> ids = new LinkedHashSet<>();
		masters.sharedVersions(e.r.projectId).stream().filter(v -> "open".equals(v.status())).forEach(v -> ids.add(v.id()));
		if (e.r.fixedVersionId != null && e.before != null && Objects.equals(e.r.fixedVersionId, e.before.fixedVersionId)) {
			if (!Objects.equals(e.r.projectId, e.before.projectId)) {
				if (masters.sharedVersions(e.r.projectId).stream().anyMatch(v -> v.id() == e.r.fixedVersionId)) {
					ids.add(e.r.fixedVersionId);
				}
			} else {
				ids.add(e.r.fixedVersionId);
			}
		}
		return ids;
	}

	private Optional<Version> versionById(long id) {
		return db.queryOne(PreparedSql.of("select id, project_id, status from versions where id = ?", id),
				r -> new Version(r.getLong(1), r.getLong(2), null, null, null, null, null, null, r.getString(3), null));
	}

	private IssueStatus status(Long id) {
		return id == null ? null : masters.statuses().stream().filter(s -> s.id() == id).findFirst().orElse(null);
	}

	private boolean isClosed(Long statusId) {
		IssueStatus s = status(statusId);
		return s != null && s.isClosed();
	}

	private boolean reopening(Edit e) {
		return !e.isNew() && !Objects.equals(e.r.statusId, e.before.statusId) && !isClosed(e.r.statusId) && isClosed(e.before.statusId);
	}

	private boolean closing(IssueRecord r, IssueRecord before) {
		if (before == null) {
			return isClosed(r.statusId);
		}
		return !Objects.equals(r.statusId, before.statusId) && isClosed(r.statusId) && !isClosed(before.statusId);
	}

	/** Issue#soonest_start: the precedes relations and, with derived dates, the parent's soonest start. */
	private LocalDate soonestStart(SqlOperations q, Edit e, IssueRecord r) {
		DateCalc calc = new DateCalc(e.st.nonWorkingDays());
		LocalDate max = null;
		if (r.id != null) {
			for (Object[] rel : q.queryList(PreparedSql.of("select f.start_date, f.due_date, ir.delay from issue_relations ir"
					+ " join issues f on f.id = ir.issue_from_id where ir.issue_to_id = ? and ir.relation_type = ?", r.id, "precedes"),
					x -> new Object[] { x.getLocalDate(1), x.getLocalDate(2), x.getNullableInt(3) })) {
				LocalDate base = rel[1] != null ? (LocalDate) rel[1] : (LocalDate) rel[0];
				if (rel[2] != null && base != null) {
					LocalDate d = calc.addWorkingDays(base, 1 + (Integer) rel[2]);
					max = max == null || d.isAfter(max) ? d : max;
				}
			}
		}
		Long parentId = e != null && e.parentAssigned && r == e.r ? e.parentIssueId : r.parentId;
		if (parentId != null && e.st.datesDerived()) {
			IssueRecord p = IssueRecord.load(q, parentId).orElse(null);
			if (p != null) {
				LocalDate d = soonestStart(q, e, p);
				if (d != null && (max == null || d.isAfter(max))) {
					max = d;
				}
			}
		}
		return max;
	}

	// =========================================================================================
	// saving
	// =========================================================================================

	private Saved save(Edit e) {
		beforeValidation(e);
		validate(e);
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		// the user's preferences row (read for the automatic watchers) is made before, in a short
		// transaction: made inside, concurrent saves could deadlock or add duplicates (T-309)
		if (e.user != null) {
			new org.tamacat.tickets.user.AccountService(db, settingsRepository, clock).ensurePreferences(e.user.id());
		}
		AfterCommit after = db.inTransaction(tx -> {
			AfterCommit a = new AfterCommit();
			saveInTx(tx, e, now, a);
			return a;
		});
		// after_commit callbacks: the parents' "subtask" journals, then the automatic watchers
		if (e.deferredParentJournals != null) {
			e.deferredParentJournals.addAll(after.parentJournals);
			after.parentJournals.clear();
		}
		for (long[] childJournal : after.parentJournals) {
			db.inTransaction(tx -> {
				addChildJournal(tx, e, childJournal[0], childJournal[1] == 0 ? null : childJournal[1],
						childJournal[2] == 0 ? null : childJournal[2], now);
				return null;
			});
		}
		if (e.isNew()) {
			db.inTransaction(tx -> {
				addAutoWatchers(tx, e);
				return null;
			});
		}
		return new Saved(e.r.id, e.r.lockVersion, after.journalId);
	}

	private static final class AfterCommit {
		final List<long[]> parentJournals = new ArrayList<>(); // child id, old parent, new parent
		Long journalId;
	}

	private void saveInTx(SqlOperations tx, Edit e, Instant now, AfterCommit after) {
		IssueRecord r = e.r;
		IssueRecord before = e.before;
		// before_save: set_parent_id, close_duplicates, done ratio from status, updated_on, closed_on
		if (e.parentAssigned) {
			r.parentId = e.parentIssueId;
		}
		if (e.st.closeDuplicates() && closing(r, before) && r.id != null) {
			closeDuplicates(tx, e, now);
		}
		if (e.st.doneRatioFromStatus()) {
			IssueStatus s = status(r.statusId);
			if (s != null && s.defaultDoneRatio() != null) {
				r.doneRatio = s.defaultDoneRatio();
			}
		}
		// attach_saved_attachments (before_save): the journal gets "File added" first
		if (before != null) {
			for (AttachmentService.Attachment a : e.uploads) {
				AttachmentService.attach(tx, a, r.id, "Issue");
				e.attachmentDetails.add(new String[] { "attachment", String.valueOf(a.id()), null, a.filename() });
			}
		}
		boolean journalNotEmpty = e.journal && e.notes != null && !e.notes.isBlank() || !e.attachmentDetails.isEmpty();
		if (before == null || r.changed(before) || journalNotEmpty) {
			r.updatedOn = now;
			if (before == null) {
				r.createdOn = now;
			}
		}
		if (closing(r, before)) {
			r.closedOn = r.updatedOn;
		}
		boolean parentChanged = before == null ? r.parentId != null : !Objects.equals(r.parentId, before.parentId);
		if (before == null) {
			if (r.parentId != null) {
				addToNestedSet(tx, r);
			}
			r.lockVersion = e.copiedLockVersion == null ? 0 : e.copiedLockVersion;
			r.id = insertIssue(tx, r);
			org.tamacat.tickets.mail.MailEvents.add(new org.tamacat.tickets.mail.MailEvents.IssueAdded(r.id)); // after_create_commit :send_notification
			if (r.parentId == null) {
				r.rootId = r.id;
				r.lft = 1;
				r.rgt = 2;
				// add_as_root: update_all with a Hash also increments the lock version (Rails optimistic locking)
				r.lockVersion = 1;
				tx.update(PreparedSql.of("update issues set root_id = ?, lft = ?, rgt = ?, lock_version = lock_version + 1 where id = ?",
						r.rootId, r.lft, r.rgt, r.id));
				r.lockVersion = (e.copiedLockVersion == null ? 0 : e.copiedLockVersion) + 1;
			}
			for (Long a : e.copiedAttachmentIds) {
				// Attachment#copy: the same file, every attribute but the id and the downloads
				tx.insertAndGetKey(PreparedSql.of("insert into attachments (container_id, container_type, filename, disk_filename, filesize,"
						+ " content_type, digest, downloads, author_id, created_on, description, disk_directory) select ?, container_type,"
						+ " filename, disk_filename, filesize, content_type, digest, 0, author_id, created_on, description, disk_directory"
						+ " from attachments where id = ?", r.id, a));
			}
			for (Long w : e.watcherIds) {
				tx.insertAndGetKey(PreparedSql.of("insert into watchers (watchable_type, watchable_id, user_id) values (?, ?, ?)", "Issue",
						r.id, w));
			}
			for (AttachmentService.Attachment a : e.uploads) {
				AttachmentService.attach(tx, a, r.id, "Issue");
			}
		} else {
			if (parentChanged) {
				handleParentChange(tx, r, before);
			}
			boolean issueChanged = r.changed(before) || !Objects.equals(r.rootId, before.rootId);
			if (issueChanged) {
				updateIssue(tx, r, before);
			}
		}
		// after_save: custom values, the project change, following issues, nested set, parent, journal
		boolean cvChanged = saveCustomValues(tx, e);
		if (before != null && !Objects.equals(r.projectId, before.projectId)) {
			afterProjectChange(tx, e, before.projectId, now, after);
		}
		if (before != null && cvChanged && !r.changed(before) && (!e.journal || cfJournalChanged(e))) {
			// force_updated_on_change: the journal has custom field details, so updated_on and the lock version change
			r.updatedOn = now;
			r.lockVersion = r.lockVersion + 1;
			tx.update(PreparedSql.of("update issues set updated_on = ?, lock_version = ? where id = ?", now, r.lockVersion, r.id));
		}
		if (before != null && (!Objects.equals(r.startDate, before.startDate) || !Objects.equals(r.dueDate, before.dueDate))) {
			rescheduleFollowing(tx, e, r, now);
		}
		if (before != null && parentChanged && before.parentId != null) {
			recalculate(tx, e, before.parentId, now);
		}
		if (r.parentId != null) {
			recalculate(tx, e, r.parentId, now);
		}
		if (e.journal && before != null) {
			after.journalId = saveJournal(tx, e, now);
		}
		if (parentChanged) {
			after.parentJournals.add(new long[] { r.id, before == null || before.parentId == null ? 0 : before.parentId,
					r.parentId == null ? 0 : r.parentId });
		}
	}

	/**
	 * {@code Issue#after_project_change}: the time entries follow the issue, its relations are
	 * deleted unless {@code cross_project_issue_relations}, and the subtasks that were in the old
	 * project move too (keeping their tracker; saved without a journal).
	 */
	private void afterProjectChange(SqlOperations tx, Edit e, Long oldProjectId, Instant now, AfterCommit after) {
		IssueRecord r = e.r;
		tx.update(PreparedSql.of("update time_entries set project_id = ? where issue_id = ?", r.projectId, r.id));
		if (!e.st.crossProjectRelations()) {
			tx.update(PreparedSql.of("delete from issue_relations where issue_from_id = ?", r.id));
			tx.update(PreparedSql.of("delete from issue_relations where issue_to_id = ?", r.id));
		}
		for (long childId : tx.queryList(PreparedSql.of("select id from issues where parent_id = ? order by lft", r.id), x -> x.getLong(1))) {
			IssueRecord child = IssueRecord.load(tx, childId).orElse(null);
			if (child == null || !Objects.equals(child.projectId, oldProjectId)) {
				continue;
			}
			Edit ce = editOf(e.user, e.access, e.st, child);
			loadCustomValues(ce);
			ce.knownParent = r;
			ce.keepCustomValues = true;
			setProject(ce, r.projectId, true);
			beforeValidation(ce);
			try {
				validate(ce);
			} catch (ValidationException ex) {
				throw ValidationException.of("base", "error.issue.moveOfChild");
			}
			saveInTx(tx, ce, now, after);
		}
	}

	private long insertIssue(SqlOperations tx, IssueRecord r) {
		return tx.insertAndGetKey(PreparedSql.of("insert into issues (tracker_id, project_id, subject, description, due_date, category_id,"
				+ " status_id, assigned_to_id, priority_id, fixed_version_id, author_id, lock_version, created_on, updated_on, start_date,"
				+ " done_ratio, estimated_hours, parent_id, root_id, lft, rgt, is_private, closed_on)"
				+ " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
				r.trackerId, r.projectId, r.subject, str(r.description), date(r.dueDate), num(r.categoryId), r.statusId,
				num(r.assignedToId), r.priorityId, num(r.fixedVersionId), r.authorId, r.lockVersion, r.createdOn, r.updatedOn,
				date(r.startDate), r.doneRatio, dbl(r.estimatedHours), num(r.parentId), num(r.rootId), integer(r.lft),
				integer(r.rgt), r.isPrivate, time(r.closedOn)));
	}

	/** An UPDATE of the whole row with the next lock version, guarded by the one read. */
	private void updateIssue(SqlOperations tx, IssueRecord r, IssueRecord before) {
		int next = before.lockVersion + 1;
		int n = tx.update(PreparedSql.of("update issues set tracker_id = ?, project_id = ?, subject = ?, description = ?, due_date = ?,"
				+ " category_id = ?, status_id = ?, assigned_to_id = ?, priority_id = ?, fixed_version_id = ?, author_id = ?,"
				+ " lock_version = ?, updated_on = ?, start_date = ?, done_ratio = ?, estimated_hours = ?, parent_id = ?, root_id = ?,"
				+ " lft = ?, rgt = ?, is_private = ?, closed_on = ? where id = ? and lock_version = ?",
				r.trackerId, r.projectId, r.subject, str(r.description), date(r.dueDate), num(r.categoryId), r.statusId,
				num(r.assignedToId), r.priorityId, num(r.fixedVersionId), r.authorId, next, time(r.updatedOn), date(r.startDate),
				r.doneRatio, dbl(r.estimatedHours), num(r.parentId), num(r.rootId), integer(r.lft), integer(r.rgt), r.isPrivate,
				time(r.closedOn), r.id, before.lockVersion));
		if (n == 0) {
			throw new ConflictException("error.issue.stale");
		}
		r.lockVersion = next;
	}

	// ---- nested set (Redmine::NestedSet::IssueNestedSet) ---------------------------------------

	private int[] nested(SqlOperations tx, long id) {
		return tx.queryOne(PreparedSql.of("select root_id, lft, rgt from issues where id = ?", id),
				x -> new int[] { x.getInt(1), x.getInt(2), x.getInt(3) }).orElseThrow();
	}

	private int targetLft(SqlOperations tx, long rootId, Long parentId, Long id) {
		PreparedSql sql = PreparedSql.of("select max(rgt) from issues where root_id = ? and parent_id " + (parentId == null ? "is null"
				: "= " + parentId), rootId);
		if (id != null) {
			sql = sql.append("and id < ?", id);
		}
		Integer maxRgt = tx.queryOne(sql, x -> x.getNullableInt(1)).orElse(null);
		if (maxRgt != null) {
			return maxRgt + 1;
		}
		if (parentId != null) {
			return nested(tx, parentId)[1] + 1;
		}
		return 1;
	}

	private void addToNestedSet(SqlOperations tx, IssueRecord r) {
		int[] p = nested(tx, r.parentId);
		r.rootId = (long) p[0];
		r.lft = targetLft(tx, r.rootId, r.parentId, null);
		r.rgt = r.lft + 1;
		tx.update(PreparedSql.of("update issues set lft = case when lft >= ? then lft + 2 else lft end,"
				+ " rgt = case when rgt >= ? then rgt + 2 else rgt end where root_id = ? and (lft >= ? or rgt >= ?)",
				r.lft, r.lft, r.rootId, r.lft, r.lft));
	}

	private void handleParentChange(SqlOperations tx, IssueRecord r, IssueRecord before) {
		int[] cur = nested(tx, r.id);
		r.rootId = (long) cur[0];
		r.lft = cur[1];
		r.rgt = cur[2];
		if (before.parentId != null) {
			// remove_from_nested_set
			int shift = r.lft - 1;
			tx.update(PreparedSql.of("update issues set root_id = ?, lft = lft - ?, rgt = rgt - ? where root_id = ? and lft >= ? and rgt <= ?",
					r.id, shift, shift, r.rootId, r.lft, r.rgt));
			int width = r.rgt - r.lft + 1;
			tx.update(PreparedSql.of("update issues set lft = case when lft >= ? then lft - ? else lft end,"
					+ " rgt = case when rgt >= ? then rgt - ? else rgt end where root_id = ?", r.lft, width, r.lft, width, r.rootId));
			r.rootId = r.id;
			r.rgt = r.rgt - r.lft + 1;
			r.lft = 1;
		}
		if (r.parentId != null) {
			// move_to_nested_set
			long previousRoot = r.rootId;
			int[] p = nested(tx, r.parentId);
			r.rootId = (long) p[0];
			int lftAfter = targetLft(tx, r.rootId, r.parentId, r.id);
			int width = r.rgt - r.lft + 1;
			tx.update(PreparedSql.of("update issues set lft = case when lft >= ? then lft + ? else lft end,"
					+ " rgt = case when rgt >= ? then rgt + ? else rgt end where root_id = ?", lftAfter, width, lftAfter, width, p[0]));
			int shift = lftAfter - r.lft;
			tx.update(PreparedSql.of("update issues set root_id = ?, lft = lft + ?, rgt = rgt + ? where root_id = ?", p[0], shift, shift,
					previousRoot));
			r.rgt = r.rgt - r.lft + lftAfter;
			r.lft = lftAfter;
		}
		int[] now = nested(tx, r.id);
		r.rootId = (long) now[0];
		r.lft = now[1];
		r.rgt = now[2];
		// the issue's own UPDATE writes these again; keep the read values in "before" so the row counts as changed
	}

	// ---- custom values (acts_as_customizable#save_custom_field_values) -----------------------

	/** Saves the values; true when a row was inserted, updated or deleted. */
	private boolean saveCustomValues(SqlOperations tx, Edit e) {
		List<StoredCv> existing = e.isNew() ? new ArrayList<>() : new ArrayList<>(e.stored);
		boolean inserted = false;
		// the CustomValues built for fields without rows are saved first (has_many autosave)
		for (Cf cf : e.cf.values()) {
			if (cf.built && existing.stream().noneMatch(x -> x.fieldId() == cf.field.id())) {
				long id = tx.insertAndGetKey(PreparedSql.of("insert into custom_values (customized_type, customized_id, custom_field_id,"
						+ " `value`) values (?, ?, ?, ?)", "Issue", e.r.id, cf.field.id(),
						cf.builtValue == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : cf.builtValue));
				existing.add(new StoredCv(id, cf.field.id(), cf.builtValue));
				inserted = true;
			}
		}
		List<Object[]> target = new ArrayList<>(); // [StoredCv or null, fieldId, value]
		Set<Long> used = new HashSet<>();
		for (Cf cf : e.cf.values()) {
			if (cf.value instanceof List<?> l) {
				for (Object v : l) {
					String s = v == null ? null : String.valueOf(v);
					StoredCv match = existing.stream().filter(x -> x.fieldId() == cf.field.id() && !used.contains(x.id())
							&& Objects.equals(x.value(), s)).findFirst().orElse(null);
					if (match != null) {
						used.add(match.id());
					}
					target.add(new Object[] { match, cf.field.id(), s });
				}
			} else {
				StoredCv match = existing.stream().filter(x -> x.fieldId() == cf.field.id()).findFirst().orElse(null);
				if (match != null) {
					used.add(match.id());
				}
				target.add(new Object[] { match, cf.field.id(), cf.value == null ? null : String.valueOf(cf.value) });
			}
		}
		boolean changed = inserted;
		for (StoredCv s : existing) {
			if (!used.contains(s.id())) {
				tx.update(PreparedSql.of("delete from custom_values where id = ?", s.id()));
				changed = true;
			}
		}
		List<StoredCv> now = new ArrayList<>();
		for (Object[] t : target) {
			StoredCv s = (StoredCv) t[0];
			String v = (String) t[2];
			if (s == null) {
				long id = tx.insertAndGetKey(PreparedSql.of("insert into custom_values (customized_type, customized_id, custom_field_id,"
						+ " `value`) values (?, ?, ?, ?)", "Issue", e.r.id, t[1], v == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : v));
				now.add(new StoredCv(id, (Long) t[1], v));
				changed = true;
			} else {
				if (!Objects.equals(s.value(), v)) {
					tx.update(PreparedSql.of("update custom_values set `value` = ? where id = ?",
							v == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : v, s.id()));
					changed = true;
				}
				now.add(new StoredCv(s.id(), s.fieldId(), v));
			}
		}
		e.stored = now;
		return changed;
	}

	// ---- journal ---------------------------------------------------------------------------

	/** The journal gets a custom field detail (a value changed, blank to blank aside). */
	private static boolean cfJournalChanged(Edit e) {
		if (e.cfBefore == null) {
			return true;
		}
		Map<Long, Object> after = new LinkedHashMap<>();
		e.cfBefore.keySet().forEach(k -> after.put(k, null));
		e.cf.forEach((k, cf) -> after.put(k, cf.value));
		for (Map.Entry<Long, Object> x : after.entrySet()) {
			Object b = e.cfBefore.get(x.getKey());
			Object a = x.getValue();
			if (Objects.equals(b, a) || (blankCf(b) && blankCf(a))) {
				continue;
			}
			if (b instanceof List<?> || a instanceof List<?>) {
				List<String> bl = asList(b);
				List<String> al = asList(a);
				if (bl.stream().anyMatch(v -> !al.contains(v) && v != null && !v.isBlank())
						|| al.stream().anyMatch(v -> !bl.contains(v) && v != null && !v.isBlank())) {
					return true;
				}
			} else {
				return true;
			}
		}
		return false;
	}

	/** Journal#save: the changes as details; nothing when no notes and no changes. Returns the journal id. */
	private Long saveJournal(SqlOperations tx, Edit e, Instant now) {
		List<String[]> details = new ArrayList<>(); // property, prop_key, old, new
		details.addAll(e.attachmentDetails);
		List<String> disabled = disabledCoreFields(e);
		for (String attr : IssueRecord.JOURNALIZED) {
			if (disabled.contains(attr)) {
				continue;
			}
			Object b = e.before.get(attr);
			Object a = e.r.get(attr);
			if (Objects.equals(b, a) || (IssueRecord.blank(b) && IssueRecord.blank(a))) {
				continue;
			}
			details.add(new String[] { "attr", attr, IssueRecord.journalValue(b), IssueRecord.journalValue(a) });
		}
		Map<Long, Object> after = new LinkedHashMap<>();
		e.cfBefore.keySet().forEach(k -> after.put(k, null));
		e.cf.forEach((k, cf) -> after.put(k, cf.value));
		after.forEach((id, a) -> {
			Object b = e.cfBefore.get(id);
			if (Objects.equals(b, a) || (blankCf(b) && blankCf(a))) {
				return;
			}
			if (b instanceof List<?> || a instanceof List<?>) {
				List<String> bl = asList(b);
				List<String> al = asList(a);
				bl.stream().filter(x -> !al.contains(x)).filter(x -> x != null && !x.isBlank()).distinct()
						.forEach(x -> details.add(new String[] { "cf", String.valueOf(id), x, null }));
				al.stream().filter(x -> !bl.contains(x)).filter(x -> x != null && !x.isBlank()).distinct()
						.forEach(x -> details.add(new String[] { "cf", String.valueOf(id), null, x }));
			} else {
				details.add(new String[] { "cf", String.valueOf(id), b == null ? null : String.valueOf(b), a == null ? null : String.valueOf(a) });
			}
		});
		String notes = e.notes;
		boolean notesPresent = notes != null && !notes.isBlank();
		if (!notesPresent && details.isEmpty()) {
			return null;
		}
		boolean privateNotes = e.privateNotes;
		Long detailsJournal = null;
		if (privateNotes) {
			if (notesPresent) {
				if (!details.isEmpty()) {
					// split: the changes in a public journal, the private notes in another
					detailsJournal = insertJournal(tx, e, null, false, now);
					insertDetails(tx, detailsJournal, details);
					details.clear();
				}
			} else {
				privateNotes = false;
			}
		}
		long journalId = insertJournal(tx, e, notes, privateNotes, now);
		insertDetails(tx, journalId, details);
		return journalId;
	}

	private long insertJournal(SqlOperations tx, Edit e, String notes, boolean privateNotes, Instant now) {
		journalAutoWatchers(tx, e.r.id, e.journalUserId, e.r.assignedToId, e.r.projectId);
		long journalId = tx.insertAndGetKey(PreparedSql.of("insert into journals (journalized_id, journalized_type, user_id, notes, created_on,"
				+ " updated_on, private_notes) values (?, ?, ?, ?, ?, ?, ?)", e.r.id, "Issue", e.journalUserId,
				notes == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : notes, now, now, privateNotes));
		org.tamacat.tickets.mail.MailEvents.add(new org.tamacat.tickets.mail.MailEvents.JournalAdded(journalId)); // after_create_commit
		return journalId;
	}

	private static void insertDetails(SqlOperations tx, long journalId, List<String[]> details) {
		for (String[] d : details) {
			tx.insertAndGetKey(PreparedSql.of("insert into journal_details (journal_id, property, prop_key, old_value, `value`)"
					+ " values (?, ?, ?, ?, ?)", journalId, d[0], d[1], d[2] == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : d[2],
					d[3] == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : d[3]));
		}
	}

	private static boolean blankCf(Object v) {
		if (v == null) {
			return true;
		}
		if (v instanceof List<?> l) {
			return l.isEmpty();
		}
		return String.valueOf(v).isBlank();
	}

	private static List<String> asList(Object v) {
		if (v instanceof List<?> l) {
			List<String> out = new ArrayList<>();
			l.forEach(x -> out.add(x == null ? null : String.valueOf(x)));
			return out;
		}
		List<String> out = new ArrayList<>();
		out.add(v == null ? null : String.valueOf(v));
		return out;
	}

	// ---- watchers ----------------------------------------------------------------------------

	/** Journal#add_watcher: the contributor and the assignee, when their preferences say so. */
	private void journalAutoWatchers(SqlOperations tx, long issueId, long userId, Long assigneeId, long projectId) {
		if (autoWatchOn(tx, userId).contains("issue_contributed_to")) {
			watchIfValid(tx, issueId, userId, projectId);
		}
		if (assigneeId != null && isUser(assigneeId) && autoWatchOn(tx, assigneeId).contains("issue_assigned_to_me")) {
			watchIfValid(tx, issueId, assigneeId, projectId);
		}
	}

	/** Issue#add_auto_watcher (after the issue is created). */
	private void addAutoWatchers(SqlOperations tx, Edit e) {
		if (e.r.authorId != null && isUser(e.r.authorId) && autoWatchOn(tx, e.r.authorId).contains("issue_created")) {
			watchIfValid(tx, e.r.id, e.r.authorId, e.r.projectId);
		}
		if (e.r.assignedToId != null && isUser(e.r.assignedToId) && autoWatchOn(tx, e.r.assignedToId).contains("issue_assigned_to_me")) {
			watchIfValid(tx, e.r.id, e.r.assignedToId, e.r.projectId);
		}
	}

	/** auto_watcher? / valid_watcher?: active, may add watchers, sees the issue, not watching yet. */
	private void watchIfValid(SqlOperations tx, long issueId, long userId, long projectId) {
		Optional<UserAccount> u = new UserRepository(db).findById(userId);
		if (u.isEmpty() || u.get().status() != 1) {
			return;
		}
		AccessControl access = AccessControl.forUser(db, u.get());
		if (!access.allowedTo("add_issue_watchers", projectId) || !visible(tx, access, issueId)) {
			return;
		}
		boolean watching = tx.queryOne(PreparedSql.of("select count(*) from watchers where watchable_type = ? and watchable_id = ?"
				+ " and (user_id = ? or user_id in (select group_id from groups_users where user_id = ?))", "Issue", issueId, userId, userId),
				x -> x.getLong(1)).orElse(0L) > 0;
		if (!watching) {
			tx.insertAndGetKey(PreparedSql.of("insert into watchers (watchable_type, watchable_id, user_id) values (?, ?, ?)", "Issue",
					issueId, userId));
		}
	}

	private boolean isUser(long id) {
		return db.queryOne(PreparedSql.of("select type from users where id = ?", id), r -> r.getString(1)).map("User"::equals)
				.orElse(false);
	}

	/**
	 * User#pref for a user without preferences: Redmine saves a new row with the defaults
	 * ({@code default_users_*} settings; the my page layout of {@code clear_unused_block_settings}).
	 * Returns its {@code auto_watch_on}.
	 */
	private List<String> createPreferences(SqlOperations tx, long userId) {
		// another user (an assignee) without preferences; the acting user's row is made before the
		// transaction (#save). The settings with the transaction's connection: holding it, a second
		// one could wait for the pool (T-309)
		SettingsRepository settingsRepository = new SettingsRepository(tx);
		List<String> autoWatch = IssueSettings.of(settingsRepository).defaultAutoWatchOn();
		Map<Object, Object> others = new LinkedHashMap<>();
		others.put(RubySymbol.of("no_self_notified"), settingsRepository.raw("default_users_no_self_notified").orElse("1"));
		others.put(RubySymbol.of("auto_watch_on"), new ArrayList<>(autoWatch));
		Map<Object, Object> layout = new LinkedHashMap<>();
		layout.put("left", new ArrayList<>(List.of("issuesassignedtome")));
		layout.put("right", new ArrayList<>(List.of("issuesreportedbyme")));
		others.put(RubySymbol.of("my_page_layout"), layout);
		others.put(RubySymbol.of("my_page_settings"), new LinkedHashMap<>());
		boolean hideMail = settingsRepository.raw("default_users_hide_mail").map(v -> v.strip().equals("1") || v.strip().equals("true"))
				.orElse(true);
		String timeZone = settingsRepository.raw("default_users_time_zone").orElse("");
		tx.insertAndGetKey(PreparedSql.of("insert into user_preferences (user_id, others, hide_mail, time_zone) values (?, ?, ?, ?)",
				userId, RubyYaml.dump(others), hideMail, timeZone));
		return autoWatch;
	}

	/** UserPreference#auto_watch_on: the stored list, or the setting's default for a user without preferences. */
	private List<String> autoWatchOn(SqlOperations tx, long userId) {
		Optional<String> others = tx.queryOne(PreparedSql.of("select others from user_preferences where user_id = ? order by id limit 1", userId),
				r -> r.getString(1) == null ? "" : r.getString(1));
		if (others.isEmpty()) {
			return createPreferences(tx, userId);
		}
		try {
			if (!others.get().isBlank() && RubyYaml.load(others.get()) instanceof Map<?, ?> m) {
				for (var en : m.entrySet()) {
					String k = en.getKey() instanceof RubySymbol s ? s.name() : String.valueOf(en.getKey());
					if (k.equals("auto_watch_on") && en.getValue() instanceof List<?> l) {
						return l.stream().map(String::valueOf).toList();
					}
				}
			}
		} catch (UnsupportedYamlException ex) {
			LOG.debug("user_preferences.others not readable: {}", ex.getMessage());
		}
		return List.of();
	}

	// ---- parents -----------------------------------------------------------------------------

	/** Issue#recalculate_attributes_for: the derived priority, dates and done ratio of a parent, then its parent. */
	private void recalculate(SqlOperations tx, Edit e, long parentId, Instant now) {
		IssueRecord p = IssueRecord.load(tx, parentId).orElse(null);
		if (p == null) {
			return;
		}
		IssueRecord before = p.copy();
		boolean leaf = p.leaf();
		if (!leaf && e.st.priorityDerived()) {
			Integer pos = tx.queryOne(PreparedSql.of("select max(e.position) from issues c join issue_statuses s on s.id = c.status_id"
					+ " join enumerations e on e.id = c.priority_id where c.parent_id = ? and s.is_closed = ?", p.id, false),
					x -> x.getNullableInt(1)).orElse(null);
			if (pos != null) {
				p.priorityId = tx.queryOne(PreparedSql.of("select id from enumerations where type = ? and position = ? order by id",
						"IssuePriority", pos), x -> x.getLong(1)).orElse(p.priorityId);
			} else {
				Long def = masters.defaultPriority().map(x -> x.id()).orElse(null);
				if (def != null) {
					p.priorityId = def;
				}
			}
		}
		if (!leaf && e.st.datesDerived()) {
			LocalDate[] d = tx.queryOne(PreparedSql.of("select min(start_date), max(due_date) from issues where parent_id = ?", p.id),
					x -> new LocalDate[] { x.getLocalDate(1), x.getLocalDate(2) }).orElseThrow();
			p.startDate = d[0];
			p.dueDate = d[1];
			if (p.startDate != null && p.dueDate != null && p.dueDate.isBefore(p.startDate)) {
				LocalDate t = p.startDate;
				p.startDate = p.dueDate;
				p.dueDate = t;
			}
		}
		if (!leaf && e.st.doneRatioDerived()) {
			IssueStatus st = status(p.statusId);
			if (!(e.st.doneRatioFromStatus() && st != null && st.defaultDoneRatio() != null)) {
				recalculateDoneRatio(tx, e, p);
			}
		}
		// p.save(validate: false)
		if (e.st.doneRatioFromStatus()) {
			IssueStatus s = status(p.statusId);
			if (s != null && s.defaultDoneRatio() != null) {
				p.doneRatio = s.defaultDoneRatio();
			}
		}
		if (p.changed(before)) {
			p.updatedOn = now;
			updateIssue(tx, p, before);
		}
		Edit pe = new Edit(e.user, e.access, e.st);
		pe.before = before;
		pe.r = p;
		pe.stored = new ArrayList<>(tx.queryList(PreparedSql.of("select id, custom_field_id, `value` from custom_values"
				+ " where customized_type = ? and customized_id = ? order by id", "Issue", p.id),
				x -> new StoredCv(x.getLong(1), x.getLong(2), x.getString(3))));
		pe.cf = buildCustomFieldValues(pe, false);
		boolean cv = saveCustomValues(tx, pe);
		if (cv && !p.changed(before)) {
			p.updatedOn = now;
			p.lockVersion = p.lockVersion + 1;
			tx.update(PreparedSql.of("update issues set updated_on = ?, lock_version = ? where id = ?", now, p.lockVersion, p.id));
		}
		if (!Objects.equals(p.startDate, before.startDate) || !Objects.equals(p.dueDate, before.dueDate)) {
			rescheduleFollowing(tx, pe, p, now);
		}
		if (p.parentId != null) {
			recalculate(tx, e, p.parentId, now);
		}
	}

	/** The done ratio of a parent: the children's ratios weighted by their total estimated hours. */
	private void recalculateDoneRatio(SqlOperations tx, Edit e, IssueRecord p) {
		List<IssueRecord> children = tx.queryList(PreparedSql.of("select " + IssueRecord.COLUMNS + " from issues where parent_id = ?"
				+ " order by id", p.id), IssueRecord::map);
		if (children.isEmpty()) {
			return;
		}
		MathContext mc = MathContext.DECIMAL128;
		List<BigDecimal> totals = new ArrayList<>();
		for (IssueRecord c : children) {
			totals.add(totalEstimatedHours(tx, e, c));
		}
		List<BigDecimal> positive = totals.stream().filter(t -> t.signum() > 0).toList();
		BigDecimal average = positive.isEmpty() ? BigDecimal.ONE
				: positive.stream().reduce(BigDecimal.ZERO, BigDecimal::add).divide(BigDecimal.valueOf(positive.size()), mc);
		BigDecimal done = BigDecimal.ZERO;
		for (int i = 0; i < children.size(); i++) {
			IssueRecord c = children.get(i);
			BigDecimal est = totals.get(i).signum() > 0 ? totals.get(i) : average;
			int ratio = isClosed(c.statusId) ? 100 : (c.doneRatio == null ? 0 : c.doneRatio);
			done = done.add(est.multiply(BigDecimal.valueOf(ratio)));
		}
		BigDecimal progress = done.divide(average.multiply(BigDecimal.valueOf(children.size())), mc);
		p.doneRatio = progress.setScale(0, RoundingMode.FLOOR).intValue();
	}

	/** total_estimated_hours.to_f: a leaf's own hours, else the sum over the visible self and descendants. */
	private BigDecimal totalEstimatedHours(SqlOperations tx, Edit e, IssueRecord c) {
		if (c.leaf()) {
			return c.estimatedHours == null ? BigDecimal.ZERO : new BigDecimal(IssueRecord.rubyFloat(c.estimatedHours));
		}
		SqlFragment where = SqlFragment.join("AND", List.of(e.access.issueVisibleCondition(),
				SqlFragment.of("issues.root_id = ? AND issues.lft >= ? AND issues.rgt <= ?", c.rootId, c.lft, c.rgt)));
		Double sum = tx.queryOne(where.toSql("select sum(issues.estimated_hours) from issues join projects on projects.id = issues.project_id"
				+ " where"), x -> {
					Object o = x.resultSet().getObject(1);
					return o == null ? null : ((Number) o).doubleValue();
				}).orElse(null);
		return sum == null ? BigDecimal.ZERO : new BigDecimal(Double.toString(sum));
	}

	/** create_parent_issue_journal: "Subtask #n added / deleted" on the old and new parent, by the current user. */
	private void addChildJournal(SqlOperations tx, Edit e, long childId, Long oldParent, Long newParent, Instant now) {
		if (oldParent != null) {
			parentJournal(tx, e, oldParent, childId, true, now);
		}
		if (newParent != null) {
			parentJournal(tx, e, newParent, childId, false, now);
		}
	}

	private void parentJournal(SqlOperations tx, Edit e, long parentId, long childId, boolean removed, Instant now) {
		if (!visible(tx, e.access, parentId)) {
			return;
		}
		IssueRecord p = IssueRecord.load(tx, parentId).orElse(null);
		if (p == null) {
			return;
		}
		IssueRecord before = p.copy();
		Edit pe = new Edit(e.user, e.access, e.st);
		pe.before = before;
		pe.r = p;
		pe.journal = true;
		pe.journalUserId = e.user.id();
		// the journal is not empty: updated_on is set; within the same second (a recalculation just saved the
		// parent) the value does not change and Rails writes nothing
		p.updatedOn = now;
		if (p.changed(before)) {
			updateIssue(tx, p, before);
		}
		pe.stored = new ArrayList<>(tx.queryList(PreparedSql.of("select id, custom_field_id, `value` from custom_values"
				+ " where customized_type = ? and customized_id = ? order by id", "Issue", p.id),
				x -> new StoredCv(x.getLong(1), x.getLong(2), x.getString(3))));
		pe.cf = buildCustomFieldValues(pe, false);
		saveCustomValues(tx, pe);
		if (p.parentId != null) {
			recalculate(tx, e, p.parentId, now);
		}
		long journalId = insertJournal(tx, pe, "", false, now);
		insertDetails(tx, journalId, List.<String[]>of(new String[] { "attr", "child_id", removed ? String.valueOf(childId) : null,
				removed ? null : String.valueOf(childId) }));
	}

	// ---- duplicates and following issues -------------------------------------------------------

	/** close_duplicates: the issues that duplicate this one get its (closed) status, with the same user and notes. */
	private void closeDuplicates(SqlOperations tx, Edit e, Instant now) {
		List<Long> dups = tx.queryList(PreparedSql.of("select issue_from_id from issue_relations where issue_to_id = ? and relation_type = ?"
				+ " order by id", e.r.id, "duplicates"), x -> x.getLong(1));
		for (long id : dups) {
			IssueRecord d = IssueRecord.load(tx, id).orElse(null);
			if (d == null || isClosed(d.statusId)) {
				continue;
			}
			Edit de = new Edit(e.user, e.access, e.st);
			de.before = d.copy();
			de.r = d;
			de.stored = new ArrayList<>(tx.queryList(PreparedSql.of("select id, custom_field_id, `value` from custom_values"
					+ " where customized_type = ? and customized_id = ? order by id", "Issue", d.id),
					x -> new StoredCv(x.getLong(1), x.getLong(2), x.getString(3))));
			de.cf = buildCustomFieldValues(de, false);
			de.cfBefore = snapshot(de.cf);
			de.journal = true;
			de.journalUserId = e.journalUserId;
			de.notes = e.notes;
			de.privateNotes = e.privateNotes;
			d.statusId = e.r.statusId;
			saveInTx(tx, de, now, new AfterCommit());
		}
	}

	/** reschedule_following_issues: the issues this one precedes move after its new dates. */
	private void rescheduleFollowing(SqlOperations tx, Edit e, IssueRecord r, Instant now) {
		DateCalc calc = new DateCalc(e.st.nonWorkingDays());
		for (Object[] rel : tx.queryList(PreparedSql.of("select issue_to_id, delay from issue_relations where issue_from_id = ?"
				+ " and relation_type = ? order by id", r.id, "precedes"), x -> new Object[] { x.getLong(1), x.getNullableInt(2) })) {
			if (rel[1] == null || (r.startDate == null && r.dueDate == null)) {
				continue;
			}
			LocalDate soonest = calc.addWorkingDays(r.dueDate != null ? r.dueDate : r.startDate, 1 + (Integer) rel[1]);
			rescheduleOn(tx, e, (Long) rel[0], soonest, now, calc);
		}
	}

	/** Issue#reschedule_on!: a leaf moves keeping its working duration; a parent with derived dates moves its leaves. */
	private Long rescheduleOn(SqlOperations tx, Edit e, long issueId, LocalDate date, Instant now, DateCalc calc) {
		IssueRecord t = IssueRecord.load(tx, issueId).orElse(null);
		if (t == null || date == null) {
			return null;
		}
		if (t.leaf() || !e.st.datesDerived()) {
			if (t.startDate == null || !t.startDate.equals(date)) {
				if (t.startDate != null && t.startDate.isAfter(date)) {
					LocalDate soonest = soonestStart(tx, e, t);
					if (soonest != null && soonest.isAfter(date)) {
						date = soonest;
					}
				}
				Edit te = new Edit(e.user, e.access, e.st);
				te.before = t.copy();
				te.r = t;
				te.stored = new ArrayList<>(tx.queryList(PreparedSql.of("select id, custom_field_id, `value` from custom_values"
						+ " where customized_type = ? and customized_id = ? order by id", "Issue", t.id),
						x -> new StoredCv(x.getLong(1), x.getLong(2), x.getString(3))));
				te.cf = buildCustomFieldValues(te, false);
				te.cfBefore = snapshot(te.cf);
				if (e.journal) {
					te.journal = true;
					te.journalUserId = e.journalUserId;
				}
				int wd = t.startDate != null && t.dueDate != null ? calc.workingDays(t.startDate, t.dueDate) : 0;
				LocalDate start = calc.nextWorkingDate(date);
				t.startDate = start;
				t.dueDate = calc.addWorkingDays(start, wd);
				AfterCommit a = new AfterCommit();
				saveInTx(tx, te, now, a);
				return a.journalId;
			}
		} else {
			for (IssueRecord leaf : tx.queryList(PreparedSql.of("select " + IssueRecord.COLUMNS + " from issues where root_id = ?"
					+ " and lft > ? and rgt < ? and rgt - lft = 1 order by lft", t.rootId, t.lft, t.rgt), IssueRecord::map)) {
				if (leaf.startDate == null || Objects.equals(t.startDate, leaf.startDate) || date.isAfter(leaf.startDate)) {
					rescheduleOn(tx, new Edit(e.user, e.access, e.st), leaf.id, date, now, calc);
				}
			}
		}
		return null;
	}

	// =========================================================================================
	// relations (T-110, IssueRelationsController and IssueRelation)
	// =========================================================================================

	/** IssueRelation::TYPES: the reverse type stored instead ({@code duplicated} is stored as {@code duplicates}). */
	private static final Map<String, String> REVERSED = Map.of("duplicated", "duplicates", "blocked", "blocks", "follows", "precedes",
			"copied_from", "copied_to");
	private static final Map<String, String> SYM = Map.of("relates", "relates", "duplicates", "duplicated", "duplicated", "duplicates",
			"blocks", "blocked", "blocked", "blocks", "precedes", "follows", "follows", "precedes", "copied_to", "copied_from",
			"copied_from", "copied_to");

	/** The outcome for one issue of {@code issue_to_id} ("12,13"): the new relation or the errors. */
	public record RelationResult(String issueTo, Long relationId, Map<String, String> errors) {
	}

	/**
	 * {@code POST /issues/{id}/relations}: one relation per id in {@code issueToIds} (comma
	 * separated, "#" allowed). The issue must be visible (403) and the user needs
	 * {@code manage_issue_relations} in its project (403).
	 */
	public List<RelationResult> addRelations(long issueId, UserAccount user, String relationType, String issueToIds, String delay) {
		IssueRecord from = IssueRecord.load(db, issueId).orElseThrow(() -> new NotFoundException("issue " + issueId));
		AccessControl access = AccessControl.forUser(db, user);
		if (!visible(db, access, issueId) || !access.allowedTo("manage_issue_relations", from.projectId)) {
			throw new ForbiddenException();
		}
		IssueSettings st = IssueSettings.of(settingsRepository);
		List<String> ids = new ArrayList<>();
		for (String s : (issueToIds == null ? "" : issueToIds).split(",")) {
			if (!s.isBlank()) {
				ids.add(s);
			}
		}
		if (ids.isEmpty()) {
			ids.add("");
		}
		List<RelationResult> results = new ArrayList<>();
		// the issue keeps one journal for the whole request (init_journal is "||=")
		long[] fromJournal = { 0 };
		for (String idParam : ids) {
			results.add(addRelation(from, access, user, st, relationType == null ? "relates" : relationType, idParam, delay, fromJournal,
					true));
		}
		return results;
	}

	/**
	 * {@code IssueImport#build_relations} (T-502): {@code IssueRelation.new(...).save!} without the
	 * controller, so no {@code manage_issue_relations} and no journals ({@code relation_added} only
	 * journals an issue that has a current journal; the following issue is rescheduled without one).
	 * The other issue must be visible. Returns the relation, or null when it does not validate.
	 */
	public Long importRelation(UserAccount user, long fromId, String relationType, long toId, String delay) {
		IssueRecord from = IssueRecord.load(db, fromId).orElse(null);
		if (from == null) {
			return null;
		}
		AccessControl access = AccessControl.forUser(db, user);
		return addRelation(from, access, user, IssueSettings.of(settingsRepository), relationType, "#" + toId, delay, new long[] { 0 }, false)
				.relationId();
	}

	/**
	 * {@code IssueImport#set_as_parent_callback} (T-502): {@code child.parent_issue_id = parent;
	 * child.save!} on an issue imported before its parent. No journal on the child (no
	 * {@code init_journal}); the parent gets its "subtask" journal. False when it does not validate.
	 */
	public boolean importParent(UserAccount user, long childId, long parentId) {
		IssueRecord found = IssueRecord.load(db, childId).orElse(null);
		if (found == null) {
			return false;
		}
		Edit e = new Edit(user, AccessControl.forUser(db, user), IssueSettings.of(settingsRepository));
		e.before = found;
		e.r = found.copy();
		loadCustomValues(e);
		e.cfBefore = snapshot(e.cf);
		e.parentAssigned = true;
		e.parentIssueId = parentId;
		try {
			save(e);
			return true;
		} catch (ValidationException | ConflictException ex) {
			LOG.debug("Parent #{} of imported issue #{} not set: {}", parentId, childId, ex.getMessage());
			return false;
		}
	}

	private RelationResult addRelation(IssueRecord from, AccessControl access, UserAccount user, IssueSettings st, String type,
			String idParam, String delayParam, long[] fromJournal, boolean journals) {
		ValidationException.Collector errors = new ValidationException.Collector();
		IssueRecord to = null;
		Matcher m = Pattern.compile("\\A#?(\\d+)\\z").matcher(idParam.strip());
		if (m.matches() && visible(db, access, Long.parseLong(m.group(1)))) {
			to = IssueRecord.load(db, Long.parseLong(m.group(1))).orElse(null);
		}
		Integer delay = null;
		if (delayParam != null && !delayParam.isBlank()) {
			if (!delayParam.strip().matches("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?")) {
				errors.add("delay", "error.notANumber");
			} else {
				double d = Double.parseDouble(delayParam.strip());
				// a delay that moves a date out of any calendar (Redmine fails later, on the date)
				if (d > MAX_DELAY || d < -MAX_DELAY) {
					errors.add("delay", "error.invalid");
				} else {
					delay = (int) d;
				}
			}
		}
		if (to == null) {
			errors.add("issue_to", "error.blank"); // validates_presence_of :issue_to
		}
		if (type.isBlank()) {
			errors.add("relation_type", "error.blank");
		} else if (!SYM.containsKey(type)) {
			errors.add("relation_type", "error.inclusion");
		}
		if (to != null) {
			long toId = to.id;
			if (db.queryOne(PreparedSql.of("select count(*) from issue_relations where issue_from_id = ? and issue_to_id = ?", from.id, toId),
					r -> r.getLong(1)).orElse(0L) > 0) {
				errors.add("issue_to_id", "error.taken");
			}
			if (from.id.equals(to.id)) {
				errors.add("issue_to_id", "error.invalid");
			}
			if (!Objects.equals(from.projectId, to.projectId) && !st.crossProjectRelations()) {
				errors.add("issue_to_id", "error.relation.notSameProject");
			}
			if (SYM.containsKey(type) && circular(type, from, to)) {
				errors.add("base", "error.relation.circular");
			}
			if (Objects.equals(from.rootId, to.rootId) && from.lft != null && to.lft != null
					&& ((to.lft < from.lft && from.rgt < to.rgt) || (from.lft < to.lft && to.rgt < from.rgt))) {
				errors.add("base", "error.relation.descendant");
			}
		}
		try {
			errors.throwIfAny();
		} catch (ValidationException e) {
			return new RelationResult(idParam, null, e.fieldErrors());
		}
		// before_save: reverse_if_needed, delay, set_issue_to_dates
		IssueRecord f = from;
		IssueRecord t = to;
		String stored = type;
		if (REVERSED.containsKey(type)) {
			f = to;
			t = from;
			stored = REVERSED.get(type);
		} else if (type.equals("relates") && from.id > to.id) {
			f = to;
			t = from;
		}
		Integer storedDelay = stored.equals("precedes") ? (delay == null ? 0 : delay) : null;
		// the unique index is on the stored order
		IssueRecord sf = f;
		IssueRecord stt = t;
		if (db.queryOne(PreparedSql.of("select count(*) from issue_relations where issue_from_id = ? and issue_to_id = ?", sf.id, stt.id),
				r -> r.getLong(1)).orElse(0L) > 0) {
			return new RelationResult(idParam, null, Map.of("base", "error.taken"));
		}
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		String storedType = stored;
		long relationId = db.inTransaction(tx -> {
			Long toJournal = null;
			if (storedType.equals("precedes") && (sf.startDate != null || sf.dueDate != null)) {
				DateCalc calc = new DateCalc(st.nonWorkingDays());
				LocalDate soonest = calc.addWorkingDays(sf.dueDate != null ? sf.dueDate : sf.startDate, 1 + storedDelay);
				Edit je = new Edit(user, access, st);
				je.journal = journals;
				je.journalUserId = user.id();
				toJournal = rescheduleOn(tx, je, stt.id, soonest, now, calc);
			}
			long id = tx.insertAndGetKey(PreparedSql.of("insert into issue_relations (issue_from_id, issue_to_id, relation_type, delay)"
					+ " values (?, ?, ?, ?)", sf.id, stt.id, storedType,
					storedDelay == null ? org.tamacat.dao.BindValue.ofNull(java.sql.Types.INTEGER) : storedDelay));
			if (!journals) {
				return id;
			}
			// relation_added: a journal on each issue ("Blocks #12 added")
			// the requested issue reuses its journal of this request; the other one has its own
			boolean fromIsIssue = sf.id.equals(from.id);
			Long sfJournal = fromIsIssue && fromJournal[0] != 0 ? Long.valueOf(fromJournal[0]) : null;
			Long sttJournal = !fromIsIssue && fromJournal[0] != 0 ? Long.valueOf(fromJournal[0]) : toJournal;
			long j1 = relationJournal(tx, user, access, st, sf, storedType, null, stt.id, sfJournal, now);
			long j2 = relationJournal(tx, user, access, st, stt, SYM.get(storedType), null, sf.id, sttJournal, now);
			fromJournal[0] = fromIsIssue ? j1 : j2;
			return id;
		});
		return new RelationResult(idParam, relationId, Map.of());
	}

	/**
	 * {@code DELETE /relations/{id}}: both issues visible and {@code manage_issue_relations} in the
	 * project of either; a journal on each issue ("... deleted").
	 */
	public void deleteRelation(long relationId, UserAccount user) {
		record Rel(long from, long to, String type) {
		}
		Rel rel = db.queryOne(PreparedSql.of("select issue_from_id, issue_to_id, relation_type from issue_relations where id = ?", relationId),
				r -> new Rel(r.getLong(1), r.getLong(2), r.getString(3))).orElseThrow(() -> new NotFoundException("relation " + relationId));
		AccessControl access = AccessControl.forUser(db, user);
		IssueRecord from = IssueRecord.load(db, rel.from()).orElse(null);
		IssueRecord to = IssueRecord.load(db, rel.to()).orElse(null);
		boolean visible = (from == null || visible(db, access, from.id)) && (to == null || visible(db, access, to.id));
		boolean manage = from == null || access.allowedTo("manage_issue_relations", from.projectId) || to == null
				|| access.allowedTo("manage_issue_relations", to.projectId);
		if (!visible || !manage) {
			throw new ForbiddenException();
		}
		IssueSettings st = IssueSettings.of(settingsRepository);
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		db.inTransaction(tx -> {
			tx.update(PreparedSql.of("delete from issue_relations where id = ?", relationId));
			if (from != null) {
				relationJournal(tx, user, access, st, from, rel.type(), rel.to(), null, null, now);
			}
			if (to != null) {
				relationJournal(tx, user, access, st, to, SYM.getOrDefault(rel.type(), rel.type()), rel.from(), null, null, now);
			}
			return null;
		});
	}

	/** journalize_relation and current_journal.save: into the issue's journal of this save, or a new one. */
	private long relationJournal(SqlOperations tx, UserAccount user, AccessControl access, IssueSettings st, IssueRecord issue, String key,
			Long oldId, Long newId, Long existingJournal, Instant now) {
		long journalId;
		if (existingJournal != null) {
			journalId = existingJournal;
		} else {
			Edit je = new Edit(user, access, st);
			IssueRecord current = IssueRecord.load(tx, issue.id).orElse(issue);
			je.before = current;
			je.r = current;
			je.journal = true;
			je.journalUserId = user.id();
			journalId = insertJournal(tx, je, "", false, now);
		}
		insertDetails(tx, journalId, List.<String[]>of(new String[] { "relation", key, oldId == null ? null : String.valueOf(oldId),
				newId == null ? null : String.valueOf(newId) }));
		return journalId;
	}

	/** circular_dependency?. */
	private boolean circular(String type, IssueRecord from, IssueRecord to) {
		return switch (type) {
		case "follows" -> wouldReschedule(from.id, to.id);
		case "precedes" -> wouldReschedule(to.id, from.id);
		case "blocked" -> blocks(from.id, to.id);
		case "blocks" -> blocks(to.id, from.id);
		case "relates" -> db.queryOne(PreparedSql.of("select count(*) from issue_relations where issue_from_id = ? and issue_to_id = ?",
				to.id, from.id), r -> r.getLong(1)).orElse(0L) > 0;
		default -> false;
		};
	}

	/** Issue#blocks?: following "blocks" relations from the issue reaches the other. */
	private boolean blocks(long issueId, long other) {
		return reaches(issueId, other, id -> db.queryList(PreparedSql.of("select issue_to_id from issue_relations where issue_from_id = ?"
				+ " and relation_type = ?", id, "blocks"), r -> r.getLong(1)));
	}

	/** Issue#would_reschedule?: precedes relations, leaves, and the precedes relations of the ancestors. */
	private boolean wouldReschedule(long issueId, long other) {
		return reaches(issueId, other, id -> {
			List<Long> next = new ArrayList<>(db.queryList(PreparedSql.of("select issue_to_id from issue_relations where issue_from_id = ?"
					+ " and relation_type = ?", id, "precedes"), r -> r.getLong(1)));
			IssueRecord i = IssueRecord.load(db, id).orElse(null);
			if (i != null && i.rootId != null && i.lft != null) {
				next.addAll(db.queryList(PreparedSql.of("select id from issues where root_id = ? and lft > ? and rgt < ? and rgt - lft = 1",
						i.rootId, i.lft, i.rgt), r -> r.getLong(1)));
				next.addAll(db.queryList(PreparedSql.of("select ir.issue_to_id from issue_relations ir join issues a on a.id = ir.issue_from_id"
						+ " where a.root_id = ? and a.lft < ? and a.rgt > ? and ir.relation_type = ?", i.rootId, i.lft, i.rgt, "precedes"),
						r -> r.getLong(1)));
			}
			return next;
		});
	}

	private static boolean reaches(long start, long other, java.util.function.Function<Long, List<Long>> next) {
		Set<Long> all = new HashSet<>(List.of(start));
		List<Long> last = List.of(start);
		while (!last.isEmpty()) {
			Set<Long> current = new LinkedHashSet<>();
			for (long i : last) {
				current.addAll(next.apply(i));
			}
			current.removeAll(last);
			current.removeAll(all);
			if (current.contains(other)) {
				return true;
			}
			last = new ArrayList<>(current);
			all.addAll(current);
		}
		return false;
	}

	// =========================================================================================
	// attachments (T-108)
	// =========================================================================================

	/**
	 * save_attachments: the {@code uploads} parameter ([{token, filename, description, content_type}]).
	 * Unknown tokens make the save fail; invalid files (extension, lengths) are left out.
	 */
	private void takeUploads(Edit e, Map<String, Object> attrs) {
		Object v = attrs.remove("uploads");
		if (attachments == null || !(v instanceof Collection<?> list)) {
			return;
		}
		for (Object x : list) {
			if (!(x instanceof Map<?, ?> m) || m.isEmpty()) {
				continue;
			}
			Object token = m.get("token");
			if (!present(token)) {
				continue;
			}
			Optional<AttachmentService.Attachment> a = attachments.findByToken(String.valueOf(token));
			if (a.isEmpty()) {
				e.failedUploads++;
				continue;
			}
			AttachmentService.Attachment p = attachments.prepared(a.get(), new AttachmentService.Upload(String.valueOf(token),
					m.get("filename") == null ? null : String.valueOf(m.get("filename")),
					m.get("description") == null ? null : String.valueOf(m.get("description")),
					m.get("content_type") == null ? null : String.valueOf(m.get("content_type"))));
			if (p != null) {
				e.uploads.add(p);
			}
		}
	}

	/**
	 * Deletes an attachment ({@code AttachmentsController#destroy}): an issue's file needs the issue to
	 * be visible and editable (attributes); the issue gets a journal "File deleted" (the issue row is
	 * not saved). A lone upload may be deleted by its author.
	 */
	public void deleteAttachment(long attachmentId, UserAccount user) {
		AttachmentService.Attachment a = attachments.find(attachmentId).orElseThrow(() -> new NotFoundException("attachment " + attachmentId));
		if (a.containerId() == null) {
			attachments.deleteUpload(attachmentId, user);
			return;
		}
		if (!"Issue".equals(a.containerType())) {
			throw new ForbiddenException();
		}
		AccessControl access = AccessControl.forUser(db, user);
		IssueRecord issue = IssueRecord.load(db, a.containerId()).orElseThrow(() -> new NotFoundException("issue"));
		Edit e = new Edit(user, access, IssueSettings.of(settingsRepository));
		e.before = issue;
		e.r = issue.copy();
		if (!visible(db, access, issue.id) || !attributesEditable(e)) {
			throw new ForbiddenException();
		}
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		db.inTransaction(tx -> {
			tx.update(PreparedSql.of("delete from attachments where id = ?", attachmentId));
			e.journal = true;
			e.journalUserId = user.id();
			long journalId = insertJournal(tx, e, "", false, now);
			insertDetails(tx, journalId, List.<String[]>of(new String[] { "attachment", String.valueOf(a.id()), a.filename(), null }));
			return null;
		});
		attachments.deleteFileIfUnused(a);
	}

	// =========================================================================================
	// bulk operations (T-206): the context menu, bulk_update and destroy
	// =========================================================================================

	/** A custom field of the context menu (single-valued, with choices). */
	public record MenuField(long id, String name, boolean required, List<Option> options) {
	}

	/** A version of the context menu: its project is named when it is another one. */
	public record MenuVersion(long id, String name, long projectId, String projectName) {
	}

	/**
	 * {@code ContextMenus::IssuesController#issues}: what the selected issues allow. A list is
	 * empty when Redmine does not show the submenu; {@code selected} has the values of a single issue.
	 */
	public record ContextMenu(List<Long> ids, Long projectId, boolean canEdit, boolean canDelete, boolean canLogTime, boolean watched,
			List<Option> statuses, List<Option> trackers, List<Option> priorities, boolean priorityDerived, List<MenuVersion> versions,
			List<Option> assignables, boolean assignableMe, List<Option> categories, List<Integer> doneRatios, boolean doneRatioDerived,
			List<MenuField> customFields, Map<String, String> selected, int descendants, double hours, boolean canCopy) {
	}

	/** {@code find_issues}: the issues of the ids (unknown ids are left out), all visible. Sorted by id. */
	private List<IssueRecord> findIssues(Collection<Long> ids, AccessControl access) {
		List<IssueRecord> issues = new ArrayList<>();
		for (long id : new java.util.TreeSet<>(ids)) {
			IssueRecord.load(db, id).ifPresent(issues::add);
		}
		if (issues.isEmpty()) {
			throw new NotFoundException("issues");
		}
		for (IssueRecord r : issues) {
			if (!visible(db, access, r.id)) {
				throw new ForbiddenException();
			}
		}
		return issues;
	}

	private Edit editOf(UserAccount user, AccessControl access, IssueSettings st, IssueRecord r) {
		Edit e = new Edit(user, access, st);
		e.before = r;
		e.r = r.copy();
		return e;
	}

	/** {@code Issue#<=>}: by root, then lft. */
	private static final java.util.Comparator<IssueRecord> NESTED_ORDER = java.util.Comparator
			.comparing((IssueRecord r) -> r.rootId == null ? 0L : r.rootId).thenComparing(r -> r.lft == null ? 0 : r.lft);

	private static <T> List<T> intersect(List<List<T>> lists) {
		if (lists.isEmpty()) {
			return List.of();
		}
		List<T> out = new ArrayList<>(new LinkedHashSet<>(lists.get(0)));
		for (List<T> l : lists.subList(1, lists.size())) {
			out.retainAll(l);
		}
		return out;
	}

	/** The context menu of the issues ({@code GET /issues/context_menu?ids[]=}). */
	public ContextMenu contextMenu(Collection<Long> ids, UserAccount user) {
		IssueSettings st = IssueSettings.of(settingsRepository);
		AccessControl access = user == null ? AccessControl.anonymous(db) : AccessControl.forUser(db, user);
		List<IssueRecord> issues = findIssues(ids, access);
		UserAccount u = user == null ? anonymousUser() : user;
		List<Edit> edits = issues.stream().map(r -> {
			Edit e = editOf(u, access, st, r);
			loadCustomValues(e);
			return e;
		}).toList();
		List<Long> projectIds = issues.stream().map(r -> r.projectId).distinct().toList();
		Long projectId = projectIds.size() == 1 ? projectIds.get(0) : null;
		boolean canEdit = edits.stream().allMatch(this::attributesEditable);
		boolean canDelete = edits.stream().allMatch(e -> trackerPermission(e, "delete_issues"));
		Edit single = edits.size() == 1 ? edits.get(0) : null;
		// @can[:copy]: copy_issues in the projects, and a project to add issues to
		boolean canCopy = edits.stream().allMatch(e -> allowed(e, "copy_issues")) && !db.queryList(edits.get(0).access.projectCondition(
				"add_issues").toSql("select projects.id from projects where").append(
						"and exists (select 1 from projects_trackers pt where pt.project_id = projects.id)"), r -> r.getLong(1)).isEmpty();
		boolean canLogTime = single != null && allowed(single, "log_time")
				&& (settingsRepository.raw("timelog_accept_closed_issues").map(v -> v.strip().equals("1")).orElse(true) || !isClosed(single.r.statusId));
		List<Option> statuses = intersect(edits.stream().map(e -> newStatusesAllowed(e).stream()
				.map(s -> new Option(String.valueOf(s.id()), s.name())).toList()).toList());
		List<Option> trackers = intersect(projectIds.stream().map(pid -> {
			Edit pe = new Edit(u, access, st);
			pe.r = new IssueRecord();
			pe.r.projectId = pid;
			return allowedTargetTrackers(pe).stream().map(t -> new Option(String.valueOf(t.id()), t.name())).toList();
		}).toList());
		Set<String> safe = new LinkedHashSet<>(safeNames(edits.get(0)));
		edits.forEach(e -> safe.retainAll(safeNames(e)));
		List<Option> priorities = new ArrayList<>();
		if (safe.contains("priority_id")) {
			List<org.tamacat.tickets.master.Masters.Enumeration> ps = new ArrayList<>(masters.priorities());
			java.util.Collections.reverse(ps);
			ps.forEach(p -> priorities.add(new Option(String.valueOf(p.id()), p.name())));
		}
		boolean priorityDerived = st.priorityDerived() && issues.stream().anyMatch(r -> !r.leaf());
		List<MenuVersion> versions = new ArrayList<>();
		if (safe.contains("fixed_version_id")) {
			List<Version> vs = intersect(projectIds.stream().map(pid -> masters.sharedVersions(pid).stream()
					.filter(v -> "open".equals(v.status())).toList()).toList());
			vs = new ArrayList<>(vs);
			vs.sort(org.tamacat.tickets.version.VersionService.ORDER);
			for (Version v : vs) {
				String pname = Objects.equals(projectId, v.projectId()) ? null
						: db.queryOne(PreparedSql.of("select name from projects where id = ?", v.projectId()), x -> x.getString(1)).orElse("");
				versions.add(new MenuVersion(v.id(), v.name(), v.projectId(), pname));
			}
		}
		List<Option> assignables = new ArrayList<>();
		boolean me = false;
		if (safe.contains("assigned_to_id")) {
			List<Long> common = intersect(edits.stream().map(e -> (List<Long>) new ArrayList<>(assignableUsers(e))).toList());
			assignables.addAll(principals(new LinkedHashSet<>(common)));
			me = user != null && common.contains(user.id());
		}
		List<Option> categories = new ArrayList<>();
		if (safe.contains("category_id") && projectId != null) {
			masters.categories(projectId).forEach(c -> categories.add(new Option(String.valueOf(c.id()), c.name())));
		}
		List<Integer> doneRatios = new ArrayList<>();
		if (safe.contains("done_ratio") && !st.doneRatioFromStatus()) {
			int step = settingsRepository.raw("issue_done_ratio_interval").map(String::strip).filter(x -> x.matches("\\d+"))
					.map(Integer::valueOf).orElse(10);
			for (int p = 0; step > 0 && p <= 100; p += step) {
				doneRatios.add(p);
			}
		}
		boolean doneRatioDerived = st.doneRatioDerived() && issues.stream().anyMatch(r -> !r.leaf());
		List<MenuField> fields = new ArrayList<>();
		if (canEdit) {
			List<List<Long>> editable = edits.stream().map(e -> editableCustomFields(e, u.id()).stream().map(CustomField::id).toList())
					.toList();
			List<Long> common = intersect(editable);
			for (Long fid : common) {
				Cf cf = edits.get(0).cf.get(fid);
				if (cf == null || cf.field.multiple() || "attachment".equals(cf.field.fieldFormat())) {
					continue;
				}
				List<Option> options = menuOptions(edits, cf);
				if (!options.isEmpty()) {
					fields.add(new MenuField(fid, cf.field.name(), cf.field.isRequired(), options));
				}
			}
		}
		Map<String, String> selected = new LinkedHashMap<>();
		if (single != null) {
			IssueRecord r = single.r;
			selected.put("status_id", str(r.statusId));
			selected.put("tracker_id", str(r.trackerId));
			selected.put("priority_id", str(r.priorityId));
			selected.put("fixed_version_id", str(r.fixedVersionId));
			selected.put("assigned_to_id", str(r.assignedToId));
			selected.put("category_id", str(r.categoryId));
			selected.put("done_ratio", r.doneRatio == null ? null : String.valueOf(r.doneRatio));
			for (MenuField f : fields) {
				Cf cf = single.cf.get(f.id());
				selected.put("cf_" + f.id(), cf == null || cf.value == null ? null : String.valueOf(cf.value));
			}
		}
		boolean watched = user != null && db.queryOne(SqlFragment.join("AND", List.of(SqlFragment.of("watchable_type = ? AND user_id = ?",
				"Issue", user.id()), SqlFragment.in("watchable_id", issues.stream().map(r -> r.id).toList())))
				.toSql("select count(*) from watchers where"), x -> x.getLong(1)).orElse(0L) > 0;
		List<Long> sortedIds = issues.stream().map(r -> r.id).sorted().toList();
		List<Long> all = selfAndDescendants(db, issues);
		int descendants = (int) all.stream().filter(id -> !sortedIds.contains(id)).count();
		return new ContextMenu(sortedIds, projectId, canEdit, canDelete, canLogTime, watched, statuses, trackers, priorities,
				priorityDerived, versions, assignables, me, categories, doneRatios, doneRatioDerived, fields, selected, descendants,
				spentHours(db, all), canCopy);
	}

	private UserAccount anonymousUser() {
		return new UserRepository(db).findById(db.queryOne(PreparedSql.of("select id from users where type = ? order by id",
				"AnonymousUser"), r -> r.getLong(1)).orElse(0L)).orElseThrow(ForbiddenException::new);
	}

	private static String str(Long v) {
		return v == null ? null : String.valueOf(v);
	}

	/** {@code possible_values_options(projects)}: the common choices of the issues' projects. */
	private List<Option> menuOptions(List<Edit> edits, Cf cf) {
		String format = cf.field.fieldFormat() == null ? "string" : cf.field.fieldFormat();
		if (format.equals("user") || format.equals("version")) {
			Map<Long, Edit> byProject = new LinkedHashMap<>();
			edits.forEach(e -> byProject.putIfAbsent(e.r.projectId, e));
			List<List<Option>> lists = new ArrayList<>();
			for (Edit e : byProject.values()) {
				currentProjectId = e.r.projectId;
				lists.add(cfOptions(new Cf(cf.field, null)));
			}
			return intersect(lists);
		}
		return switch (format) {
		case "list", "bool", "enumeration" -> cfOptions(cf);
		default -> List.of();
		};
	}

	/** {@code Issue.self_and_descendants(issues)}: the ids of the issues and their descendants. */
	private static List<Long> selfAndDescendants(SqlOperations q, List<IssueRecord> issues) {
		Set<Long> ids = new java.util.TreeSet<>();
		for (IssueRecord r : issues) {
			if (r.rootId == null || r.lft == null || r.rgt == null) {
				ids.add(r.id);
				continue;
			}
			ids.addAll(q.queryList(PreparedSql.of("select id from issues where root_id = ? and lft >= ? and rgt <= ?", r.rootId, r.lft, r.rgt),
					x -> x.getLong(1)));
		}
		return new ArrayList<>(ids);
	}

	private static double spentHours(SqlOperations q, List<Long> issueIds) {
		if (issueIds.isEmpty()) {
			return 0;
		}
		return q.queryOne(SqlFragment.in("issue_id", issueIds).toSql("select sum(hours) from time_entries where"),
				x -> {
					Object o = x.resultSet().getObject(1);
					return o == null ? 0.0 : ((Number) o).doubleValue();
				}).orElse(0.0);
	}

	/** The result of a bulk update: the saved issues and those that did not validate (with their errors). */
	public record BulkResult(List<Long> saved, Map<Long, Map<String, String>> unsaved) {
	}

	/**
	 * {@code IssuesController#bulk_update}: each issue (sorted as Redmine sorts them) gets a journal by
	 * the user with {@code notes} and the attributes ({@code parse_params_for_bulk_update}: blank values
	 * are left out, {@code none} clears). The issues are saved one by one: one that does not validate
	 * is left as it is.
	 */
	public BulkResult bulkUpdate(Collection<Long> ids, UserAccount user, Map<String, Object> params, String notes) {
		IssueSettings st = IssueSettings.of(settingsRepository);
		AccessControl access = AccessControl.forUser(db, user);
		List<IssueRecord> issues = new ArrayList<>(findIssues(ids, access));
		issues.sort(NESTED_ORDER);
		for (IssueRecord r : issues) {
			if (!attributesEditable(editOf(user, access, st, r))) {
				throw new ForbiddenException();
			}
		}
		Map<String, Object> attributes = bulkAttributes(params);
		List<Long> saved = new ArrayList<>();
		Map<Long, Map<String, String>> unsaved = new LinkedHashMap<>();
		for (IssueRecord orig : issues) {
			IssueRecord found = IssueRecord.load(db, orig.id).orElse(null);
			if (found == null) {
				unsaved.put(orig.id, Map.of("base", "error.notFound"));
				continue;
			}
			Edit e = editOf(user, access, st, found);
			loadCustomValues(e);
			e.journal = true;
			e.journalUserId = user.id();
			e.cfBefore = snapshot(e.cf);
			e.notes = notes;
			Map<String, Object> attrs = deepCopy(attributes);
			attrs.remove("notes");
			attrs.remove("private_notes");
			try {
				safeAttributes(e, attrs);
				save(e);
				saved.add(orig.id);
			} catch (ValidationException ex) {
				unsaved.put(orig.id, ex.fieldErrors());
			}
		}
		return new BulkResult(saved, unsaved);
	}

	/** {@code parse_params_for_bulk_update}. */
	@SuppressWarnings("unchecked")
	static Map<String, Object> bulkAttributes(Map<String, Object> params) {
		Map<String, Object> out = new LinkedHashMap<>();
		if (params == null) {
			return out;
		}
		params.forEach((k, v) -> {
			if (!blank(v)) {
				out.put(k, "none".equals(v) ? "" : v);
			}
		});
		if (out.get("custom_field_values") instanceof Map<?, ?> custom) {
			Map<String, Object> c = new LinkedHashMap<>();
			((Map<String, Object>) custom).forEach((k, v) -> {
				if (blank(v)) {
					return;
				}
				if (v instanceof List<?> l) {
					List<Object> list = new ArrayList<>(l);
					if (list.remove("__none__")) {
						list.add("");
					}
					c.put(k, list);
				} else {
					c.put(k, "__none__".equals(v) ? "" : v);
				}
			});
			out.put("custom_field_values", c);
		}
		return out;
	}

	/** Rails' {@code blank?}: nil, a blank string, an empty list or map. */
	private static boolean blank(Object v) {
		return v == null || v instanceof String s && s.isBlank() || v instanceof Collection<?> c && c.isEmpty()
				|| v instanceof Map<?, ?> m && m.isEmpty();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> deepCopy(Map<String, Object> m) {
		Map<String, Object> out = new LinkedHashMap<>();
		m.forEach((k, v) -> out.put(k, v instanceof Map<?, ?> x ? deepCopy((Map<String, Object>) x) : v instanceof List<?> l
				? new ArrayList<>(l) : v));
		return out;
	}

	/**
	 * {@code IssuesController#destroy}: deletes the issues and their descendants. With spent time on
	 * them, {@code todo} says what happens to it: {@code destroy}, {@code nullify} (not when the
	 * issue is required for time entries) or {@code reassign} (to {@code reassignToId}, an issue of the
	 * single project that is not deleted). Without {@code todo} a 409 {@code error.issue.timeEntries}.
	 */
	public void destroy(Collection<Long> ids, UserAccount user, String todo, String reassignToId) {
		IssueSettings st = IssueSettings.of(settingsRepository);
		AccessControl access = AccessControl.forUser(db, user);
		List<IssueRecord> issues = findIssues(ids, access);
		List<Long> projectIds = issues.stream().map(r -> r.projectId).distinct().toList();
		for (IssueRecord r : issues) {
			if (!trackerPermission(editOf(user, access, st, r), "delete_issues")) {
				throw new ForbiddenException();
			}
		}
		List<Long> all = selfAndDescendants(db, issues);
		double hours = spentHours(db, all);
		if (hours > 0) {
			switch (todo == null ? "" : todo) {
			case "destroy" -> {
			}
			case "nullify" -> {
				if (settingsRepository.getStringList("timelog_required_fields", List.of()).contains("issue_id")) {
					throw ValidationException.of("issue_id", "error.blank");
				}
				db.update(PreparedSql.of("update time_entries set issue_id = null where issue_id in (" + idList(all) + ")"));
			}
			case "reassign" -> {
				Long target = projectIds.size() != 1 || reassignToId == null || !reassignToId.strip().matches("\\d+") ? null
						: db.queryOne(PreparedSql.of("select id from issues where project_id = ? and id = ?", projectIds.get(0),
								Long.parseLong(reassignToId.strip())), x -> x.getLong(1)).orElse(null);
				if (target == null) {
					throw ValidationException.of("reassign_to_id", "error.issue.notFoundInProject");
				}
				if (all.contains(target)) {
					throw ValidationException.of("reassign_to_id", "error.issue.reassignToDeleted");
				}
				long targetProject = projectIds.get(0);
				long t = target;
				db.update(PreparedSql.of("update time_entries set issue_id = ?, project_id = ? where issue_id in (" + idList(all) + ")", t,
						targetProject));
			}
			default -> throw new ConflictException("error.issue.timeEntries");
			}
		}
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		List<AttachmentService.Attachment> files = new ArrayList<>();
		for (IssueRecord orig : issues) {
			IssueRecord found = IssueRecord.load(db, orig.id).orElse(null);
			if (found == null) {
				continue; // deleted with its parent
			}
			Edit e = editOf(user, access, st, found);
			db.inTransaction(tx -> {
				destroyIssue(tx, e, found, false, now, files);
				return null;
			});
			// after_commit create_parent_issue_journal: "Subtask deleted" on the parent
			if (found.parentId != null) {
				db.inTransaction(tx -> {
					parentJournal(tx, e, found.parentId, found.id, true, now);
					return null;
				});
			}
		}
		if (attachments != null) {
			files.forEach(attachments::deleteFileIfUnused);
		}
	}

	/**
	 * {@code project.issues.each(&:destroy)} (T-302, {@code Project#destroy}): the project's issues by
	 * id, each not deleted yet with its parent. Returns the "Subtask deleted" journals (parent, child)
	 * that {@code after_commit} writes once the project is gone ({@link #parentJournals}).
	 */
	public List<long[]> destroyProjectIssues(SqlOperations tx, UserAccount user, long projectId, Instant now,
			List<AttachmentService.Attachment> files) {
		IssueSettings st = IssueSettings.of(settingsRepository);
		AccessControl access = AccessControl.forUser(db, user);
		List<long[]> journals = new ArrayList<>();
		for (long id : tx.queryList(PreparedSql.of("select id from issues where project_id = ? order by id", projectId), r -> r.getLong(1))) {
			IssueRecord found = IssueRecord.load(tx, id).orElse(null);
			if (found == null) {
				continue; // deleted with its parent
			}
			destroyIssue(tx, editOf(user, access, st, found), found, false, now, files);
			if (found.parentId != null) {
				journals.add(new long[] { found.parentId, found.id });
			}
		}
		return journals;
	}

	/** {@code create_parent_issue_journal} of deleted issues: "Subtask deleted" on the parents that remain. */
	public void parentJournals(UserAccount user, List<long[]> journals, Instant now) {
		IssueSettings st = IssueSettings.of(settingsRepository);
		AccessControl access = AccessControl.forUser(db, user);
		for (long[] j : journals) {
			db.inTransaction(tx -> {
				IssueRecord parent = IssueRecord.load(tx, j[0]).orElse(null);
				if (parent != null) {
					parentJournal(tx, editOf(user, access, st, parent), j[0], j[1], true, now);
				}
				return null;
			});
		}
	}

	/**
	 * {@code Issue#destroy}: the children first ({@code destroy_children}, without updating the nested
	 * set), then the journals, time entries, changesets, relations, attachments, custom values,
	 * watchers and reactions, the row, and the parent's derived values.
	 */
	private void destroyIssue(SqlOperations tx, Edit e, IssueRecord issue, boolean withoutNestedSetUpdate, Instant now,
			List<AttachmentService.Attachment> files) {
		List<IssueRecord> children = tx.queryList(PreparedSql.of("select " + IssueRecord.COLUMNS + " from issues where parent_id = ?"
				+ " order by lft", issue.id), IssueRecord::map);
		for (IssueRecord c : children) {
			destroyIssue(tx, e, c, true, now, files);
		}
		IssueRecord r = IssueRecord.load(tx, issue.id).orElse(issue);
		if (!withoutNestedSetUpdate && r.rootId != null && r.lft != null && r.rgt != null) {
			int shift = r.rgt - r.lft + 1;
			tx.update(PreparedSql.of("update issues set lft = case when lft > ? then lft - ? else lft end,"
					+ " rgt = case when rgt > ? then rgt - ? else rgt end where root_id = ? and (lft > ? or rgt > ?)", r.lft, shift, r.lft,
					shift, r.rootId, r.lft, r.lft));
		}
		List<Long> attachmentCvs = tx.queryList(PreparedSql.of("select cv.id from custom_values cv join custom_fields f"
				+ " on f.id = cv.custom_field_id where cv.customized_type = ? and cv.customized_id = ? and f.field_format = ?", "Issue",
				r.id, "attachment"), x -> x.getLong(1));
		List<Long> journals = tx.queryList(PreparedSql.of("select id from journals where journalized_type = ? and journalized_id = ?"
				+ " order by id", "Issue", r.id), x -> x.getLong(1));
		for (long j : journals) {
			tx.update(PreparedSql.of("delete from journal_details where journal_id = ?", j));
			tx.update(PreparedSql.of("delete from reactions where reactable_type = ? and reactable_id = ?", "Journal", j));
			tx.update(PreparedSql.of("delete from journals where id = ?", j));
		}
		List<Long> entries = tx.queryList(PreparedSql.of("select id from time_entries where issue_id = ? order by id", r.id),
				x -> x.getLong(1));
		for (long t : entries) {
			tx.update(PreparedSql.of("delete from custom_values where customized_type = ? and customized_id = ?", "TimeEntry", t));
			tx.update(PreparedSql.of("delete from time_entries where id = ?", t));
		}
		tx.update(PreparedSql.of("delete from changesets_issues where issue_id = ?", r.id));
		tx.update(PreparedSql.of("delete from issue_relations where issue_from_id = ?", r.id));
		tx.update(PreparedSql.of("delete from issue_relations where issue_to_id = ?", r.id));
		files.addAll(deleteAttachments(tx, "Issue", List.of(r.id)));
		tx.update(PreparedSql.of("delete from custom_values where customized_type = ? and customized_id = ?", "Issue", r.id));
		tx.update(PreparedSql.of("delete from watchers where watchable_type = ? and watchable_id = ?", "Issue", r.id));
		tx.update(PreparedSql.of("delete from reactions where reactable_type = ? and reactable_id = ?", "Issue", r.id));
		tx.update(PreparedSql.of("delete from issues where id = ?", r.id));
		// after_destroy: destroy_custom_value_attachments, update_parent_attributes
		files.addAll(deleteAttachments(tx, "CustomValue", attachmentCvs));
		if (r.parentId != null) {
			recalculate(tx, e, r.parentId, now);
		}
	}

	private static String idList(List<Long> ids) {
		return String.join(",", ids.stream().map(String::valueOf).toList());
	}

	private static List<AttachmentService.Attachment> deleteAttachments(SqlOperations tx, String containerType, List<Long> containerIds) {
		if (containerIds.isEmpty()) {
			return List.of();
		}
		List<AttachmentService.Attachment> list = tx.queryList(SqlFragment.join("AND", List.of(SqlFragment.of("container_type = ?",
				containerType), SqlFragment.in("container_id", containerIds))).toSql("select id, disk_directory,"
						+ " disk_filename from attachments where").append("order by id"), x -> new AttachmentService.Attachment(
								x.getLong(1), null, containerType, null, x.getString(3), 0, null, null, 0, null, null, x.getString(2)));
		for (AttachmentService.Attachment a : list) {
			tx.update(PreparedSql.of("delete from attachments where id = ?", a.id()));
		}
		return list;
	}

	// =========================================================================================
	// helpers
	// =========================================================================================

	/** The issue is visible to the user (on this connection: it sees the transaction's changes). */
	private static boolean visible(SqlOperations q, AccessControl access, long issueId) {
		return q.queryOne(SqlFragment.join("AND", List.of(access.issueVisibleCondition(), SqlFragment.of("issues.id = ?", issueId)))
				.toSql("select issues.id from issues join projects on projects.id = issues.project_id where"), r -> r.getLong(1))
				.isPresent();
	}

	private Long resolveProject(Object p) {
		if (p == null) {
			return null;
		}
		String s = String.valueOf(p).strip();
		if (s.matches("\\d*")) {
			return s.isEmpty() ? null : Long.parseLong(s);
		}
		return db.queryOne(PreparedSql.of("select id from projects where identifier = ?", s), r -> r.getLong(1)).orElse(null);
	}

	private static boolean present(Object v) {
		return v != null && !String.valueOf(v).isBlank();
	}

	private static long toLong(Object v) {
		return rubyToI(String.valueOf(v));
	}

	private static Long toNullableLong(Object v) {
		return present(v) ? rubyToI(String.valueOf(v)) : null;
	}

	/** Ruby's {@code to_i}. */
	static long rubyToI(String s) {
		Matcher m = Pattern.compile("^\\s*([+-]?\\d+)").matcher(s == null ? "" : s);
		return m.find() ? Long.parseLong(m.group(1).replace("+", "")) : 0;
	}

	/** ActiveModel's boolean cast: "", nil are nil (false here); "0", "f", "false", "off" are false. */
	static boolean toBool(Object v) {
		if (v == null) {
			return false;
		}
		if (v instanceof Boolean b) {
			return b;
		}
		String s = String.valueOf(v);
		return !(s.isEmpty() || List.of("0", "f", "F", "false", "FALSE", "off", "OFF").contains(s));
	}

	/** String#to_hours: "2", "2.5", "2,5", "2h", "2:30", "2h30", "30m"; null when not a number. */
	static Double toHours(String v) {
		String s = v.strip();
		Matcher m = Pattern.compile("^(\\d+([.,]\\d+)?)h?$").matcher(s);
		if (m.matches()) {
			s = m.group(1);
		} else {
			Matcher hm = Pattern.compile("^(\\d+):(\\d+)$").matcher(s);
			if (hm.matches()) {
				s = String.valueOf(Long.parseLong(hm.group(1)) + Long.parseLong(hm.group(2)) / 60.0);
			} else {
				Matcher x = Pattern.compile("^((\\d+)\\s*(h|hours?))?\\s*((\\d+)\\s*(m|min)?)?$", Pattern.CASE_INSENSITIVE).matcher(s);
				if (x.matches() && (x.group(1) != null || x.group(4) != null)) {
					long h = x.group(2) == null ? 0 : Long.parseLong(x.group(2));
					long mi = x.group(5) == null ? 0 : Long.parseLong(x.group(5));
					s = String.valueOf(h + mi / 60.0);
				}
			}
		}
		s = s.replace(',', '.');
		try {
			if (!s.matches("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?")) {
				return null;
			}
			return IssueRecord.roundFloat(Double.parseDouble(s));
		} catch (NumberFormatException ex) {
			return null;
		}
	}

	private static Object num(Long v) {
		return v == null ? BindValue.ofNull(java.sql.Types.INTEGER) : v;
	}

	private static Object integer(Integer v) {
		return v == null ? BindValue.ofNull(java.sql.Types.INTEGER) : v;
	}

	private static Object str(String v) {
		return v == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : v;
	}

	private static Object date(LocalDate v) {
		return v == null ? BindValue.ofNull(java.sql.Types.DATE) : v;
	}

	private static Object time(Instant v) {
		return v == null ? BindValue.ofNull(java.sql.Types.TIMESTAMP) : v;
	}

	private static Object dbl(Double v) {
		return v == null ? BindValue.ofNull(java.sql.Types.NUMERIC) : new BigDecimal(IssueRecord.rubyFloat(v));
	}
}
