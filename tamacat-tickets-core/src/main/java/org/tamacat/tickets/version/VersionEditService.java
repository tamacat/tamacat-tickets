/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.version;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.master.Masters.Version;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;

/**
 * Creates, updates and deletes versions as Redmine 7.0.3's {@code VersionsController} and the
 * {@code Version} model (T-204): {@code manage_versions} in the version's project, the safe
 * attributes, the sharings the user may set ({@code allowed_sharings}), the validations, the
 * project's default version, the custom values, and when the sharing narrows the issues of other
 * projects lose the version ({@code update_issues_from_sharing_change}). A version is deleted only
 * when no issue, custom value or attachment refers to it ({@code deletable?}).
 * <p>
 * Parameters are Redmine's {@code version[...]} values: strings, and a map for
 * {@code custom_field_values}.
 */
public final class VersionEditService {

	/** A custom field of versions ({@code VersionCustomField}) the user may edit. */
	public record Field(long id, String name, String format, boolean required, List<String> possibleValues, String defaultValue) {
	}

	/** The form: the sharings the user may set, the editable custom fields and their values. */
	public record Form(List<String> sharings, List<Field> customFields, Map<Long, String> values, boolean wikiEnabled) {
	}

	private static final java.util.regex.Pattern DATE = java.util.regex.Pattern.compile("\\A\\d{4}-\\d{2}-\\d{2}( 00:00:00)?\\z");

	private final Database db;
	private final SettingsRepository settings;
	private final Clock clock;
	private final MasterRepository masters;

	public VersionEditService(Database db, SettingsRepository settings, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.masters = new MasterRepository(db);
	}

	private static AccessControl access(Database db, UserAccount user) {
		return user == null ? AccessControl.anonymous(db) : AccessControl.forUser(db, user);
	}

	private Project project(long id) {
		return new ProjectRepository(db).findById(id).orElseThrow(() -> new NotFoundException("project " + id));
	}

	private void authorize(AccessControl access, long projectId) {
		if (!access.allowedTo("manage_versions", projectId)) {
			throw new ForbiddenException();
		}
	}

	/** {@code Version#allowed_sharings}: system for administrators, hierarchy / tree with manage_versions in the root project. */
	public List<String> allowedSharings(String current, Project project, AccessControl access) {
		long rootId = db.queryOne(PreparedSql.of("select id from projects where parent_id is null and lft <= ? and rgt >= ? order by lft",
				project.lft(), project.rgt()), r -> r.getLong(1)).orElse(project.id());
		List<String> list = new ArrayList<>();
		for (String s : Version.SHARINGS) {
			boolean ok = s.equals(current) || switch (s) {
			case "system" -> access.admin();
			case "hierarchy", "tree" -> access.allowedTo("manage_versions", rootId);
			default -> true;
			};
			if (ok) {
				list.add(s);
			}
		}
		return list;
	}

	/** {@code editable_custom_field_values}: the version custom fields visible to the user. */
	List<CustomField> editableFields(long projectId, AccessControl access) {
		return masters.customFields("VersionCustomField").stream().filter(cf -> masters.visibleBy(cf, projectId, access)).toList();
	}

	private Map<Long, String> storedValues(long versionId) {
		Map<Long, String> values = new LinkedHashMap<>();
		db.queryList(PreparedSql.of("select custom_field_id, `value` from custom_values where customized_type = ? and customized_id = ?"
				+ " order by id", "Version", versionId), r -> new Object[] { r.getLong(1), r.getString(2) })
				.forEach(o -> values.putIfAbsent((Long) o[0], (String) o[1]));
		return values;
	}

	/** The form of a new version ({@code versionId} null) or of a version. */
	public Form form(Long versionId, long projectId, UserAccount user) {
		AccessControl access = access(db, user);
		String current = "none";
		Map<Long, String> values = new LinkedHashMap<>();
		if (versionId != null) {
			Version v = new VersionService(db, settings, clock).find(versionId);
			projectId = v.projectId();
			current = v.sharing();
			values.putAll(storedValues(versionId));
		}
		authorize(access, projectId);
		List<Field> fields = new ArrayList<>();
		for (CustomField cf : editableFields(projectId, access)) {
			fields.add(new Field(cf.id(), cf.name(), cf.fieldFormat(), cf.isRequired(), cf.possibleValues(), cf.defaultValue()));
			if (versionId == null) {
				values.put(cf.id(), cf.defaultValue());
			}
		}
		boolean wiki = new org.tamacat.tickets.wiki.WikiService(db).wiki(projectId).isPresent();
		return new Form(allowedSharings(current, project(projectId), access), fields, values, wiki);
	}

