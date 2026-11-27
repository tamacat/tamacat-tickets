/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.project;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.master.Masters.Tracker;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.setting.SettingsRepository;

/**
 * The project overview (Redmine's {@code ProjectsController#show}, T-103): members by role,
 * visible subprojects, and the issue counts per tracker of the project (and its subprojects when
 * {@code display_subprojects_issues} is on), counting only issues and trackers the user may see.
 * Time totals come with time tracking (T-203), news with P5.
 */
public final class ProjectOverviewService {

	/** A principal (user or group) in the members box. */
	public record Principal(long id, String name, boolean group) {
	}

	/** One role and its members ({@code principals_by_role}). */
	public record RoleMembers(long roleId, String roleName, List<Principal> principals) {
	}

	/** Issue counts of one tracker. */
	public record TrackerCount(Tracker tracker, long open, long total) {
		public long closed() {
			return total - open;
		}
	}

	public record Overview(Project project, List<Project> ancestors, List<Project> subprojects, List<RoleMembers> members,
			List<TrackerCount> issues, boolean withSubprojects) {
	}

	private final Database db;
	private final ProjectRepository projects;
	private final SettingsRepository settings;

	public ProjectOverviewService(Database db, SettingsRepository settings) {
		this.db = Objects.requireNonNull(db, "db");
		this.projects = new ProjectRepository(db);
		this.settings = Objects.requireNonNull(settings, "settings");
	}

	/**
	 * The project the user may see ({@code view_project}), by identifier or id.
	 *
	 * @throws NotFoundException  no such project
	 * @throws ForbiddenException the user may not see it (private, archived, ...), as Redmine answers 403
	 */
	public Project visibleProject(String key, AccessControl access) {
		Project p = projects.find(key).orElseThrow(() -> new NotFoundException("project " + key));
		if (!access.allowedTo("view_project", p.id())) {
			throw new ForbiddenException();
		}
		return p;
	}

	public Overview overview(String key, AccessControl access) {
		Project p = visibleProject(key, access);
		boolean withSubprojects = settings.getInt("display_subprojects_issues", 1) == 1;
		return new Overview(p, projects.ancestors(p), projects.visibleChildren(p, access), members(p), issueCounts(p, access,
				withSubprojects), withSubprojects);
	}

	/** Redmine's {@code principals_by_role}: active principals' roles; roles by position, principals by name. */
	List<RoleMembers> members(Project p) {
		Map<Long, RoleMembers> byRole = new LinkedHashMap<>();
		db.queryList(PreparedSql.of("select r.id role_id, r.name role_name, r.position, u.id user_id, u.type, u.firstname,"
				+ " u.lastname, u.login from members m join users u on u.id = m.user_id join member_roles mr on mr.member_id = m.id"
				+ " join roles r on r.id = mr.role_id where m.project_id = ? and u.status = ? order by r.position, r.id, m.id",
				p.id(), 1), r -> new Object[] { r.getLong("role_id"), r.getString("role_name"), r.getLong("user_id"),
						r.getString("type"), r.getString("firstname"), r.getString("lastname"), r.getString("login") })
				.forEach(row -> {
					long roleId = (Long) row[0];
					boolean group = !"User".equals(row[3]);
					String name = group ? nz(row[5]) : displayName(nz(row[4]), nz(row[5]), nz(row[6]));
					RoleMembers rm = byRole.computeIfAbsent(roleId, k -> new RoleMembers(roleId, (String) row[1], new ArrayList<>()));
					Principal principal = new Principal((Long) row[2], name, group);
					if (!rm.principals().contains(principal)) {
						rm.principals().add(principal);
					}
				});
		List<RoleMembers> result = new ArrayList<>();
		for (RoleMembers rm : byRole.values()) {
			List<Principal> sorted = new ArrayList<>(rm.principals());
			sorted.sort(Comparator.comparing((Principal x) -> x.name().toLowerCase(Locale.ROOT)).thenComparing(Principal::id));
			result.add(new RoleMembers(rm.roleId(), rm.roleName(), List.copyOf(sorted)));
		}
		return result;
	}

	private static String nz(Object o) {
		return o == null ? "" : (String) o;
	}

	/** "Firstname Lastname" (the default {@code user_format}; others come with C-04). */
	private static String displayName(String first, String last, String login) {
		String n = (first + " " + last).strip();
		return n.isEmpty() ? login : n;
	}

	/**
	 * Per visible tracker ({@code rolled_up_trackers.visible}): open and total visible issues, in
	 * the project or its subtree. Trackers without issues are listed with zero counts.
	 */
	List<TrackerCount> issueCounts(Project p, AccessControl access, boolean withSubprojects) {
		SqlFragment scope = withSubprojects ? SqlFragment.of("projects.lft >= ? AND projects.rgt <= ?", p.lft(), p.rgt())
				: SqlFragment.of("projects.id = ?", p.id());
		List<Tracker> trackers = db.queryList(access.trackerVisibleCondition("t.id").and(scope).toSql(
				"select distinct t.id, t.name, t.description, t.position, t.is_in_roadmap, t.fields_bits, t.default_status_id,"
						+ " t.private_by_default from trackers t join projects_trackers pt on pt.tracker_id = t.id"
						+ " join projects on projects.id = pt.project_id join enabled_modules em on em.project_id = projects.id"
						+ " and em.name = 'issue_tracking' where projects.status <> " + AccessControl.PROJECT_ARCHIVED + " and")
				.append("order by t.position, t.id"),
				r -> new Tracker(r.getLong("id"), r.getString("name"), r.getString("description"), r.getInt("position"),
						r.getBoolean("is_in_roadmap"), r.getInt("fields_bits"), r.getNullableLong("default_status_id"),
						r.getBoolean("private_by_default")));
		Map<Long, long[]> counts = new LinkedHashMap<>();
		db.queryList(access.issueVisibleCondition().and(scope).toSql(
				"select issues.tracker_id, sum(case when s.is_closed <> 0 then 0 else 1 end) open_count, count(*) total"
						+ " from issues join projects on projects.id = issues.project_id"
						+ " join issue_statuses s on s.id = issues.status_id where").append("group by issues.tracker_id"),
				r -> new long[] { r.getLong(1), r.getLong(2), r.getLong(3) })
				.forEach(c -> counts.put(c[0], c));
		return trackers.stream().map(t -> {
			long[] c = counts.getOrDefault(t.id(), new long[] { t.id(), 0, 0 });
			return new TrackerCount(t, c[1], c[2]);
		}).toList();
	}
}
