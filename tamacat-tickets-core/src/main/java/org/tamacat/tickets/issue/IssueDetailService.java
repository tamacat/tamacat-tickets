/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.issue.CustomFieldValues.Value;
import org.tamacat.tickets.issue.query.IssueQueryService;
import org.tamacat.tickets.issue.query.IssueQueryService.Row;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.master.Masters.Tracker;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;
import org.tamacat.tickets.yaml.RubySymbol;
import org.tamacat.tickets.yaml.RubyYaml;
import org.tamacat.tickets.yaml.UnsupportedYamlException;

/**
 * One issue as Redmine's {@code issues/show} shows it (T-105): attributes, custom fields,
 * description, attachments, subtasks, related issues, watchers and the history, each limited to
 * what the user may see.
 */
public final class IssueDetailService {

	private static final Logger LOG = LoggerFactory.getLogger(IssueDetailService.class);

	/** A custom field of the issue: its values (none when empty), sorted for a multiple field. */
	public record CustomFieldView(long id, String name, String format, boolean multiple, boolean fullWidth, List<Value> values) {
	}

	public record AttachmentView(long id, String filename, long filesize, String contentType, String description, Long authorId,
			String authorName, Instant createdOn) {
	}

	/** A subtask; {@code level} 0 for a child, 1 for a grandchild shown under it, ... */
	public record Child(Row issue, int level) {
	}

	/** A relation as seen from this issue: {@code type} is the relation type for this issue ("blocked", ...). */
	public record RelationView(long id, String type, Integer delay, Row other) {
	}

	public record Watcher(long id, String name, boolean group) {
	}

	/**
	 * A change in a journal. {@code mode}: {@code changed}, {@code set}, {@code added},
	 * {@code deleted}, {@code diff} or {@code noDetail} (Redmine's {@code show_detail}).
	 * {@code labelKey} is a message key for standard fields and relations; {@code label} is the
	 * name of a custom field (or the raw key when nothing else is known).
	 */
	public record Detail(long id, String property, String propKey, String labelKey, String label, String mode, Value oldValue,
			Value newValue) {
	}

	public record JournalView(long id, int indice, Long userId, String userName, String notes, boolean privateNotes,
			Instant createdOn, Instant updatedOn, Long updatedById, String updatedByName, List<Detail> details) {
	}

	public record IssueDetail(Row issue, String description, int lockVersion, List<String> disabledCoreFields, boolean showCategory,
			boolean showFixedVersion, BigDecimal totalEstimatedHours, List<CustomFieldView> customFields,
			List<AttachmentView> attachments, boolean leaf, List<Child> children, List<RelationView> relations,
			List<Watcher> watchers, List<JournalView> journals, boolean commentsInReverseOrder) {
	}

	/** Relation types (Redmine's IssueRelation::TYPES): order, reverse type, message key of the name. */
	private record RelationType(int order, String sym, String labelKey) {
	}

	private static final Map<String, RelationType> RELATION_TYPES = Map.of(
			"relates", new RelationType(1, "relates", "relation.relates"),
			"duplicates", new RelationType(2, "duplicated", "relation.duplicates"),
			"duplicated", new RelationType(3, "duplicates", "relation.duplicated"),
			"blocks", new RelationType(4, "blocked", "relation.blocks"),
			"blocked", new RelationType(5, "blocks", "relation.blocked"),
			"precedes", new RelationType(6, "follows", "relation.precedes"),
			"follows", new RelationType(7, "precedes", "relation.follows"),
			"copied_to", new RelationType(8, "copied_from", "relation.copied_to"),
			"copied_from", new RelationType(9, "copied_to", "relation.copied_from"));

	private final Database db;
	private final MasterRepository masters;
	private final IssueQueryService query;
	private final CustomFieldValues cfValues;
	private final boolean minutesFormat;

