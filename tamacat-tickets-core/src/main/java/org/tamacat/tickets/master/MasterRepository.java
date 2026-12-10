/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.master;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.Row;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.master.Masters.Enumeration;
import org.tamacat.tickets.master.Masters.IssueCategory;
import org.tamacat.tickets.master.Masters.IssueStatus;
import org.tamacat.tickets.master.Masters.Tracker;
import org.tamacat.tickets.master.Masters.Version;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.Role;
import org.tamacat.tickets.yaml.RubySymbol;
import org.tamacat.tickets.yaml.RubyYaml;
import org.tamacat.tickets.yaml.UnsupportedYamlException;

/**
 * Reads the master data (ROADMAP.md T-102; read only for now), with Redmine's orders and rules:
 * trackers and statuses by position, versions shared along the project tree, the issue custom
 * fields of a project and tracker, and who may see a custom field.
 */
public final class MasterRepository {

	private static final Logger LOG = LoggerFactory.getLogger(MasterRepository.class);

	private final Database db;

	public MasterRepository(Database db) {
		this.db = Objects.requireNonNull(db, "db");
	}

	// ---- trackers, statuses, enumerations ------------------------------------------------------

	private static final String TRACKER_COLUMNS = "t.id, t.name, t.description, t.position, t.is_in_roadmap, t.fields_bits,"
			+ " t.default_status_id, t.private_by_default";

	/** {@code Tracker.sorted}. */
	public List<Tracker> trackers() {
		return db.queryList(PreparedSql.of("select " + TRACKER_COLUMNS + " from trackers t order by t.position, t.id"),
				MasterRepository::tracker);
	}

	/** The trackers enabled in a project ({@code projects_trackers}), sorted. */
	public List<Tracker> trackers(long projectId) {
		return db.queryList(PreparedSql.of("select " + TRACKER_COLUMNS + " from trackers t join projects_trackers pt"
				+ " on pt.tracker_id = t.id where pt.project_id = ? order by t.position, t.id", projectId), MasterRepository::tracker);
	}

	private static Tracker tracker(Row r) throws SQLException {
		return new Tracker(r.getLong("id"), r.getString("name"), r.getString("description"), r.getInt("position"),
				r.getBoolean("is_in_roadmap"), r.getInt("fields_bits"), r.getNullableLong("default_status_id"),
				r.getBoolean("private_by_default"));
	}

	/** {@code IssueStatus.sorted}. */
	public List<IssueStatus> statuses() {
		return db.queryList(PreparedSql.of("select id, name, description, is_closed, position, default_done_ratio"
				+ " from issue_statuses order by position, id"), r -> new IssueStatus(r.getLong("id"), r.getString("name"),
						r.getString("description"), r.getBoolean("is_closed"), r.getInt("position"),
						r.getNullableInt("default_done_ratio")));
	}

	/** Shared enumerations of a type ({@code IssuePriority}, ...), sorted; {@code activeOnly} as {@code .active}. */
	public List<Enumeration> enumerations(String type, boolean activeOnly) {
		PreparedSql sql = PreparedSql.of("select id, name, position, is_default, type, active, project_id, parent_id, position_name"
				+ " from enumerations where type = ? and project_id is null", type);
		if (activeOnly) {
			sql = sql.append("and active = ?", true);
		}
		return db.queryList(sql.append("order by position, id"), r -> new Enumeration(r.getLong("id"), r.getString("name"),
						r.getInt("position"), r.getBoolean("is_default"), r.getString("type"), r.getBoolean("active"),
						r.getNullableLong("project_id"), r.getNullableLong("parent_id"), r.getString("position_name")));
	}

	/** {@code IssuePriority.active}. */
	public List<Enumeration> priorities() {
		return enumerations("IssuePriority", true);
	}

	/** {@code IssuePriority.default}: the first one marked default (any project), or empty. */
	public Optional<Enumeration> defaultPriority() {
		return db.queryOne(PreparedSql.of("select id, name, position, is_default, type, active, project_id, parent_id, position_name"
				+ " from enumerations where type = ? and is_default = ? order by id", "IssuePriority", true),
				r -> new Enumeration(r.getLong("id"), r.getString("name"), r.getInt("position"), r.getBoolean("is_default"),
						r.getString("type"), r.getBoolean("active"), r.getNullableLong("project_id"), r.getNullableLong("parent_id"),
						r.getString("position_name")));
	}

