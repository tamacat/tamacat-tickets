/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.admin;

import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.permission.PermissionCatalog;
import org.tamacat.tickets.permission.PermissionCatalog.Permission;
import org.tamacat.tickets.permission.PermissionCatalog.Require;
import org.tamacat.tickets.yaml.RubySymbol;
import org.tamacat.tickets.yaml.RubyYaml;
import org.tamacat.tickets.yaml.UnsupportedYamlException;

/**
 * Roles (T-301, Redmine's {@code RolesController} and {@code Role}): name (required, unique,
 * 255), assignable, the visibility of issues, users and time entries, the roles it may manage,
 * the permissions (YAML of symbols) and their tracker limits ({@code settings}), the default
 * time entry activity, position (by builtin). The managed roles of an existing role are written
 * at once, as Rails does for {@code *_ids=}. Builtin roles and roles with members cannot be deleted.
 */
public final class RoleAdmin {

	private static final Positioned POSITIONED = new Positioned("roles", "builtin");
	private static final Pattern SYMBOL = Pattern.compile(":([a-z0-9_]+)");
	private static final String COLUMNS = "id, name, position, assignable, builtin, permissions, issues_visibility, users_visibility,"
			+ " time_entries_visibility, all_roles_managed, settings, default_time_entry_activity_id";
	public static final List<String> ISSUES_VISIBILITY = List.of("all", "default", "own");
	public static final List<String> USERS_VISIBILITY = List.of("all", "members_of_visible_projects");
	public static final List<String> TIME_ENTRIES_VISIBILITY = List.of("all", "own");

	/**
	 * A row of {@code roles}. {@code settings} is the parsed store (a map, empty when null);
	 * {@code permissionsAllTrackers} and {@code permissionsTrackerIds} come from it.
	 */
	public record RoleRow(long id, String name, Integer position, Boolean assignable, int builtin, List<String> permissions,
			String issuesVisibility, String usersVisibility, String timeEntriesVisibility, boolean allRolesManaged,
			Map<String, String> permissionsAllTrackers, Map<String, List<String>> permissionsTrackerIds, Long defaultTimeEntryActivityId,
			List<Long> managedRoleIds, String rawPermissions, String rawSettings) {
	}

	private final Database db;

	public RoleAdmin(Database db) {
		this.db = Objects.requireNonNull(db, "db");
	}

	/** Role::PermissionsAttributeCoder.load: every ":name" of the text. */
	public static List<String> permissions(String yaml) {
		List<String> out = new ArrayList<>();
		if (yaml != null) {
			Matcher m = SYMBOL.matcher(yaml);
			while (m.find()) {
				out.add(m.group(1));
			}
		}
		return out;
	}

	/** Role.sorted (builtin, position). */
	public List<RoleRow> list() {
		return db.queryList(PreparedSql.of("select " + COLUMNS + " from roles order by builtin, position"), r -> map(db, r));
	}

	public RoleRow find(long id) {
		return find(db, id).orElseThrow(() -> new NotFoundException("role " + id));
	}

	private static java.util.Optional<RoleRow> find(SqlOperations db, long id) {
		return db.queryOne(PreparedSql.of("select " + COLUMNS + " from roles where id = ?", id), r -> map(null, r))
				.map(r -> withManaged(db, r));
	}

	private static RoleRow withManaged(SqlOperations db, RoleRow r) {
		return new RoleRow(r.id(), r.name(), r.position(), r.assignable(), r.builtin(), r.permissions(), r.issuesVisibility(),
				r.usersVisibility(), r.timeEntriesVisibility(), r.allRolesManaged(), r.permissionsAllTrackers(), r.permissionsTrackerIds(),
				r.defaultTimeEntryActivityId(), managedRoleIds(db, r.id()), r.rawPermissions(), r.rawSettings());
	}

	private static List<Long> managedRoleIds(SqlOperations db, long id) {
		return db.queryList(PreparedSql.of("select managed_role_id from roles_managed_roles where role_id = ?", id), r -> r.getLong(1));
	}