	public IssueDetailService(Database db, SettingsRepository settings) {
		this.db = Objects.requireNonNull(db, "db");
		this.masters = new MasterRepository(db);
		this.query = new IssueQueryService(db, settings);
		this.cfValues = new CustomFieldValues(db);
		this.minutesFormat = minutesFormat(settings);
	}

	/** An issue the user may see. Not found: 404; not visible (or archived project): 403. */
	public Row visibleIssue(long id, AccessControl access) {
		if (db.queryOne(PreparedSql.of("select id from issues where id = ?", id), r -> r.getLong(1)).isEmpty()) {
			throw new NotFoundException("issue " + id);
		}
		return visible(id, access).orElseThrow(ForbiddenException::new);
	}

	private Optional<Row> visible(long id, AccessControl access) {
		List<Row> rows = query.rows(SqlFragment.join("AND", List.of(access.issueVisibleCondition(), SqlFragment.of("issues.id = ?", id))),
				"issues.id");
		return rows.stream().findFirst();
	}

	public IssueDetail detail(long id, AccessControl access, UserAccount user) {
		Row issue = visibleIssue(id, access);
		long projectId = issue.projectId();
		record Extra(String description, int lockVersion, long rootId, int lft, int rgt) {
		}
		Extra x = db.queryOne(PreparedSql.of("select description, lock_version, root_id, lft, rgt from issues where id = ?", id),
				r -> new Extra(r.getString("description"), r.getInt("lock_version"), r.getNullableLong("root_id") == null ? id
						: r.getLong("root_id"), r.getNullableInt("lft") == null ? 1 : r.getInt("lft"),
						r.getNullableInt("rgt") == null ? 2 : r.getInt("rgt"))).orElseThrow();
		boolean leaf = x.rgt() - x.lft() == 1;

		Tracker tracker = masters.trackers().stream().filter(t -> t.id() == issue.trackerId()).findFirst().orElse(null);
		List<String> disabled = tracker == null ? List.of() : tracker.disabledCoreFields();
		boolean showCategory = !disabled.contains("category_id") && (issue.categoryId() != null || !masters.categories(projectId).isEmpty());
		boolean showVersion = !disabled.contains("fixed_version_id") && (issue.fixedVersionId() != null || masters.sharedVersions(projectId)
				.stream().anyMatch(v -> "open".equals(v.status())));

		BigDecimal total = issue.estimatedHours();
		List<Child> children = List.of();
		if (!leaf) {
			SqlFragment descendants = SqlFragment.of("issues.root_id = ? AND issues.lft > ? AND issues.rgt < ?", x.rootId(), x.lft(), x.rgt());
			List<Row> rows = query.rows(SqlFragment.join("AND", List.of(access.issueVisibleCondition(), descendants)), "issues.lft");
			children = levels(rows);
			// total_estimated_hours: self_and_descendants.visible.sum(:estimated_hours)
			total = rows.stream().map(Row::estimatedHours).filter(Objects::nonNull).reduce(issue.estimatedHours() == null ? BigDecimal.ZERO
					: issue.estimatedHours(), BigDecimal::add);
		}

		boolean watchersVisible = access.allowedTo("view_issue_watchers", projectId) || access.allowedTo("add_issue_watchers", projectId);
		return new IssueDetail(issue, x.description(), x.lockVersion(), disabled, showCategory, showVersion, total,
				customFields(issue, access), attachments(id), leaf, children, relations(id, access),
				watchersVisible ? watchers(id) : null, journals(issue, access, user), commentsInReverseOrder(user));
	}