	// ---- the record being edited ----------------------------------------------------------------

	private static final class Rec {
		Long id;
		long projectId;
		String name = "";
		String description = "";
		LocalDate effectiveDate;
		String invalidDate;
		String wikiPageTitle;
		String status = "open";
		String sharing = "none";
		boolean defaultProjectVersion;
		final Map<Long, String> custom = new LinkedHashMap<>();
		final Map<Long, String> customBefore = new LinkedHashMap<>();

		Rec copy() {
			Rec c = new Rec();
			c.id = id;
			c.projectId = projectId;
			c.name = name;
			c.description = description;
			c.effectiveDate = effectiveDate;
			c.wikiPageTitle = wikiPageTitle;
			c.status = status;
			c.sharing = sharing;
			return c;
		}

		boolean changed(Rec b) {
			return !Objects.equals(name, b.name) || !Objects.equals(description, b.description)
					|| !Objects.equals(effectiveDate, b.effectiveDate) || !Objects.equals(wikiPageTitle, b.wikiPageTitle)
					|| !Objects.equals(status, b.status) || !Objects.equals(sharing, b.sharing);
		}
	}

	private Rec load(long id) {
		Version v = new VersionService(db, settings, clock).find(id);
		Rec r = new Rec();
		r.id = v.id();
		r.projectId = v.projectId();
		r.name = v.name();
		r.description = v.description();
		r.effectiveDate = v.effectiveDate();
		r.wikiPageTitle = v.wikiPageTitle();
		r.status = v.status();
		r.sharing = v.sharing();
		r.customBefore.putAll(storedValues(id));
		r.custom.putAll(r.customBefore);
		return r;
	}

	private static Object s(String v) {
		return v == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : v;
	}

	private static Object d(LocalDate v) {
		return v == null ? BindValue.ofNull(java.sql.Types.DATE) : v;
	}

	private static String str(Object v) {
		return v == null ? null : String.valueOf(v);
	}

	/** {@code safe_attributes=} (the sharing removed by the controller when not allowed). */
	private void assign(Rec r, Map<String, Object> params, List<String> sharings, List<CustomField> editable) {
		for (Map.Entry<String, Object> e : params.entrySet()) {
			Object v = e.getValue();
			switch (e.getKey()) {
			case "name" -> r.name = str(v);
			case "description" -> r.description = str(v);
			case "effective_date", "due_date" -> {
				String s = str(v);
				r.invalidDate = null;
				r.effectiveDate = null;
				if (s != null && !s.isBlank()) {
					try {
						r.effectiveDate = DATE.matcher(s).matches() ? LocalDate.parse(s.substring(0, 10)) : null;
					} catch (DateTimeParseException ex) {
						r.effectiveDate = null;
					}
					if (r.effectiveDate == null) {
						r.invalidDate = s;
					}
				}
			}
			case "wiki_page_title" -> r.wikiPageTitle = str(v);
			case "status" -> r.status = str(v);
			case "sharing" -> {
				if (sharings.contains(str(v))) {
					r.sharing = str(v);
				}
			}
			case "default_project_version" -> r.defaultProjectVersion = "1".equals(str(v)) || Boolean.TRUE.equals(v);
			case "custom_field_values" -> {
				if (v instanceof Map<?, ?> m) {
					for (CustomField cf : editable) {
						Object x = m.get(String.valueOf(cf.id()));
						if (m.containsKey(String.valueOf(cf.id()))) {
							r.custom.put(cf.id(), x == null ? "" : x instanceof List<?> l ? (l.isEmpty() ? "" : String.valueOf(l.get(0)))
									: String.valueOf(x));
						}
					}
				}
			}
			default -> {
			}
			}
		}
	}

	private static int chars(String s) {
		return s == null ? 0 : s.codePointCount(0, s.length());
	}