	private static RoleRow map(SqlOperations db, org.tamacat.sql.Row r) throws java.sql.SQLException {
		String settings = r.getString("settings");
		Map<String, String> all = new LinkedHashMap<>();
		Map<String, List<String>> ids = new LinkedHashMap<>();
		readSettings(settings, all, ids);
		long id = r.getLong("id");
		Integer assignable = r.getNullableInt("assignable");
		return new RoleRow(id, r.getString("name"), r.getNullableInt("position"), assignable == null ? null : assignable != 0,
				r.getInt("builtin"), permissions(r.getString("permissions")), r.getString("issues_visibility"), r.getString("users_visibility"),
				r.getString("time_entries_visibility"), r.getBoolean("all_roles_managed"), all, ids, r.getNullableLong("default_time_entry_activity_id"),
				db == null ? List.of() : managedRoleIds(db, id), r.getString("permissions"), settings);
	}

	private static void readSettings(String settings, Map<String, String> all, Map<String, List<String>> ids) {
		if (settings == null || settings.isBlank()) {
			return;
		}
		try {
			if (RubyYaml.load(settings) instanceof Map<?, ?> s) {
				if (s.get("permissions_all_trackers") instanceof Map<?, ?> m) {
					m.forEach((k, v) -> all.put(key(k), v == null ? null : String.valueOf(v)));
				}
				if (s.get("permissions_tracker_ids") instanceof Map<?, ?> m) {
					m.forEach((k, v) -> {
						List<String> l = new ArrayList<>();
						if (v instanceof List<?> list) {
							list.forEach(o -> l.add(String.valueOf(o)));
						}
						ids.put(key(k), l);
					});
				}
			}
		} catch (UnsupportedYamlException e) {
			// unreadable: as empty
		}
	}

	private static String key(Object k) {
		return k instanceof RubySymbol s ? s.name() : String.valueOf(k);
	}

	/** Role#setable_permissions: not public; members-only ones not for Non member, logged-in ones not for Anonymous. */
	public static List<Permission> setablePermissions(int builtin) {
		List<Permission> out = new ArrayList<>();
		for (Permission p : PermissionCatalog.get().all()) {
			if (p.isPublic() || builtin == 1 && p.require() == Require.MEMBER
					|| builtin == 2 && (p.require() == Require.LOGGEDIN || p.require() == Require.MEMBER)) {
				continue;
			}
			out.add(p);
		}
		return out;
	}

	/**
	 * {@code GET /roles/new[?copy=id]}: the permissions of Non member, or a copy of a role
	 * (without name, position, builtin) with its permissions and managed roles.
	 */
	public RoleRow newRole(Long copyFrom) {
		List<String> perms = db.queryOne(PreparedSql.of("select permissions from roles where builtin = 1"), r -> permissions(r.getString(1)))
				.orElse(List.of());
		RoleRow fresh = new RoleRow(0, null, null, true, 0, perms, "default", "members_of_visible_projects", "all", true, Map.of(), Map.of(), null,
				List.of(), null, null);
		if (copyFrom != null) {
			var src = find(db, copyFrom);
			if (src.isPresent()) {
				RoleRow s = src.get();
				return new RoleRow(0, null, null, s.assignable(), 0, s.permissions(), s.issuesVisibility(), s.usersVisibility(),
						s.timeEntriesVisibility(), s.allRolesManaged(), s.permissionsAllTrackers(), s.permissionsTrackerIds(),
						s.defaultTimeEntryActivityId(), s.managedRoleIds(), null, s.rawSettings());
			}
		}
		return fresh;
	}

	/** {@code POST /roles}: with {@code copy_workflow_from}, that role's workflow is copied. */
	public long create(Map<String, ?> params, Long copyWorkflowFrom) {
		return db.inTransaction(tx -> {
			long id = save(tx, null, new Attrs(params));
			if (copyWorkflowFrom != null && find(tx, copyWorkflowFrom).isPresent()) {
				WorkflowAdmin.copy(tx, null, copyWorkflowFrom, List.of(), List.of(id));
			}
			return id;
		});
	}

	public void update(long id, Map<String, ?> params) {
		find(id);
		Attrs p = new Attrs(params);
		db.inTransaction(tx -> {
			writeManaged(tx, id, p);
			return null;
		});
		db.inTransaction(tx -> save(tx, id, p));
	}

	private static void writeManaged(SqlOperations tx, long id, Attrs p) {
		if (!p.has("managed_role_ids")) {
			return;
		}
		List<Long> ids = TrackerAdmin.existing(tx, "roles", p.ids("managed_role_ids"));
		List<Long> current = managedRoleIds(tx, id);
		for (Long c : current) {
			if (!ids.contains(c)) {
				tx.update(PreparedSql.of("delete from roles_managed_roles where role_id = ? and managed_role_id = ?", id, c));
			}
		}
		for (Long i : ids) {
			if (!current.contains(i)) {
				tx.update(PreparedSql.of("insert into roles_managed_roles (role_id, managed_role_id) values (?, ?)", id, i));
			}
		}
	}