	/** Redmine's {@code issue_list}: the depth of each descendant among the listed ones. */
	private List<Child> levels(List<Row> rows) {
		Map<Long, int[]> nested = new HashMap<>();
		if (!rows.isEmpty()) {
			db.queryList(SqlFragment.in("id", rows.stream().map(Row::id).toList()).toSql("select id, lft, rgt from issues where"),
					r -> nested.put(r.getLong("id"), new int[] { r.getInt("lft"), r.getInt("rgt") }));
		}
		List<Child> out = new ArrayList<>();
		Deque<int[]> ancestors = new ArrayDeque<>();
		for (Row row : rows) {
			int[] n = nested.get(row.id());
			while (!ancestors.isEmpty() && !(ancestors.peek()[0] < n[0] && n[1] < ancestors.peek()[1])) {
				ancestors.pop();
			}
			out.add(new Child(row, ancestors.size()));
			if (n[1] - n[0] != 1) {
				ancestors.push(n);
			}
		}
		return out;
	}

	// ---- custom fields ---------------------------------------------------------------------

	private List<CustomFieldView> customFields(Row issue, AccessControl access) {
		List<CustomField> fields = masters.availableCustomFields(issue.projectId(), issue.trackerId());
		if (fields.isEmpty()) {
			return List.of();
		}
		Map<Long, List<String>> stored = new HashMap<>();
		db.queryList(PreparedSql.of("select custom_field_id, `value` from custom_values where customized_type = ? and customized_id = ?"
				+ " order by id", "Issue", issue.id()), r -> stored.computeIfAbsent(r.getLong(1), k -> new ArrayList<>())
						.add(r.getString(2)));
		List<CustomFieldView> out = new ArrayList<>();
		for (CustomField cf : fields) {
			if (!masters.visibleBy(cf, issue.projectId(), access)) {
				continue;
			}
			List<String> raw = stored.getOrDefault(cf.id(), List.of());
			if (!cf.multiple() && raw.size() > 1) {
				raw = raw.subList(0, 1); // Redmine reads the first one
			}
			out.add(new CustomFieldView(cf.id(), cf.name(), cf.fieldFormat(), cf.multiple(), CustomFieldValues.fullWidth(cf),
					cfValues.formatAll(cf, raw)));
		}
		return out;
	}

	// ---- attachments, relations, watchers --------------------------------------------------

	private List<AttachmentView> attachments(long issueId) {
		UserNames names = UserNames.of(db);
		return db.queryList(PreparedSql.of("select a.id, a.filename, a.filesize, a.content_type, a.description, a.author_id, a.created_on,"
				+ " u.firstname, u.lastname, u.login from attachments a left join users u on u.id = a.author_id"
				+ " where a.container_type = ? and a.container_id = ? order by a.created_on, a.id", "Issue", issueId),
				r -> new AttachmentView(r.getLong("id"), r.getString("filename"), r.getLong("filesize"), r.getString("content_type"),
						r.getString("description"), r.getNullableLong("author_id"), r.getNullableLong("author_id") == null ? null
								: names.name(r.getString("firstname"), r.getString("lastname"), r.getString("login")),
						r.getInstant("created_on")));
	}

	private List<RelationView> relations(long issueId, AccessControl access) {
		record Rel(long id, long from, long to, String type, Integer delay) {
		}
		List<Rel> rels = new ArrayList<>(db.queryList(PreparedSql.of("select id, issue_from_id, issue_to_id, relation_type, delay"
				+ " from issue_relations where issue_from_id = ? or issue_to_id = ?", issueId, issueId),
				r -> new Rel(r.getLong("id"), r.getLong("issue_from_id"), r.getLong("issue_to_id"), r.getString("relation_type"),
						r.getNullableInt("delay"))));
		rels.removeIf(r -> !RELATION_TYPES.containsKey(r.type()));
		rels.sort((a, b) -> {
			int c = Integer.compare(RELATION_TYPES.get(a.type()).order(), RELATION_TYPES.get(b.type()).order());
			return c != 0 ? c : Long.compare(a.id(), b.id());
		});
		if (rels.isEmpty()) {
			return List.of();
		}
		List<Long> others = rels.stream().map(r -> r.from() == issueId ? r.to() : r.from()).distinct().toList();
		Map<Long, Row> visible = new HashMap<>();
		query.rows(SqlFragment.join("AND", List.of(access.issueVisibleCondition(), SqlFragment.in("issues.id", others))), "issues.id")
				.forEach(r -> visible.put(r.id(), r));
		List<RelationView> out = new ArrayList<>();
		for (Rel r : rels) {
			boolean from = r.from() == issueId;
			Row other = visible.get(from ? r.to() : r.from());
			if (other != null) {
				out.add(new RelationView(r.id(), from ? r.type() : RELATION_TYPES.get(r.type()).sym(), r.delay(), other));
			}
		}
		return out;
	}

