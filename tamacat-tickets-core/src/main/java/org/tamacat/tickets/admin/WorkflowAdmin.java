/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.admin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.master.Masters.Tracker;

/**
 * Workflows (T-301, Redmine's {@code WorkflowsController}, {@code WorkflowTransition},
 * {@code WorkflowPermission} and {@code WorkflowRule.copy}): the status transitions of trackers
 * and roles (always, for the author, for the assignee), the read-only and required fields by
 * status, and copying them. Only roles that may add or edit issues have workflows.
 */
public final class WorkflowAdmin {

	/** A workflows row. */
	public record Rule(long id, long trackerId, long oldStatusId, long newStatusId, long roleId, boolean assignee, boolean author, String type,
			String fieldName, String rule) {
	}

	/** A role in the workflow screens. */
	public record RoleRef(long id, String name, int builtin, int position) {
	}

	private final Database db;

	public WorkflowAdmin(Database db) {
		this.db = Objects.requireNonNull(db, "db");
	}

	/** Role.sorted.select(&:consider_workflow?): the roles that may add or edit issues. */
	public List<RoleRef> workflowRoles() {
		return db.queryList(PreparedSql.of("select id, name, builtin, position, permissions from roles order by builtin, position"), r -> {
			List<String> perms = RoleAdmin.permissions(r.getString("permissions"));
			return perms.contains("add_issues") || perms.contains("edit_issues")
					? new RoleRef(r.getLong("id"), r.getString("name"), r.getInt("builtin"), r.getInt("position")) : null;
		}).stream().filter(Objects::nonNull).toList();
	}

	/** {@code GET /workflows}: the number of transitions by tracker and role. */
	public Map<String, Long> counts() {
		Map<String, Long> m = new LinkedHashMap<>();
		db.queryList(PreparedSql.of("select tracker_id, role_id, count(*) from workflows where type = 'WorkflowTransition'"
				+ " group by tracker_id, role_id"), r -> m.put(r.getLong(1) + ":" + r.getLong(2), r.getLong(3)));
		return m;
	}

	/** The transitions (WorkflowTransition) of trackers and roles. */
	public List<Rule> transitions(List<Long> trackerIds, List<Long> roleIds) {
		return rules("WorkflowTransition", trackerIds, roleIds);
	}

	/** The field rules (WorkflowPermission) of trackers and roles. */
	public List<Rule> permissions(List<Long> trackerIds, List<Long> roleIds) {
		return rules("WorkflowPermission", trackerIds, roleIds);
	}

	private List<Rule> rules(String type, List<Long> trackerIds, List<Long> roleIds) {
		if (trackerIds.isEmpty() || roleIds.isEmpty()) {
			return List.of();
		}
		return db.queryList(PreparedSql.of("select id, tracker_id, old_status_id, new_status_id, role_id, assignee, author, type, field_name,"
				+ " rule from workflows where type = ? and tracker_id in (" + in(trackerIds) + ") and role_id in (" + in(roleIds) + ")"
				+ " order by id", type), WorkflowAdmin::map);
	}

	private static Rule map(org.tamacat.sql.Row r) throws java.sql.SQLException {
		return new Rule(r.getLong("id"), r.getLong("tracker_id"), r.getLong("old_status_id"), r.getLong("new_status_id"), r.getLong("role_id"),
				r.getBoolean("assignee"), r.getBoolean("author"), r.getString("type"), r.getString("field_name"), r.getString("rule"));
	}

	static String in(List<Long> ids) {
		StringBuilder sb = new StringBuilder();
		for (Long id : ids) {
			sb.append(sb.isEmpty() ? "" : ",").append(id.longValue());
		}
		return sb.isEmpty() ? "null" : sb.toString();
	}

	/**
	 * find_statuses: with {@code usedOnly}, the statuses the trackers' transitions use (all when
	 * none), else all statuses.
	 */
	public List<Long> statusIds(List<Long> trackerIds, boolean usedOnly) {
		if (!trackerIds.isEmpty() && usedOnly) {
			List<Long> roleIds = workflowRoles().stream().map(RoleRef::id).toList();
			if (!roleIds.isEmpty()) {
				List<Long> ids = db.queryList(PreparedSql.of("select id from issue_statuses where id in (select old_status_id from workflows"
						+ " where type = 'WorkflowTransition' and tracker_id in (" + in(trackerIds) + ") and role_id in (" + in(roleIds) + ")"
						+ " and old_status_id <> new_status_id union select new_status_id from workflows where type = 'WorkflowTransition'"
						+ " and tracker_id in (" + in(trackerIds) + ") and role_id in (" + in(roleIds) + ") and old_status_id <> new_status_id)"
						+ " order by position"), r -> r.getLong(1));
				if (!ids.isEmpty()) {
					return ids;
				}
			}
		}
		return db.queryList(PreparedSql.of("select id from issue_statuses order by position"), r -> r.getLong(1));
	}