	private long save(SqlOperations tx, Long id, Attrs p) {
		RoleRow old = id == null ? null : find(tx, id).orElseThrow(() -> new NotFoundException("role " + id));
		String name = p.has("name") ? p.string("name") : old == null ? null : old.name();
		Boolean assignable = p.has("assignable") ? Attrs.asBool(p.raw("assignable")) : old == null ? Boolean.TRUE : old.assignable();
		Integer position = p.has("position") ? p.integer("position") : old == null ? null : old.position();
		String issues = p.has("issues_visibility") ? p.string("issues_visibility") : old == null ? "default" : old.issuesVisibility();
		String users = p.has("users_visibility") ? p.string("users_visibility") : old == null ? "members_of_visible_projects"
				: old.usersVisibility();
		String times = p.has("time_entries_visibility") ? p.string("time_entries_visibility") : old == null ? "all" : old.timeEntriesVisibility();
		Boolean allManaged = p.has("all_roles_managed") ? Attrs.asBool(p.raw("all_roles_managed")) : old == null ? Boolean.TRUE
				: old.allRolesManaged();
		Integer activity = p.has("default_time_entry_activity_id") ? p.integer("default_time_entry_activity_id")
				: old == null || old.defaultTimeEntryActivityId() == null ? null : old.defaultTimeEntryActivityId().intValue();
		// permissions: written only when changed (an unchanged list keeps the stored text)
		String permissionsYaml = old == null ? null : old.rawPermissions();
		if (p.has("permissions")) {
			LinkedHashSet<String> perms = new LinkedHashSet<>();
			for (String s : p.list("permissions")) {
				if (s != null && !s.isBlank()) {
					perms.add(s);
				}
			}
			List<String> list = List.copyOf(perms);
			if (!list.equals(old == null ? List.of() : old.permissions())) {
				permissionsYaml = dumpPermissions(list);
			}
		}
		String settingsYaml = old == null ? null : old.rawSettings();
		if (p.has("permissions_all_trackers") || p.has("permissions_tracker_ids")) {
			Map<String, String> all = null;
			Map<String, List<String>> ids = null;
			if (p.has("permissions_all_trackers")) {
				all = new LinkedHashMap<>();
				for (var e : p.map("permissions_all_trackers").entrySet()) {
					all.put(e.getKey(), e.getValue() == null ? null : String.valueOf(e.getValue()));
				}
			}
			if (p.has("permissions_tracker_ids")) {
				ids = new LinkedHashMap<>();
				for (var e : p.map("permissions_tracker_ids").entrySet()) {
					List<String> l = new ArrayList<>();
					if (e.getValue() instanceof List<?> list) {
						for (Object o : list) {
							if (o != null && !String.valueOf(o).isBlank()) {
								l.add(String.valueOf(o));
							}
						}
					} else if (e.getValue() != null && !String.valueOf(e.getValue()).isBlank()) {
						l.add(String.valueOf(e.getValue()));
					}
					ids.put(e.getKey(), l);
				}
			}
			settingsYaml = dumpSettings(settingsYaml, all, ids);
		}
		Checks c = new Checks();
		c.presence("name", name).unique(tx, "name", "roles", "name", name, id, null).maxLength("name", name, 255);
		if (old == null ? !"default".equals(issues) : !Objects.equals(issues, old.issuesVisibility())) {
			c.inclusion("issues_visibility", issues, ISSUES_VISIBILITY);
		}
		if (old == null ? !"members_of_visible_projects".equals(users) : !Objects.equals(users, old.usersVisibility())) {
			c.inclusion("users_visibility", users, USERS_VISIBILITY);
		}
		if (old == null ? !"all".equals(times) : !Objects.equals(times, old.timeEntriesVisibility())) {
			c.inclusion("time_entries_visibility", times, TIME_ENTRIES_VISIBILITY);
		}
		c.throwIfAny();
		int builtin = old == null ? 0 : old.builtin();
		Map<String, Object> scope = POSITIONED.scope(builtin);
		if (position == null) {
			position = POSITIONED.defaultPosition(tx, scope, id == null);
		}
		Object perm = permissionsYaml == null ? BindValue.ofNull(Types.VARCHAR) : permissionsYaml;
		Object sett = settingsYaml == null ? BindValue.ofNull(Types.VARCHAR) : settingsYaml;
		Object assign = assignable == null ? BindValue.ofNull(Types.TINYINT) : assignable;
		Object act = activity == null ? BindValue.ofNull(Types.INTEGER) : activity;
		// all_roles_managed is NOT NULL: nil is stored as false
		boolean arm = allManaged != null && allManaged;
		long rid;
		if (id == null) {
			rid = tx.insertAndGetKey(PreparedSql.of("insert into roles (name, position, assignable, builtin, permissions, issues_visibility,"
					+ " users_visibility, time_entries_visibility, all_roles_managed, settings, default_time_entry_activity_id)"
					+ " values (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?)", name, position, assign, perm, issues, users, times, arm, sett, act));
			writeManaged(tx, rid, p);
		} else {
			rid = id;
			tx.update(PreparedSql.of("update roles set name = ?, position = ?, assignable = ?, permissions = ?, issues_visibility = ?,"
					+ " users_visibility = ?, time_entries_visibility = ?, all_roles_managed = ?, settings = ?, default_time_entry_activity_id = ?"
					+ " where id = ?", name, position, assign, perm, issues, users, times, arm, sett, act, id));
		}
		POSITIONED.afterSave(tx, rid, id == null, scope, scope, old == null ? null : old.position(), position);
		return rid;
	}