	/** {@code watcher_users.sorted}: users before groups, then by name and id. */
	private List<Watcher> watchers(long issueId) {
		UserNames names = UserNames.of(db);
		return db.queryList(PreparedSql.of("select u.id, u.type, u.firstname, u.lastname, u.login from watchers w"
				+ " join users u on u.id = w.user_id where w.watchable_type = ? and w.watchable_id = ?"
				+ " order by " + names.principalOrderIgnoreCase("u"), "Issue", issueId), r -> {
					boolean group = !"User".equals(r.getString("type"));
					String name = group ? r.getString("lastname")
							: names.name(r.getString("firstname"), r.getString("lastname"), r.getString("login"));
					return new Watcher(r.getLong("id"), name, group);
				});
	}

	// ---- journals --------------------------------------------------------------------------

	private record RawDetail(long id, long journalId, String property, String propKey, String oldValue, String value) {
	}

	/** Redmine's {@code visible_journals_with_index}, oldest first. */
	private List<JournalView> journals(Row issue, AccessControl access, UserAccount user) {
		UserNames names = UserNames.of(db);
		record J(long id, Long userId, String userName, String notes, boolean privateNotes, Instant createdOn, Instant updatedOn,
				Long updatedById, String updatedByName) {
		}
		List<J> all = db.queryList(PreparedSql.of("select j.id, j.user_id, j.notes, j.private_notes, j.created_on, j.updated_on,"
				+ " j.updated_by_id, u.type, u.firstname, u.lastname, u.login, b.firstname b_first, b.lastname b_last, b.login b_login"
				+ " from journals j left join users u on u.id = j.user_id left join users b on b.id = j.updated_by_id"
				+ " where j.journalized_type = ? and j.journalized_id = ? order by j.created_on, j.id", "Issue", issue.id()),
				r -> new J(r.getLong("id"), r.getNullableLong("user_id"), r.getString("type") == null ? null
						: names.name(r.getString("firstname"), r.getString("lastname"), r.getString("login")),
						r.getString("notes"), r.getBoolean("private_notes"), r.getInstant("created_on"), r.getInstant("updated_on"),
						r.getNullableLong("updated_by_id"), r.getNullableLong("updated_by_id") == null ? null
								: names.name(r.getString("b_first"), r.getString("b_last"), r.getString("b_login"))));
		if (all.isEmpty()) {
			return List.of();
		}
		Map<Long, List<RawDetail>> details = new HashMap<>();
		db.queryList(SqlFragment.in("journal_id", all.stream().map(J::id).toList()).toSql(
				"select id, journal_id, property, prop_key, old_value, `value` from journal_details where").append("order by id"),
				r -> new RawDetail(r.getLong("id"), r.getLong("journal_id"), r.getString("property"), r.getString("prop_key"),
						r.getString("old_value"), r.getString("value")))
				.forEach(d -> details.computeIfAbsent(d.journalId(), k -> new ArrayList<>()).add(d));

		boolean privateNotes = access.allowedTo("view_private_notes", issue.projectId());
		Long uid = user == null ? access.userIdForConditions() : user.id();
		DetailFormatter formatter = new DetailFormatter(issue, access);
		List<JournalView> out = new ArrayList<>();
		int indice = 0;
		for (J j : all) {
			indice++;
			if (j.privateNotes() && !privateNotes && !Objects.equals(j.userId(), uid)) {
				continue;
			}
			List<Detail> visible = new ArrayList<>();
			for (RawDetail d : details.getOrDefault(j.id(), List.of())) {
				Detail v = formatter.format(d);
				if (v != null) {
					visible.add(v);
				}
			}
			if ((j.notes() == null || j.notes().isEmpty()) && visible.isEmpty()) {
				continue;
			}
			out.add(new JournalView(j.id(), indice, j.userId(), j.userName(), j.notes(), j.privateNotes(), j.createdOn(), j.updatedOn(),
					j.updatedById(), j.updatedByName(), List.copyOf(visible)));
		}
		return out;
	}

