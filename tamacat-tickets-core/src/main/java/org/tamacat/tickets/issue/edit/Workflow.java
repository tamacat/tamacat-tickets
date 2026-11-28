/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.edit;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.master.Masters.IssueStatus;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.Role;
import org.tamacat.tickets.permission.RoleRepository;
import org.tamacat.tickets.permission.SqlFragment;

/**
 * Redmine's workflow (DESIGN.md 5.2, C-05): the statuses a user may set
 * ({@code IssueStatus.new_statuses_allowed}) and the read-only / required fields
 * ({@code Issue#workflow_rule_by_attribute}) for the user's roles.
 */
public final class Workflow {

	public static final String READONLY = "readonly";
	public static final String REQUIRED = "required";

	private final Database db;

	public Workflow(Database db) {
		this.db = Objects.requireNonNull(db, "db");
	}

	/** Redmine's {@code roles_for_workflow}: all roles for an administrator; those that add or edit issues. */
	public List<Role> rolesForWorkflow(AccessControl access, long projectId) {
		List<Role> roles = access.admin() ? new ArrayList<>(new RoleRepository(db).findAll().values())
				: new ArrayList<>(access.rolesInProject(projectId));
		roles.removeIf(r -> !(r.hasPermission("add_issues") || r.hasPermission("edit_issues")));
		return roles;
	}

	/**
	 * {@code IssueStatus.new_statuses_allowed(status, roles, tracker, author, assignee)}: the new
	 * statuses of the transitions from {@code statusId} (0 for a new issue).
	 */
	public Set<Long> transitions(Long statusId, List<Role> roles, long trackerId, boolean author, boolean assignee) {
		if (roles.isEmpty()) {
			return Set.of();
		}
		SqlFragment who;
		if (author && assignee) {
			who = SqlFragment.of("1=1");
		} else if (author || assignee) {
			who = SqlFragment.of("(w.author = ? OR w.assignee = ?)", author, assignee);
		} else {
			who = SqlFragment.of("w.author = ? AND w.assignee = ?", false, false);
		}
		SqlFragment where = SqlFragment.join("AND", List.of(
				SqlFragment.of("w.type = ? AND w.old_status_id = ? AND w.tracker_id = ?", "WorkflowTransition",
						statusId == null ? 0L : statusId, trackerId),
				SqlFragment.in("w.role_id", roles.stream().map(Role::id).toList()), who));
		return new LinkedHashSet<>(db.queryList(where.toSql("select distinct w.new_status_id from workflows w where"),
				r -> r.getLong(1)));
	}

	/**
	 * {@code workflow_rule_by_attribute}: field name (or custom field id) to "readonly" or
	 * "required" when every role has a rule for it; differing rules make it required.
	 */
	public Map<String, String> rules(List<Role> roles, long trackerId, long statusId) {
		if (roles.isEmpty()) {
			return Map.of();
		}
		Map<String, Map<Long, String>> rules = new LinkedHashMap<>();
		db.queryList(SqlFragment.join("AND", List.of(
				SqlFragment.of("type = ? AND tracker_id = ? AND old_status_id = ?", "WorkflowPermission", trackerId, statusId),
				SqlFragment.in("role_id", roles.stream().map(Role::id).toList())))
				.toSql("select field_name, role_id, rule from workflows where").append("order by id"),
				r -> new String[] { r.getString(1), String.valueOf(r.getLong(2)), r.getString(3) })
				.forEach(x -> rules.computeIfAbsent(x[0], k -> new HashMap<>()).put(Long.parseLong(x[1]), x[2]));
		if (rules.isEmpty()) {
			return Map.of();
		}
		// custom fields visible to some roles only are read-only for the others
		Map<Long, List<Long>> fieldsWithRoles = new LinkedHashMap<>();
		db.queryList(PreparedSql.of("select cf.id, cfr.role_id from custom_fields cf join custom_fields_roles cfr"
				+ " on cfr.custom_field_id = cf.id where cf.type = ? and cf.visible = ?", "IssueCustomField", false),
				r -> new long[] { r.getLong(1), r.getLong(2) })
				.forEach(x -> fieldsWithRoles.computeIfAbsent(x[0], k -> new ArrayList<>()).add(x[1]));
		for (Role role : roles) {
			fieldsWithRoles.forEach((fieldId, roleIds) -> {
				if (!roleIds.contains(role.id())) {
					rules.computeIfAbsent(String.valueOf(fieldId), k -> new HashMap<>()).put(role.id(), READONLY);
				}
			});
		}
		Map<String, String> result = new LinkedHashMap<>();
		rules.forEach((attr, byRole) -> {
			if (byRole.size() < roles.size()) {
				return;
			}
			Set<String> uniq = new LinkedHashSet<>(byRole.values());
			result.put(attr, uniq.size() == 1 ? uniq.iterator().next() : REQUIRED);
		});
		return result;
	}

	/** Sorts statuses by position (IssueStatus#<=>). */
	static List<IssueStatus> sorted(List<IssueStatus> all, Set<Long> ids) {
		return all.stream().filter(s -> ids.contains(s.id())).sorted((a, b) -> Integer.compare(a.position(), b.position())).toList();
	}
}
