/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.permission;

import java.util.ArrayList;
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
import org.tamacat.tickets.user.UserAccount;

/**
 * Redmine's permission model (DESIGN.md 5.1, COMPATIBILITY.md C-03), evaluated for one user:
 * roles from memberships (group and inherited memberships are stored by Redmine as the user's own
 * {@code members} rows), the built-in roles Non member / Anonymous on public projects (or the
 * roles given to the "Non member users" / "Anonymous users" groups there), project modules,
 * project status (archived: nothing; closed: read permissions only) and administrators.
 * <ul>
 * <li>{@link #allowedTo}: Redmine's {@code User#allowed_to?(permission, project)}</li>
 * <li>{@link #projectCondition}: Redmine's {@code Project.allowed_to_condition}, as SQL on {@code projects}</li>
 * <li>{@link #issueVisibleCondition}: Redmine's {@code Issue.visible_condition}, as SQL on {@code issues}
 * joined with {@code projects}: {@code issues_visibility}, private issues, per-tracker view permission</li>
 * </ul>
 * One instance per request: it reads the user's memberships and the roles once.
 */
public final class AccessControl {

	public static final int PROJECT_ACTIVE = 1;
	public static final int PROJECT_CLOSED = 5;
	public static final int PROJECT_ARCHIVED = 9;

	/** A project as far as permissions need it. */
	record ProjectInfo(long id, int status, boolean isPublic, Set<String> modules) {
	}

	private final Database db;
	private final PermissionCatalog catalog = PermissionCatalog.get();
	private final UserAccount user;
	/** users.id of the user, or of the AnonymousUser row. */
	private final Long userId;
	private final boolean loggedIn;
	private final Map<Long, Role> roles;
	private final Role builtinRole;
	/** GroupNonMember (signed in) or GroupAnonymous. */
	private final Long builtinGroupId;
	private final List<Long> groupIds;
	/** project -> role ids of the user's membership, for projects that are not archived. */
	private final Map<Long, Set<Long>> memberships;
	private final Map<Long, Optional<ProjectInfo>> projects = new HashMap<>();

	private AccessControl(Database db, UserAccount user) {
		this.db = Objects.requireNonNull(db, "db");
		this.user = user;
		this.loggedIn = user != null;
		this.userId = loggedIn ? Long.valueOf(user.id()) : idOfType("AnonymousUser");
		this.roles = new RoleRepository(db).findAll();
		int builtin = loggedIn ? Role.BUILTIN_NON_MEMBER : Role.BUILTIN_ANONYMOUS;
		this.builtinRole = roles.values().stream().filter(r -> r.builtin() == builtin).findFirst().orElse(null);
		this.builtinGroupId = idOfType(loggedIn ? "GroupNonMember" : "GroupAnonymous");
		this.groupIds = loggedIn ? db.queryList(PreparedSql.of("select group_id from groups_users where user_id = ? order by group_id",
				user.id()), r -> r.getLong(1)) : List.of();
		this.memberships = loggedIn ? loadMemberships(user.id()) : Map.of();
	}

	/** For a signed-in user. */
	public static AccessControl forUser(Database db, UserAccount user) {
		return new AccessControl(db, Objects.requireNonNull(user, "user"));
	}

	/** For an anonymous visitor. */
	public static AccessControl anonymous(Database db) {
		return new AccessControl(db, null);
	}

	private Long idOfType(String type) {
		return db.queryOne(PreparedSql.of("select id from users where type = ? order by id", type), r -> r.getLong(1)).orElse(null);
	}

	private Map<Long, Set<Long>> loadMemberships(long id) {
		Map<Long, Set<Long>> result = new LinkedHashMap<>();
		db.queryList(PreparedSql.of("select m.project_id, mr.role_id from members m join projects p on p.id = m.project_id"
				+ " left join member_roles mr on mr.member_id = m.id where m.user_id = ? and p.status <> ? order by m.project_id, mr.role_id",
				id, PROJECT_ARCHIVED), r -> new long[] { r.getLong(1), r.getLong(2) })
				.forEach(row -> {
					Set<Long> set = result.computeIfAbsent(row[0], k -> new LinkedHashSet<>());
					if (row[1] != 0) {
						set.add(row[1]);
					}
				});
		return result;
	}