	/** Redmine's {@code visible_details} and {@code show_detail}, without the wording. */
	private final class DetailFormatter {

		private final UserNames userNames = UserNames.of(db);
		private final Row issue;
		private final AccessControl access;
		private final Map<Long, Optional<CustomField>> fields = new HashMap<>();
		private final Map<Long, Boolean> fieldVisible = new HashMap<>();
		private final Map<String, Optional<String>> names = new HashMap<>();
		private final Map<Long, Optional<Row>> issues = new HashMap<>();

		DetailFormatter(Row issue, AccessControl access) {
			this.issue = issue;
			this.access = access;
		}

		Detail format(RawDetail d) {
			String property = d.property() == null ? "" : d.property();
			String key = d.propKey() == null ? "" : d.propKey();
			boolean hasValue = d.value() != null && !d.value().isBlank();
			boolean hasOld = d.oldValue() != null && !d.oldValue().isBlank();
			String labelKey = null;
			String label = null;
			Value oldV = null;
			Value newV = null;
			boolean multiple = false;
			boolean diff = false;
			boolean noDetails = false;
			switch (property) {
			case "attr" -> {
				String field = key.endsWith("_id") ? key.substring(0, key.length() - 3) : key;
				labelKey = ATTR_LABELS.get(key);
				switch (key) {
				case "due_date", "start_date" -> {
					newV = date(d.value());
					oldV = date(d.oldValue());
				}
				case "project_id", "status_id", "tracker_id", "assigned_to_id", "priority_id", "category_id", "fixed_version_id" -> {
					newV = name(field, d.value());
					oldV = name(field, d.oldValue());
				}
				case "estimated_hours" -> {
					newV = hasValue ? hours(d.value()) : null;
					oldV = hasOld ? hours(d.oldValue()) : null;
				}
				case "parent_id", "child_id" -> {
					newV = hasValue ? new Value("issue", "#" + d.value(), CustomFieldValues.toLong(d.value())) : null;
					oldV = hasOld ? new Value("issue", "#" + d.oldValue(), CustomFieldValues.toLong(d.oldValue())) : null;
					multiple = key.equals("child_id");
				}
				case "is_private" -> {
					newV = hasValue ? new Value("bool", "0".equals(d.value()) ? "0" : "1", null) : null;
					oldV = hasOld ? new Value("bool", "0".equals(d.oldValue()) ? "0" : "1", null) : null;
				}
				case "description" -> diff = true;
				default -> {
				}
				}
			}
			case "cf" -> {
				Optional<CustomField> cf = field(CustomFieldValues.toLong(key));
				if (cf.isEmpty() || !fieldVisible.computeIfAbsent(cf.get().id(), k -> masters.visibleBy(cf.get(), issue.projectId(), access))) {
					return null; // visible_details
				}
				label = cf.get().name();
				if (CustomFieldValues.changeNoDetails(cf.get())) {
					noDetails = true;
				} else if (CustomFieldValues.changeAsDiff(cf.get())) {
					diff = true;
				} else {
					multiple = cf.get().multiple();
					newV = d.value() == null ? null : cfValues.format(cf.get(), d.value());
					oldV = d.oldValue() == null ? null : cfValues.format(cf.get(), d.oldValue());
				}
			}
			case "attachment" -> {
				labelKey = "label.attachment";
				if (hasValue) {
					newV = new Value("attachment", d.value(), attachmentOfIssue(CustomFieldValues.toLong(key)));
				}
			}
			case "relation" -> {
				String other = d.value() != null ? d.value() : d.oldValue();
				Optional<Row> rel = visibleIssue(CustomFieldValues.toLong(other));
				if (rel.isEmpty()) {
					return null; // visible_details
				}
				RelationType type = RELATION_TYPES.get(key);
				labelKey = type == null ? null : type.labelKey();
				Value v = new Value("issue", rel.get().trackerName() + " #" + rel.get().id() + ": " + rel.get().subject(), rel.get().id());
				if (d.value() != null && d.oldValue() == null) {
					newV = v;
				} else if (d.oldValue() != null && d.value() == null) {
					oldV = v;
				}
			}
			default -> {
			}
			}
			if (labelKey == null && label == null) {
				label = key;
			}
			// value ||= detail.value
			if (newV == null && d.value() != null && !noDetails && !diff) {
				newV = Value.text(d.value());
			}
			if (oldV == null && d.oldValue() != null && !noDetails && !diff) {
				oldV = Value.text(d.oldValue());
			}
			String mode;
			if (noDetails) {
				mode = "noDetail";
			} else if (diff) {
				mode = "diff";
			} else if (hasValue) {
				if (property.equals("attr") || property.equals("cf")) {
					mode = hasOld ? "changed" : multiple ? "added" : "set";
				} else if (property.equals("attachment") || property.equals("relation")) {
					mode = "added";
				} else {
					mode = "set";
				}
			} else {
				mode = "deleted";
			}
			return new Detail(d.id(), property, key, labelKey, label, mode, oldV, newV);
		}