	// ---- categories and versions ---------------------------------------------------------------

	/** {@code project.issue_categories}, by name (lowered: MySQL compares names case-insensitively, H2 does not). */
	public List<IssueCategory> categories(long projectId) {
		return db.queryList(PreparedSql.of("select id, project_id, name, assigned_to_id from issue_categories where project_id = ?"
				+ " order by lower(name), id", projectId), r -> new IssueCategory(r.getLong("id"), r.getLong("project_id"),
						r.getString("name"), r.getNullableLong("assigned_to_id")));
	}

	private static final String VERSION_COLUMNS = "v.id, v.project_id, v.name, v.description, v.effective_date, v.created_on,"
			+ " v.updated_on, v.wiki_page_title, v.status, v.sharing";
	/** {@code Version.sorted}: by date (none last), name, id. */
	private static final String VERSION_ORDER = " order by case when v.effective_date is null then 1 else 0 end,"
			+ " v.effective_date, lower(v.name), v.id";

	/**
	 * Redmine's {@code project.shared_versions}: the project's own versions, and from projects that
	 * are not archived: system-wide ones, {@code tree} ones of the same tree, {@code hierarchy} /
	 * {@code descendants} ones of ancestors and {@code hierarchy} ones of descendants. Sorted.
	 */
	public List<Version> sharedVersions(long projectId) {
		Optional<long[]> p = db.queryOne(PreparedSql.of("select lft, rgt, parent_id from projects where id = ?", projectId),
				r -> new long[] { r.getLong("lft"), r.getLong("rgt") });
		if (p.isEmpty()) {
			return List.of();
		}
		long lft = p.get()[0];
		long rgt = p.get()[1];
		// the root of the tree: the ancestor with no parent (lft <= lft, rgt >= rgt)
		long[] root = db.queryOne(PreparedSql.of("select lft, rgt from projects where parent_id is null and lft <= ? and rgt >= ?"
				+ " order by lft", lft, rgt), r -> new long[] { r.getLong("lft"), r.getLong("rgt") }).orElse(new long[] { lft, rgt });
		return db.queryList(PreparedSql.of("select " + VERSION_COLUMNS + " from versions v join projects pr on pr.id = v.project_id"
				+ " where pr.id = ? or (pr.status <> ? and (v.sharing = 'system'"
				+ " or (pr.lft >= ? and pr.rgt <= ? and v.sharing = 'tree')"
				+ " or (pr.lft < ? and pr.rgt > ? and v.sharing in ('hierarchy', 'descendants'))"
				+ " or (pr.lft > ? and pr.rgt < ? and v.sharing = 'hierarchy')))" + VERSION_ORDER,
				projectId, AccessControl.PROJECT_ARCHIVED, root[0], root[1], lft, rgt, lft, rgt), MasterRepository::version);
	}

	/** The project's own versions, sorted. */
	public List<Version> versions(long projectId) {
		return db.queryList(PreparedSql.of("select " + VERSION_COLUMNS + " from versions v where v.project_id = ?" + VERSION_ORDER,
				projectId), MasterRepository::version);
	}

	private static Version version(Row r) throws SQLException {
		java.time.LocalDate d = r.getLocalDate("effective_date");
		return new Version(r.getLong("id"), r.getLong("project_id"), r.getString("name"), r.getString("description"),
				d, r.getInstant("created_on"), r.getInstant("updated_on"),
				r.getString("wiki_page_title"), r.getString("status"), r.getString("sharing"));
	}

	// ---- custom fields -------------------------------------------------------------------------

	private static final String CF_COLUMNS = "cf.id, cf.type, cf.name, cf.field_format, cf.possible_values, cf.regexp,"
			+ " cf.min_length, cf.max_length, cf.is_required, cf.is_for_all, cf.is_filter, cf.position, cf.searchable,"
			+ " cf.default_value, cf.editable, cf.visible, cf.multiple, cf.format_store, cf.description";

	/** Custom fields of a type ({@code IssueCustomField}, ...), {@code sorted} (by position). */
	public List<CustomField> customFields(String type) {
		return db.queryList(PreparedSql.of("select " + CF_COLUMNS + " from custom_fields cf where cf.type = ? order by cf.position, cf.id",
				type), MasterRepository::customField);
	}