	private Optional<ProjectInfo> project(long projectId) {
		return projects.computeIfAbsent(projectId, id -> db.queryOne(PreparedSql.of(
				"select id, status, is_public from projects where id = ?", id), r -> new long[] { r.getLong("id"), r.getInt("status"),
						r.getBoolean("is_public") ? 1 : 0 }).map(r -> new ProjectInfo(r[0], (int) r[1], r[2] == 1, Set.copyOf(db.queryList(
								PreparedSql.of("select name from enabled_modules where project_id = ?", id), x -> x.getString(1))))));
	}

	public boolean admin() {
		return user != null && user.admin();
	}

	/** Redmine's {@code roles_for_project}. */
	List<Role> rolesForProject(ProjectInfo p) {
		if (p.status() == PROJECT_ARCHIVED) {
			return List.of();
		}
		Set<Long> member = memberships.get(p.id());
		if (member != null) {
			return member.stream().map(roles::get).filter(Objects::nonNull).toList();
		}
		if (p.isPublic() && builtinRole != null) {
			// roles given to the "Non member users" / "Anonymous users" group in this project replace the built-in role
			String groupType = builtinRole.anonymous() ? "GroupAnonymous" : "GroupNonMember";
			List<Long> overrides = db.queryList(PreparedSql.of("select mr.role_id from members m join users u on u.id = m.user_id"
					+ " join member_roles mr on mr.member_id = m.id where m.project_id = ? and u.type = ? order by mr.role_id",
					p.id(), groupType), r -> r.getLong(1));
			boolean overridden = db.queryOne(PreparedSql.of("select count(*) from members m join users u on u.id = m.user_id"
					+ " where m.project_id = ? and u.type = ?", p.id(), groupType), r -> r.getInt(1)).orElse(0) > 0;
			return overridden ? overrides.stream().distinct().map(roles::get).filter(Objects::nonNull).toList() : List.of(builtinRole);
		}
		return List.of();
	}

	/** Projects where the user is a member (not archived): Redmine's {@code memberships.pluck(:project_id)}. */
	public List<Long> memberProjectIds() {
		return List.copyOf(memberships.keySet());
	}

	/** The user's roles in a project (Redmine's {@code roles_for_project}); empty for an unknown or archived project. */
	public List<Role> rolesInProject(long projectId) {
		return project(projectId).map(this::rolesForProject).orElse(List.of());
	}

	/** Redmine's {@code User#allowed_to?(permission, project)}. */
	public boolean allowedTo(String permission, long projectId) {
		Optional<ProjectInfo> found = project(projectId);
		if (found.isEmpty()) {
			return false;
		}
		ProjectInfo p = found.get();
		if (p.status() == PROJECT_ARCHIVED) {
			return false;
		}
		if (p.status() != PROJECT_ACTIVE && !catalog.isRead(permission)) {
			return false;
		}
		if (!catalog.projectPermissions(p.modules()).contains(permission)) {
			return false;
		}
		if (admin()) {
			return true;
		}
		return rolesForProject(p).stream().anyMatch(r -> (p.isPublic() || r.member()) && r.allowedTo(permission));
	}

	/** Redmine's {@code allowed_to?(permission, nil, global: true)}: in at least one project, or by the built-in role. */
	public boolean allowedToGlobally(String permission) {
		if (admin()) {
			return true;
		}
		Set<Long> ids = new LinkedHashSet<>();
		memberships.values().forEach(ids::addAll);
		if (ids.isEmpty() && builtinGroupId != null) {
			// Redmine's User#roles: without a membership role, the built-in group's roles in public projects
			ids.addAll(db.queryList(PreparedSql.of("select distinct mr.role_id from members m join projects p on p.id = m.project_id"
					+ " join member_roles mr on mr.member_id = m.id where p.status <> ? and p.is_public = ? and m.user_id = ?",
					PROJECT_ARCHIVED, true, builtinGroupId), r -> r.getLong(1)));
		}
		List<Role> all = new ArrayList<>(ids.stream().map(roles::get).filter(Objects::nonNull).toList());
		if (builtinRole != null) {
			all.add(builtinRole);
		}
		return all.stream().anyMatch(r -> r.allowedTo(permission));
	}

	/** Redmine's {@code Project.allowed_to_condition(user, permission)} on table {@code projects}. */
	public SqlFragment projectCondition(String permission) {
		return condition(permission, null, false);
	}

	/** As {@link #projectCondition(String)}; {@code skipPreCondition} leaves out the module check (Redmine's option). */
	public SqlFragment projectCondition(String permission, boolean skipPreCondition) {
		return condition(permission, null, skipPreCondition);
	}