	private void validate(Rec r, boolean isNew) {
		ValidationException.Collector c = new ValidationException.Collector();
		if (r.name == null || r.name.isBlank()) {
			c.add("name", "error.blank");
		} else {
			// validates_uniqueness_of :name, scope: project_id, case_sensitive: true
			boolean taken = db.queryList(PreparedSql.of("select id, name from versions where project_id = ? and lower(name) = lower(?)",
					r.projectId, r.name), x -> new Object[] { x.getLong(1), x.getString(2) }).stream()
					.anyMatch(o -> r.name.equals(o[1]) && !Objects.equals(o[0], r.id));
			if (taken) {
				c.add("name", "error.taken");
			}
		}
		if (chars(r.name) > 60) {
			c.add("name", "error.tooLong");
		}
		if (chars(r.description) > 255) {
			c.add("description", "error.tooLong");
		}
		if (chars(r.wikiPageTitle) > 255) {
			c.add("wiki_page_title", "error.tooLong");
		}
		if (r.invalidDate != null) {
			c.add("effective_date", "error.notADate");
		}
		if (!Version.STATUSES.contains(r.status)) {
			c.add("status", "error.inclusion");
		}
		if (!Version.SHARINGS.contains(r.sharing)) {
			c.add("sharing", "error.inclusion");
		}
		// validate_custom_field_values (new record, or values changed)
		if (isNew || !r.custom.equals(r.customBefore)) {
			for (CustomField cf : masters.customFields("VersionCustomField")) {
				String v = r.custom.get(cf.id());
				boolean blank = v == null || v.isBlank();
				if (blank && cf.isRequired()) {
					c.add("custom_field_values." + cf.id(), "error.blank");
				} else if (!blank && List.of("list").contains(cf.fieldFormat()) && !cf.possibleValues().contains(v)) {
					c.add("custom_field_values." + cf.id(), "error.inclusion");
				}
			}
		}
		c.throwIfAny();
	}

	private Instant now() {
		return clock.instant().truncatedTo(ChronoUnit.SECONDS);
	}

	/** {@code POST /projects/x/versions}. */
	public long create(long projectId, UserAccount user, Map<String, Object> params) {
		AccessControl access = access(db, user);
		Project project = project(projectId);
		authorize(access, projectId);
		Rec r = new Rec();
		r.projectId = projectId;
		List<CustomField> editable = editableFields(projectId, access);
		// custom_field_values of a new record: the defaults
		masters.customFields("VersionCustomField").forEach(cf -> r.custom.put(cf.id(), cf.defaultValue()));
		assign(r, params, allowedSharings("none", project, access), editable);
		validate(r, true);
		Instant now = now();
		long id = db.inTransaction(tx -> {
			long vid = tx.insertAndGetKey(PreparedSql.of("insert into versions (project_id, name, description, effective_date, created_on,"
					+ " updated_on, wiki_page_title, status, sharing) values (?, ?, ?, ?, ?, ?, ?, ?, ?)", projectId, r.name, s(r.description),
					d(r.effectiveDate), now, now, s(r.wikiPageTitle), s(r.status), r.sharing));
			for (CustomField cf : masters.customFields("VersionCustomField")) {
				tx.insertAndGetKey(PreparedSql.of("insert into custom_values (customized_type, customized_id, custom_field_id, `value`)"
						+ " values (?, ?, ?, ?)", "Version", vid, cf.id(), s(r.custom.get(cf.id()))));
			}
			if (r.defaultProjectVersion) {
				tx.update(PreparedSql.of("update projects set default_version_id = ? where id = ?", vid, projectId));
			}
			return vid;
		});
		return id;
	}