	/** Redmine's {@code project.all_issue_custom_fields}: for all projects, or enabled in this one. Sorted. */
	public List<CustomField> issueCustomFields(long projectId) {
		return db.queryList(PreparedSql.of("select " + CF_COLUMNS + " from custom_fields cf where cf.type = ? and (cf.is_for_all = ?"
				+ " or cf.id in (select cfp.custom_field_id from custom_fields_projects cfp where cfp.project_id = ?))"
				+ " order by cf.position, cf.id", "IssueCustomField", true, projectId), MasterRepository::customField);
	}

	/** Redmine's {@code Issue#available_custom_fields}: the project's issue custom fields that the tracker has. */
	public List<CustomField> availableCustomFields(long projectId, long trackerId) {
		return db.queryList(PreparedSql.of("select " + CF_COLUMNS + " from custom_fields cf where cf.type = ? and (cf.is_for_all = ?"
				+ " or cf.id in (select cfp.custom_field_id from custom_fields_projects cfp where cfp.project_id = ?))"
				+ " and cf.id in (select cft.custom_field_id from custom_fields_trackers cft where cft.tracker_id = ?)"
				+ " order by cf.position, cf.id", "IssueCustomField", true, projectId, trackerId), MasterRepository::customField);
	}

	/** The roles that may see a custom field that is not visible to all ({@code custom_fields_roles}). */
	public Set<Long> customFieldRoleIds(long customFieldId) {
		return Set.copyOf(db.queryList(PreparedSql.of("select role_id from custom_fields_roles where custom_field_id = ?",
				customFieldId), r -> r.getLong(1)));
	}

	/** The custom field classes whose {@code visible_by?} also accepts the field's roles in the project. */
	private static final Set<String> ROLE_VISIBLE_TYPES = Set.of("IssueCustomField", "ProjectCustomField", "TimeEntryCustomField",
			"VersionCustomField");

	/**
	 * Redmine's {@code IssueCustomField#visible_by?(project, user)} (also Project, TimeEntry and Version custom fields): visible to all, or the user is
	 * an administrator, or has one of the field's roles in the project.
	 */
	public boolean visibleBy(CustomField cf, long projectId, AccessControl access) {
		if (cf.visible() || access.admin()) {
			return true;
		}
		if (!ROLE_VISIBLE_TYPES.contains(cf.type())) {
			return false;
		}
		Set<Long> roleIds = customFieldRoleIds(cf.id());
		return access.rolesInProject(projectId).stream().map(Role::id).anyMatch(roleIds::contains);
	}

	private static CustomField customField(Row r) throws SQLException {
		long id = r.getLong("id");
		return new CustomField(id, r.getString("type"), r.getString("name"), r.getString("field_format"),
				stringList(id, r.getString("possible_values")), r.getString("regexp"), r.getNullableInt("min_length"),
				r.getNullableInt("max_length"), r.getBoolean("is_required"), r.getBoolean("is_for_all"), r.getBoolean("is_filter"),
				r.getInt("position"), r.getBoolean("searchable"), r.getString("default_value"), r.getBoolean("editable"),
				r.getBoolean("visible"), r.getBoolean("multiple"), hash(id, r.getString("format_store")), r.getString("description"));
	}

	private static List<String> stringList(long id, String yaml) {
		if (yaml == null || yaml.isBlank()) {
			return List.of();
		}
		try {
			if (RubyYaml.load(yaml) instanceof List<?> list) {
				List<String> out = new ArrayList<>();
				list.forEach(x -> out.add(x == null ? "" : String.valueOf(x)));
				return List.copyOf(out);
			}
		} catch (UnsupportedYamlException e) {
			LOG.warn("custom_fields.possible_values of {} is not readable: {}", id, e.getMessage());
		}
		return List.of();
	}

	private static Map<String, Object> hash(long id, String yaml) {
		if (yaml == null || yaml.isBlank()) {
			return Map.of();
		}
		try {
			if (RubyYaml.load(yaml) instanceof Map<?, ?> m) {
				Map<String, Object> out = new LinkedHashMap<>();
				m.forEach((k, v) -> out.put(k instanceof RubySymbol s ? s.name() : String.valueOf(k), v));
				return java.util.Collections.unmodifiableMap(out);
			}
		} catch (UnsupportedYamlException e) {
			LOG.warn("custom_fields.format_store of {} is not readable: {}", id, e.getMessage());
		}
		return Map.of();
	}
}