	/** The users.id the conditions use for this user (the AnonymousUser row for a visitor), or null. */
	public Long userIdForConditions() {
		return userId;
	}

	/** Redmine's {@code Issue.visible_condition(user)}: on {@code issues} joined with {@code projects}. */
	public SqlFragment issueVisibleCondition() {
		return condition("view_issues", this::issueCondition, false);
	}

	/**
	 * Redmine's {@code TimeEntry.visible_condition(user)} on {@code time_entries} joined with
	 * {@code projects}: view_time_entries, and the role's {@code time_entries_visibility}
	 * ({@code all}, or {@code own}: the user's own entries).
	 */
	public SqlFragment timeEntryVisibleCondition() {
		return condition("view_time_entries", (Role role) -> switch (role.timeEntriesVisibility() == null ? "all" : role.timeEntriesVisibility()) {
			case "all" -> null;
			case "own" -> loggedIn ? SqlFragment.of("time_entries.user_id = ?", userId) : SqlFragment.of("1=0");
			default -> SqlFragment.of("1=0");
		}, false);
	}

	/** {@code TimeEntry#visible?}: an entry of {@code entryUserId} in a project. */
	public boolean timeEntryVisible(long projectId, Long entryUserId) {
		if (!allowedTo("view_time_entries", projectId)) {
			return false;
		}
		if (admin()) {
			return true;
		}
		Optional<ProjectInfo> found = project(projectId);
		if (found.isEmpty()) {
			return false;
		}
		ProjectInfo p = found.get();
		return rolesForProject(p).stream().filter(r -> (p.isPublic() || r.member()) && r.allowedTo("view_time_entries")).anyMatch(r -> {
			String v = r.timeEntriesVisibility() == null ? "all" : r.timeEntriesVisibility();
			return v.equals("all") || (v.equals("own") && loggedIn && entryUserId != null && entryUserId.equals(userId));
		});
	}

	/** {@code User#allowed_to_view_all_time_entries?}: view_time_entries by a role whose visibility is {@code all}. */
	public boolean allowedToViewAllTimeEntries(long projectId) {
		if (!allowedTo("view_time_entries", projectId)) {
			return false;
		}
		if (admin()) {
			return true;
		}
		Optional<ProjectInfo> found = project(projectId);
		if (found.isEmpty()) {
			return false;
		}
		ProjectInfo p = found.get();
		return rolesForProject(p).stream().filter(r -> (p.isPublic() || r.member()) && r.allowedTo("view_time_entries"))
				.anyMatch(r -> r.timeEntriesVisibility() == null || r.timeEntriesVisibility().equals("all"));
	}

	/**
	 * Redmine's {@code Tracker.visible(user)} as SQL on {@code projects} joined with the tracker's
	 * projects: the user may view issues there, and the role's view permission covers the tracker
	 * ({@code trackerColumn}).
	 */
	public SqlFragment trackerVisibleCondition(String trackerColumn) {
		return condition("view_issues", (Role role) -> {
			if (role.permissionsAllTrackers("view_issues")) {
				return null;
			}
			List<Long> ids = role.permissionsTrackerIds("view_issues");
			return ids.isEmpty() ? SqlFragment.of("1=0") : SqlFragment.in(trackerColumn, ids);
		}, false);
	}

	/** The visible issues' ids, in id order (for tests and simple lookups). */
	public List<Long> visibleIssueIds() {
		return db.queryList(issueVisibleCondition().toSql(
				"select issues.id from issues join projects on projects.id = issues.project_id where"
		).append("order by issues.id"), r -> r.getLong(1));
	}

	/** The projects with the permission, in id order. */
	public List<Long> allowedProjectIds(String permission) {
		return db.queryList(projectCondition(permission).toSql("select projects.id from projects where")
				.append("order by projects.id"), r -> r.getLong(1));
	}