	/** The YAML of the permissions; none is NULL (the coder's default value is not written). */
	static String dumpPermissions(List<String> perms) {
		if (perms.isEmpty()) {
			return null;
		}
		List<Object> syms = new ArrayList<>();
		perms.forEach(s -> syms.add(RubySymbol.of(s)));
		return RubyYaml.dump(syms);
	}

	/** The store with the accessors that were assigned replaced (null: not assigned), other keys kept. */
	private static String dumpSettings(String raw, Map<String, String> all, Map<String, List<String>> ids) {
		Map<Object, Object> store = new LinkedHashMap<>();
		if (raw != null && !raw.isBlank()) {
			try {
				if (RubyYaml.load(raw) instanceof Map<?, ?> m) {
					m.forEach((k, v) -> store.put(key(k), v));
				}
			} catch (UnsupportedYamlException e) {
				// replaced
			}
		}
		if (all != null) {
			store.put("permissions_all_trackers", new LinkedHashMap<Object, Object>(all));
		}
		if (ids != null) {
			Map<Object, Object> idMap = new LinkedHashMap<>();
			ids.forEach((k, v) -> idMap.put(k, new ArrayList<Object>(v)));
			store.put("permissions_tracker_ids", idMap);
		}
		return RubyYaml.dump(store);
	}

	/** {@code DELETE /roles/{id}}: refused for a builtin role or one with members (with their projects). */
	public void delete(long id) {
		RoleRow r = find(id);
		List<String> projects = db.queryList(PreparedSql.of("select distinct p.name, p.lft from projects p join members m on m.project_id = p.id"
				+ " join member_roles mr on mr.member_id = m.id where mr.role_id = ? order by p.lft", id), row -> row.getString(1));
		if (!projects.isEmpty()) {
			throw new ValidationException(Map.of("base", "error.role.inUse:" + String.join(", ", projects)));
		}
		if (r.builtin() != 0) {
			throw ValidationException.of("base", "error.role.builtin");
		}
		db.inTransaction(tx -> {
			tx.update(PreparedSql.of("delete from workflows where role_id = ?", id));
			tx.update(PreparedSql.of("delete from custom_fields_roles where role_id = ?", id));
			tx.update(PreparedSql.of("delete from roles_managed_roles where role_id = ?", id));
			tx.update(PreparedSql.of("delete from queries_roles where role_id = ?", id));
			tx.update(PreparedSql.of("delete from roles where id = ?", id));
			POSITIONED.afterDestroy(tx, id, POSITIONED.scope(r.builtin()), r.position());
			return null;
		});
	}

	/**
	 * {@code POST /roles/permissions}: role id → permissions, for each role given (an invalid
	 * role is not saved).
	 */
	public void updatePermissions(Map<String, List<String>> byRole) {
		byRole.forEach((k, v) -> {
			Integer i = Attrs.asInteger(k);
			if (i == null || find(db, i).isEmpty()) {
				return;
			}
			Map<String, Object> params = new LinkedHashMap<>();
			params.put("permissions", v == null ? List.of() : v);
			try {
				update(i, params);
			} catch (ValidationException e) {
				// role.save returns false
			}
		});
	}
}