	// ---- transitions -------------------------------------------------------------------------

	/**
	 * WorkflowTransition.replace_transitions: {@code transitions} is old status id (0 for a new
	 * issue) → new status id → rule ("always", "author", "assignee") → "1" / "0" ("no_change"
	 * left out). Rows of one tracker, role and status pair are kept to one per kind.
	 */
	public void replaceTransitions(List<Long> trackerIds, List<Long> roleIds, Map<String, Map<String, Map<String, String>>> transitions) {
		db.inTransaction(tx -> {
			Map<List<Long>, List<Rule>> byKey = new HashMap<>();
			for (Rule r : rulesIn(tx, "WorkflowTransition", trackerIds, roleIds)) {
				byKey.computeIfAbsent(List.of(r.oldStatusId(), r.newStatusId(), r.trackerId(), r.roleId()), k -> new ArrayList<>()).add(r);
			}
			transitions.forEach((oldKey, byNew) -> byNew.forEach((newKey, byRule) -> {
				long oldId = toI(oldKey);
				long newId = toI(newKey);
				byRule.forEach((rule, value) -> {
					for (long tracker : trackerIds) {
						for (long role : roleIds) {
							List<Long> key = List.of(oldId, newId, tracker, role);
							List<Rule> all = byKey.computeIfAbsent(key, k -> new ArrayList<>());
							List<Rule> w = all.stream().filter(r -> rule.equals("always") ? !r.author() && !r.assignee() : r.author() || r.assignee())
									.toList();
							for (int i = 1; i < w.size(); i++) {
								delete(tx, w.get(i));
								all.remove(w.get(i));
							}
							Rule one = w.isEmpty() ? null : w.get(0);
							if ("1".equals(value) || "true".equals(value)) {
								boolean author = one != null && one.author() || rule.equals("author");
								boolean assignee = one != null && one.assignee() || rule.equals("assignee");
								if (one == null && !statusExists(tx, newId)) {
									continue; // validates_presence_of :new_status
								}
								if (one == null) {
									long id = tx.insertAndGetKey(PreparedSql.of("insert into workflows (tracker_id, old_status_id, new_status_id, role_id,"
											+ " assignee, author, type) values (?, ?, ?, ?, ?, ?, 'WorkflowTransition')", tracker, oldId, newId, role,
											assignee, author));
									all.add(new Rule(id, tracker, oldId, newId, role, assignee, author, "WorkflowTransition", null, null));
								} else if (author != one.author() || assignee != one.assignee()) {
									tx.update(PreparedSql.of("update workflows set author = ?, assignee = ? where id = ?", author, assignee, one.id()));
									all.set(all.indexOf(one), new Rule(one.id(), tracker, oldId, newId, role, assignee, author, one.type(), null, null));
								}
							} else if (one != null) {
								if (rule.equals("author") && one.assignee() || rule.equals("assignee") && one.author()) {
									boolean author = rule.equals("author") ? false : one.author();
									boolean assignee = rule.equals("assignee") ? false : one.assignee();
									if (author != one.author() || assignee != one.assignee()) {
										tx.update(PreparedSql.of("update workflows set author = ?, assignee = ? where id = ?", author, assignee, one.id()));
										all.set(all.indexOf(one), new Rule(one.id(), tracker, oldId, newId, role, assignee, author, one.type(), null, null));
									}
								} else {
									delete(tx, one);
									all.remove(one);
								}
							}
						}
					}
				});
			}));
			return null;
		});
	}

	private static boolean statusExists(SqlOperations tx, long id) {
		return tx.queryOne(PreparedSql.of("select id from issue_statuses where id = ?", id), r -> r.getLong(1)).isPresent();
	}

	private static long toI(String s) {
		Integer i = Attrs.asInteger(s);
		return i == null ? 0 : i;
	}

	private static void delete(SqlOperations tx, Rule r) {
		tx.update(PreparedSql.of("delete from workflows where id = ?", r.id()));
	}

	private static List<Rule> rulesIn(SqlOperations tx, String type, List<Long> trackerIds, List<Long> roleIds) {
		if (trackerIds.isEmpty() || roleIds.isEmpty()) {
			return List.of();
		}
		return tx.queryList(PreparedSql.of("select id, tracker_id, old_status_id, new_status_id, role_id, assignee, author, type, field_name,"
				+ " rule from workflows where type = ? and tracker_id in (" + in(trackerIds) + ") and role_id in (" + in(roleIds) + ")"
				+ " order by id", type), WorkflowAdmin::map);
	}