		private Optional<CustomField> field(long id) {
			return fields.computeIfAbsent(id, k -> masters.customFields("IssueCustomField").stream().filter(c -> c.id() == k).findFirst());
		}

		private Optional<Row> visibleIssue(long id) {
			return issues.computeIfAbsent(id, k -> visible(k, access));
		}

		/** The attachment's id while it is still attached to the issue (for a link). */
		private Long attachmentOfIssue(long id) {
			return db.queryOne(PreparedSql.of("select id from attachments where id = ? and container_type = ? and container_id = ?", id,
					"Issue", issue.id()), r -> r.getLong(1)).orElse(null);
		}

		/** {@code find_name_by_reflection}: the record's name (a project only when visible), else null. */
		private Value name(String field, String raw) {
			if (raw == null || raw.isBlank()) {
				return null;
			}
			long id = CustomFieldValues.toLong(raw);
			String cacheKey = field + ":" + id;
			Optional<String> n = names.computeIfAbsent(cacheKey, k -> lookup(field, id));
			return n.map(s -> new Value(field.equals("assigned_to") ? "user" : field.equals("fixed_version") ? "version"
					: field.equals("project") ? "project" : "text", s, id)).orElse(null);
		}

		private Optional<String> lookup(String field, long id) {
			return switch (field) {
			case "project" -> db.queryOne(access.projectCondition("view_project").toSql("select projects.name from projects where")
					.append("and projects.id = ?", id), r -> r.getString(1));
			case "status" -> single("select name from issue_statuses where id = ?", id);
			case "tracker" -> single("select name from trackers where id = ?", id);
			case "priority" -> single("select name from enumerations where id = ? and type = 'IssuePriority'", id);
			case "category" -> single("select name from issue_categories where id = ?", id);
			case "fixed_version" -> single("select name from versions where id = ?", id);
			case "assigned_to" -> db.queryOne(PreparedSql.of("select type, firstname, lastname, login from users where id = ?", id),
					r -> userNames.principal(r.getString("type"), r.getString("firstname"), r.getString("lastname"), r.getString("login")));
			default -> Optional.empty();
			};
		}