	private SqlFragment condition(String permission, java.util.function.Function<Role, SqlFragment> perRole,
			boolean skipPreCondition) {
		Optional<PermissionCatalog.Permission> perm = catalog.find(permission);
		SqlFragment base = perm.isPresent() && perm.get().read()
				? SqlFragment.of("projects.status IN (?, ?)", PROJECT_ACTIVE, PROJECT_CLOSED)
				: SqlFragment.of("projects.status = ?", PROJECT_ACTIVE);
		if (!skipPreCondition && perm.isPresent() && perm.get().module() != null) {
			base = new SqlFragment(base.sql() + " AND EXISTS (SELECT 1 FROM enabled_modules em"
					+ " WHERE em.project_id = projects.id AND em.name = ?)", concat(base.args(), perm.get().module()));
		}
		if (admin()) {
			return base;
		}
		Map<Long, SqlFragment> byRole = new LinkedHashMap<>();
		if (builtinRole != null && builtinRole.allowedTo(permission)) {
			SqlFragment s = SqlFragment.of("projects.is_public = ?", true);
			if (userId != null) {
				List<Long> principals = new ArrayList<>();
				principals.add(userId);
				if (builtinGroupId != null) {
					principals.add(builtinGroupId);
				}
				SqlFragment in = SqlFragment.in("user_id", principals);
				s = new SqlFragment("(" + s.sql() + " AND projects.id NOT IN (SELECT project_id FROM members WHERE "
						+ in.sql() + "))", concat(s.args(), in.args().toArray()));
			}
			byRole.put(builtinRole.id(), s);
		}
		projectIdsByRole().forEach((roleId, projectIds) -> {
			Role r = roles.get(roleId);
			if (r != null && r.allowedTo(permission) && !projectIds.isEmpty()) {
				byRole.put(roleId, SqlFragment.in("projects.id", projectIds));
			}
		});
		if (perRole != null) {
			// a null part adds nothing for that role (Redmine's block returning nil)
			byRole.replaceAll((roleId, s) -> {
				SqlFragment extra = perRole.apply(roles.get(roleId));
				return extra == null ? s : s.and(extra);
			});
		}
		if (byRole.isEmpty()) {
			return SqlFragment.of("1=0");
		}
		return base.and(SqlFragment.join("OR", new ArrayList<>(byRole.values())));
	}

	/** Redmine's {@code project_ids_by_role}: the user's roles and those of the built-in group in public projects. */
	private Map<Long, List<Long>> projectIdsByRole() {
		Map<Long, List<Long>> result = new LinkedHashMap<>();
		if (userId == null) {
			return result;
		}
		List<long[]> rows = db.queryList(PreparedSql.of("select m.user_id, mr.role_id, m.project_id from members m"
				+ " join projects p on p.id = m.project_id join member_roles mr on mr.member_id = m.id"
				+ " where p.status <> ? and (m.user_id = ? or (p.is_public = ? and m.user_id = ?))"
				+ " order by m.id, mr.id", PROJECT_ARCHIVED, userId, true, builtinGroupId == null ? -1L : builtinGroupId),
				r -> new long[] { r.getLong(1), r.getLong(2), r.getLong(3) });
		for (long[] row : rows) {
			// the built-in group's roles do not count where the user is a member
			if (row[0] != userId && memberships.containsKey(row[2])) {
				continue;
			}
			List<Long> ids = result.computeIfAbsent(row[1], k -> new ArrayList<>());
			if (!ids.contains(row[2])) {
				ids.add(row[2]);
			}
		}
		return result;
	}

	/** The part of {@code Issue.visible_condition} that depends on the role. */
	private SqlFragment issueCondition(Role role) {
		SqlFragment sql;
		if (loggedIn) {
			List<Long> userIds = new ArrayList<>();
			userIds.add(userId);
			userIds.addAll(groupIds);
			SqlFragment assigned = SqlFragment.in("issues.assigned_to_id", userIds);
			sql = switch (role.issuesVisibility()) {
				case "all" -> SqlFragment.of("1=1");
				case "default" -> new SqlFragment("(issues.is_private = ? OR issues.author_id = ? OR " + assigned.sql() + ")",
						concat(List.of(false, userId), assigned.args().toArray()));
				case "own" -> new SqlFragment("(issues.author_id = ? OR " + assigned.sql() + ")",
						concat(List.of(userId), assigned.args().toArray()));
				default -> SqlFragment.of("1=0");
			};
		} else {
			sql = SqlFragment.of("(issues.is_private = ?)", false);
		}
		if (!role.permissionsAllTrackers("view_issues")) {
			List<Long> trackers = role.permissionsTrackerIds("view_issues");
			sql = trackers.isEmpty() ? SqlFragment.of("1=0") : sql.and(SqlFragment.in("issues.tracker_id", trackers));
		}
		return sql;
	}

	private static List<Object> concat(List<Object> list, Object... more) {
		List<Object> out = new ArrayList<>(list);
		out.addAll(List.of(more));
		return out;
	}
}