	/** {@code PATCH /versions/x}. */
	public void update(long versionId, UserAccount user, Map<String, Object> params) {
		AccessControl access = access(db, user);
		Rec before = load(versionId);
		authorize(access, before.projectId);
		Rec r = before.copy();
		r.customBefore.putAll(before.customBefore);
		r.custom.putAll(before.custom);
		Project project = project(before.projectId);
		assign(r, params, allowedSharings(before.sharing, project, access), editableFields(before.projectId, access));
		validate(r, false);
		Instant now = now();
		db.inTransaction(tx -> {
			if (r.changed(before)) {
				tx.update(PreparedSql.of("update versions set name = ?, description = ?, effective_date = ?, wiki_page_title = ?, status = ?,"
						+ " sharing = ?, updated_on = ? where id = ?", r.name, s(r.description), d(r.effectiveDate), s(r.wikiPageTitle),
						s(r.status), r.sharing, now, versionId));
			}
			for (CustomField cf : masters.customFields("VersionCustomField")) {
				if (!r.customBefore.containsKey(cf.id())) {
					// built for a field without a row: the value given, else nil (not a new record)
					tx.insertAndGetKey(PreparedSql.of("insert into custom_values (customized_type, customized_id, custom_field_id, `value`)"
							+ " values (?, ?, ?, ?)", "Version", versionId, cf.id(), s(r.custom.get(cf.id()))));
				} else if (!Objects.equals(r.customBefore.get(cf.id()), r.custom.get(cf.id()))) {
					tx.update(PreparedSql.of("update custom_values set `value` = ? where customized_type = ? and customized_id = ?"
							+ " and custom_field_id = ?", s(r.custom.get(cf.id())), "Version", versionId, cf.id()));
				}
			}
			if (r.defaultProjectVersion) {
				tx.update(PreparedSql.of("update projects set default_version_id = ? where id = ?", versionId, r.projectId));
			}
			return null;
		});
		// update_issues_from_sharing_change: narrowed (or unknown) sharing
		int was = Version.SHARINGS.indexOf(before.sharing);
		int now2 = Version.SHARINGS.indexOf(r.sharing);
		if (!Objects.equals(before.sharing, r.sharing) && (was < 0 || now2 < 0 || was > now2)) {
			new IssueEditService(db, settings, clock).unassignUnsharedVersion(user, versionId);
		}
	}

	/** {@code Version#deletable?}: no issue, no custom value of a version field, no attachment. */
	public boolean deletable(long versionId) {
		int issues = db.queryOne(PreparedSql.of("select count(*) from issues where fixed_version_id = ?", versionId), r -> r.getInt(1))
				.orElse(0);
		int cvs = db.queryOne(PreparedSql.of("select count(*) from custom_values cv join custom_fields cf on cf.id = cv.custom_field_id"
				+ " where cv.`value` = ? and cf.field_format = ?", String.valueOf(versionId), "version"), r -> r.getInt(1)).orElse(0);
		int files = db.queryOne(PreparedSql.of("select count(*) from attachments where container_type = ? and container_id = ?", "Version",
				versionId), r -> r.getInt(1)).orElse(0);
		return issues == 0 && cvs == 0 && files == 0;
	}

	/** {@code DELETE /versions/x}: error {@code error.version.notDeletable} when something refers to it. */
	public void destroy(long versionId, UserAccount user) {
		AccessControl access = access(db, user);
		Version v = new VersionService(db, settings, clock).find(versionId);
		authorize(access, v.projectId());
		if (!deletable(versionId)) {
			throw ValidationException.of("base", "error.version.notDeletable");
		}
		db.inTransaction(tx -> {
			tx.update(PreparedSql.of("update projects set default_version_id = null where default_version_id = ?", versionId));
			tx.update(PreparedSql.of("delete from custom_values where customized_type = ? and customized_id = ?", "Version", versionId));
			tx.update(PreparedSql.of("delete from versions where id = ?", versionId));
			return null;
		});
	}

	/** {@code PUT /projects/x/versions/close_completed}: the project's open / locked versions that are completed get closed. */
	public int closeCompleted(long projectId, UserAccount user) {
		AccessControl access = access(db, user);
		project(projectId);
		authorize(access, projectId);
		LocalDate today = null;
		Instant now = now();
		List<Long> close = new ArrayList<>();
		for (Version v : masters.versions(projectId)) {
			if (!"open".equals(v.status()) && !"locked".equals(v.status())) {
				continue;
			}
			// completed?: the status is not closed here, so the date passed and no open issues
			if (v.effectiveDate() == null) {
				continue;
			}
			if (today == null) {
				if (user != null) {
					new org.tamacat.tickets.user.AccountService(db, settings, clock).ensurePreferences(user.id());
				}
				today = org.tamacat.tickets.issue.query.QueryContext.of(db, settings, user, null, clock).today();
			}
			int open = db.queryOne(PreparedSql.of("select count(*) from issues i join issue_statuses s on s.id = i.status_id"
					+ " where i.fixed_version_id = ? and s.is_closed = ?", v.id(), false), r -> r.getInt(1)).orElse(0);
			if (v.effectiveDate().isBefore(today) && open == 0) {
				close.add(v.id());
			}
		}
		db.inTransaction(tx -> {
			for (long id : close) {
				tx.update(PreparedSql.of("update versions set status = ?, updated_on = ? where id = ?", "closed", now, id));
			}
			return null;
		});
		return close.size();
	}
}