		private Optional<String> single(String sql, long id) {
			return db.queryOne(PreparedSql.of(sql, id), r -> r.getString(1));
		}
	}

	private static final Map<String, String> ATTR_LABELS = Map.ofEntries(
			Map.entry("project_id", "field.project"), Map.entry("tracker_id", "field.tracker"), Map.entry("subject", "field.subject"),
			Map.entry("description", "field.description"), Map.entry("status_id", "field.status"),
			Map.entry("priority_id", "field.priority"), Map.entry("assigned_to_id", "field.assignedTo"),
			Map.entry("category_id", "field.category"), Map.entry("fixed_version_id", "field.fixedVersion"),
			Map.entry("parent_id", "field.parent"), Map.entry("child_id", "field.subtask"), Map.entry("start_date", "field.startDate"),
			Map.entry("due_date", "field.dueDate"), Map.entry("done_ratio", "field.doneRatio"),
			Map.entry("estimated_hours", "field.estimatedHours"), Map.entry("is_private", "field.private"));

	/** The Redmine English label of a standard field / relation key (for compatibility tests). */
	public static Map<String, String> attrLabelKeys() {
		return ATTR_LABELS;
	}

	private static Value date(String raw) {
		if (raw == null) {
			return null;
		}
		try {
			return new Value("date", LocalDate.parse(raw.strip().length() > 10 ? raw.strip().substring(0, 10) : raw.strip()).toString(), null);
		} catch (DateTimeParseException e) {
			return null;
		}
	}

	/** {@code l_hours_short(value.to_f)} without the unit (the screen adds it). */
	private Value hours(String raw) {
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\s*[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?")
				.matcher(raw);
		double v = m.find() ? Double.parseDouble(m.group().strip()) : 0;
		return new Value("hours", formatHours(v, minutesFormat), null);
	}

	/**
	 * Redmine's {@code format_hours}: "h:mm" when the {@code timespan_format} setting is "minutes"
	 * (the default), else two decimals.
	 */
	public static String formatHours(double hours, boolean minutes) {
		long total = Math.round(hours * 60); // Float#round: half away from zero (Math.round differs below 0)
		if (hours * 60 < 0 && hours * 60 - Math.floor(hours * 60) == 0.5) {
			total -= 1;
		}
		if (minutes) {
			long abs = Math.abs(total);
			return (total < 0 ? "-" : "") + (abs / 60) + ":" + String.format("%02d", abs % 60);
		}
		return new BigDecimal(total / 60.0).setScale(2, RoundingMode.HALF_EVEN).toPlainString();
	}

	/** The {@code timespan_format} setting is "minutes" (the default). */
	public static boolean minutesFormat(SettingsRepository settings) {
		return !"decimal".equals(settings.raw("timespan_format").map(String::strip).orElse("minutes"));
	}

	/** The user's {@code comments_sorting} preference is "desc". */
	public boolean commentsInReverseOrder(UserAccount user) {
		if (user == null) {
			return false;
		}
		Optional<String> others = db.queryOne(PreparedSql.of("select others from user_preferences where user_id = ? order by id limit 1", user.id()),
				r -> r.getString(1));
		if (others.isEmpty() || others.get() == null || others.get().isBlank()) {
			return false;
		}
		try {
			if (RubyYaml.load(others.get()) instanceof Map<?, ?> m) {
				for (var e : m.entrySet()) {
					String k = e.getKey() instanceof RubySymbol s ? s.name() : String.valueOf(e.getKey());
					if (k.equals("comments_sorting")) {
						return "desc".equals(String.valueOf(e.getValue()));
					}
				}
			}
		} catch (UnsupportedYamlException e) {
			LOG.debug("user_preferences.others not readable: {}", e.getMessage());
		}
		return false;
	}
}