	// ---- field permissions -------------------------------------------------------------------

	/** WorkflowPermission.rules_by_status_id: status id → field name → rules (one per tracker and role that has one). */
	public Map<Long, Map<String, List<String>>> rulesByStatusId(List<Long> trackerIds, List<Long> roleIds) {
		Map<Long, Map<String, List<String>>> m = new LinkedHashMap<>();
		for (Rule r : permissions(trackerIds, roleIds)) {
			m.computeIfAbsent(r.oldStatusId(), k -> new LinkedHashMap<>()).computeIfAbsent(r.fieldName(), k -> new ArrayList<>()).add(r.rule());
		}
		return m;
	}

	/**
	 * WorkflowPermission.replace_permissions: status id → field → "" (none), "readonly" or
	 * "required" ("no_change" left out). An invalid rule or field is not saved (create fails silently).
	 */
	public void replacePermissions(List<Long> trackerIds, List<Long> roleIds, Map<String, Map<String, String>> permissions) {
		db.inTransaction(tx -> {
			permissions.forEach((statusKey, byField) -> byField.forEach((field, rule) -> {
				Integer status = Attrs.asInteger(statusKey);
				tx.update(PreparedSql.of("delete from workflows where type = 'WorkflowPermission' and tracker_id in (" + in(trackerIds)
						+ ") and role_id in (" + in(roleIds) + ") and old_status_id " + (status == null ? "is null" : "= " + status)
						+ " and field_name = ?", field));
				if (rule != null && !rule.isBlank()) {
					boolean valid = (rule.equals("readonly") || rule.equals("required")) && status != null
							&& tx.queryOne(PreparedSql.of("select id from issue_statuses where id = ?", status), r -> r.getLong(1)).isPresent()
							&& (Tracker.CORE_FIELDS_UNDISABLABLE.contains(field) || Tracker.CORE_FIELDS.contains(field) || field.matches("\\d+"));
					if (valid) {
						for (long tracker : trackerIds) {
							for (long role : roleIds) {
								tx.insertAndGetKey(PreparedSql.of("insert into workflows (tracker_id, old_status_id, new_status_id, role_id, assignee,"
										+ " author, type, field_name, rule) values (?, ?, 0, ?, 0, 0, 'WorkflowPermission', ?, ?)", tracker, status, role,
										field, rule));
							}
						}
					}
				}
			}));
			return null;
		});
	}

	// ---- copy --------------------------------------------------------------------------------

	/**
	 * {@code POST /workflows/duplicate} (WorkflowRule.copy): the rules of the source tracker and/or
	 * role (null for "the target's own") replace those of each target tracker and role (all
	 * trackers / workflow roles when empty).
	 */
	public void copy(Long sourceTracker, Long sourceRole, List<Long> targetTrackers, List<Long> targetRoles) {
		db.inTransaction(tx -> {
			copy(tx, sourceTracker, sourceRole, targetTrackers, targetRoles);
			return null;
		});
	}

	static void copy(SqlOperations tx, Long sourceTracker, Long sourceRole, List<Long> targetTrackers, List<Long> targetRoles) {
		if (sourceTracker == null && sourceRole == null) {
			throw new IllegalArgumentException("source_tracker or source_role must be specified");
		}
		List<Long> trackers = targetTrackers.isEmpty()
				? tx.queryList(PreparedSql.of("select id from trackers order by position"), r -> r.getLong(1)) : targetTrackers;
		List<Long> roles = targetRoles;
		if (roles.isEmpty()) {
			roles = tx.queryList(PreparedSql.of("select id, permissions from roles order by id"), r -> {
				List<String> perms = RoleAdmin.permissions(r.getString(2));
				return perms.contains("add_issues") || perms.contains("edit_issues") ? r.getLong(1) : null;
			}).stream().filter(Objects::nonNull).toList();
		}
		for (long t : trackers) {
			for (long r : roles) {
				long st = sourceTracker == null ? t : sourceTracker;
				long sr = sourceRole == null ? r : sourceRole;
				if (st == t && sr == r) {
					continue;
				}
				tx.update(PreparedSql.of("delete from workflows where tracker_id = ? and role_id = ?", t, r));
				tx.update(PreparedSql.of("insert into workflows (tracker_id, role_id, old_status_id, new_status_id, author, assignee, field_name,"
						+ " `rule`, type) select ?, ?, old_status_id, new_status_id, author, assignee, field_name, `rule`, type from workflows"
						+ " where tracker_id = ? and role_id = ?", t, r, st, sr));
			}
		}
	}

}
