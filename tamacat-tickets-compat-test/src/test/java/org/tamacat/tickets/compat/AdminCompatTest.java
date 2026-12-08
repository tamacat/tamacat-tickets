/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.tamacat.tickets.admin.EnumerationAdmin;
import org.tamacat.tickets.admin.IssueStatusAdmin;
import org.tamacat.tickets.admin.RoleAdmin;
import org.tamacat.tickets.admin.TrackerAdmin;
import org.tamacat.tickets.admin.WorkflowAdmin;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;

/**
 * T-301 administration against Redmine 7.0.3 (golden master), stage 1: issue statuses, trackers,
 * roles, workflows (transitions, field permissions, copy) and enumerations. Each step runs the
 * same form parameters through Redmine's models (as its controllers do) and through ours, then
 * compares the outcome (saved / the attributes in error / refused) and the database changes.
 */
class AdminCompatTest {

	static final String HELPERS = """
			def tt_res(o)
			  o.save ? "saved #{o.id}" : "errors " + o.errors.attribute_names.map(&:to_s).sort.join(",")
			end
			def tt_status(id, attrs)
			  s = id ? IssueStatus.find(id) : IssueStatus.new
			  s.safe_attributes = attrs
			  tt_res(s)
			end
			def tt_status_delete(id)
			  IssueStatus.find(id).destroy
			  "deleted"
			rescue => e
			  "refused"
			end
			def tt_status_done_ratio
			  return "no" unless Issue.use_status_for_done_ratio?
			  IssueStatus.update_issue_done_ratios
			  "updated"
			end
			def tt_tracker(id, attrs, copy = nil)
			  t = id ? Tracker.find(id) : Tracker.new
			  t.safe_attributes = attrs
			  r = tt_res(t)
			  if r.start_with?("saved") && !id && copy.present? && (src = Tracker.find_by_id(copy))
			    t.copy_workflow_rules(src)
			  end
			  r
			rescue ActiveRecord::RecordNotFound
			  "notfound"
			end
			def tt_tracker_delete(id)
			  t = Tracker.find(id)
			  return "refused" unless t.issues.empty?
			  t.destroy
			  "deleted"
			end
			def tt_tracker_fields(h)
			  h.each do |tid, tp|
			    t = Tracker.find_by_id(tid)
			    next unless t
			    t.core_fields = tp["core_fields"]
			    t.custom_field_ids = tp["custom_field_ids"]
			    t.save
			  end
			  "ok"
			end
			def tt_role(id, attrs, copy = nil)
			  r = id ? Role.find(id) : Role.new
			  r.safe_attributes = attrs
			  res = tt_res(r)
			  if res.start_with?("saved") && !id && copy.present? && (src = Role.find_by_id(copy))
			    r.copy_workflow_rules(src)
			  end
			  res
			rescue ActiveRecord::RecordNotFound
			  "notfound"
			end
			def tt_role_delete(id)
			  Role.find(id).destroy
			  "deleted"
			rescue => e
			  "refused"
			end
			def tt_role_permissions(h)
			  Role.where(id: h.keys).each {|r| r.permissions = h[r.id.to_s]; r.save }
			  "ok"
			end
			def tt_wf_transitions(trackers, roles, transitions)
			  transitions = transitions.deep_dup
			  transitions.each_value {|n| n.each_value {|t| t.reject! {|rule, v| v == "no_change"} } }
			  WorkflowTransition.replace_transitions(Tracker.where(id: trackers).to_a, Role.where(id: roles).to_a, transitions)
			  "ok"
			end
			def tt_wf_permissions(trackers, roles, permissions)
			  permissions = permissions.deep_dup
			  permissions.each_value {|r| r.reject! {|f, v| v == "no_change"} }
			  WorkflowPermission.replace_permissions(Tracker.where(id: trackers).to_a, Role.where(id: roles).to_a, permissions)
			  "ok"
			end
			def tt_wf_copy(st, sr, tts, trs)
			  WorkflowRule.copy(st && Tracker.find(st), sr && Role.find(sr), Tracker.where(id: tts).to_a, Role.where(id: trs).to_a)
			  "ok"
			end
			def tt_enum(id, type, attrs)
			  attrs = attrs.slice("name", "active", "is_default", "position")
			  if id
			    e = Enumeration.find(id)
			    e.update(attrs) ? "saved #{e.id}" : "errors " + e.errors.attribute_names.map(&:to_s).sort.join(",")
			  else
			    e = Enumeration.new_subclass_instance(type)
			    return "notfound" unless e
			    e.attributes = attrs
			    tt_res(e)
			  end
			end
			def tt_enum_delete(id, to)
			  e = Enumeration.find(id)
			  if !e.in_use?
			    e.destroy
			  elsif to && (r = e.class.find_by_id(to))
			    e.destroy(r)
			  else
			    return "refused"
			  end
			  "deleted"
			end
			""";

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private interface Op {
		String run(RedmineDatabase db) throws Exception;
	}

	private String step(String name, String rubyCall, Op ours) {
		Compat.Run byRedmine = compat.redmineWithOutput(pair, HELPERS + "puts \"OUT:\" + " + rubyCall + "\n");
		String redmineOut = byRedmine.out().isEmpty() ? "(nothing)" : byRedmine.out().get(byRedmine.out().size() - 1);
		String[] result = new String[1];
		List<String> byTickets = compat.tickets(pair, db -> {
			try {
				result[0] = ours.run(db);
			} catch (ValidationException e) {
				result[0] = "errors " + String.join(",", new TreeSet<>(e.fieldErrors().keySet()));
			} catch (NotFoundException e) {
				result[0] = "notfound";
			} catch (RuntimeException e) {
				throw e;
			} catch (Exception e) {
				throw new IllegalStateException(e);
			}
		});
		if (!redmineOut.equals(result[0])) {
			differences.add(name + " result\n    redmine: " + redmineOut + "\n    tickets: " + result[0]);
		}
		if (!byRedmine.diff().equals(byTickets)) {
			differences.add(name + " changes\n    redmine: " + String.join("\n             ", byRedmine.diff())
					+ "\n    tickets: " + String.join("\n             ", byTickets));
		}
		return redmineOut;
	}

	private static String r(Object v) {
		return v == null ? "nil" : IssueEditCompatTest.ruby(v);
	}

	private static Map<String, Object> m(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	private static long id(String saved) {
		return Long.parseLong(saved.substring("saved ".length()));
	}

	private void status(String name, Long id, Map<String, Object> attrs) {
		step(name, "tt_status(" + (id == null ? "nil" : id) + ", " + r(attrs) + ")", db -> {
			IssueStatusAdmin a = new IssueStatusAdmin(db.database(), new SettingsRepository(db.database()));
			if (id == null) {
				return "saved " + a.create(attrs);
			}
			a.update(id, attrs);
			return "saved " + id;
		});
	}

	private String tracker(String name, Long id, Map<String, Object> attrs, Long copy) {
		return step(name, "tt_tracker(" + (id == null ? "nil" : id) + ", " + r(attrs) + ", " + (copy == null ? "nil" : copy) + ")", db -> {
			TrackerAdmin a = new TrackerAdmin(db.database());
			if (id == null) {
				return "saved " + a.create(attrs, copy);
			}
			a.update(id, attrs);
			return "saved " + id;
		});
	}

	private String role(String name, Long id, Map<String, Object> attrs, Long copy) {
		return step(name, "tt_role(" + (id == null ? "nil" : id) + ", " + r(attrs) + ", " + (copy == null ? "nil" : copy) + ")", db -> {
			RoleAdmin a = new RoleAdmin(db.database());
			if (id == null) {
				return "saved " + a.create(attrs, copy);
			}
			a.update(id, attrs);
			return "saved " + id;
		});
	}

	private String enumeration(String name, Long id, String type, Map<String, Object> attrs) {
		return step(name, "tt_enum(" + (id == null ? "nil" : id) + ", " + r(type) + ", " + r(attrs) + ")", db -> {
			EnumerationAdmin a = new EnumerationAdmin(db.database());
			if (id == null) {
				return "saved " + a.create(type, attrs);
			}
			a.update(id, attrs);
			return "saved " + id;
		});
	}

	private static String deleted(Runnable r) {
		try {
			r.run();
			return "deleted";
		} catch (ValidationException e) {
			return "refused";
		}
	}

	@Test
	void sameAdministrationAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("admin1");
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
		}
		statuses();
		trackers();
		roles();
		workflows();
		enumerations();
		assertEquals(List.of(), differences, differences.size() + " differences\n" + String.join("\n", differences));
	}

	private void statuses() {
		status("status blank", null, m("name", " ", "default_done_ratio", "101"));
		status("status too long", null, m("name", "x".repeat(31), "description", "d".repeat(256)));
		status("status taken", null, m("name", "New"));
		status("status taken case", null, m("name", "new", "is_closed", "1", "default_done_ratio", "30"));
		String created = step("status create", "tt_status(nil, " + r(m("name", "Review", "description", "check", "is_closed", "0",
				"default_done_ratio", "50", "position", "2")) + ")", db -> "saved " + new IssueStatusAdmin(db.database(),
						new SettingsRepository(db.database())).create(m("name", "Review", "description", "check", "is_closed", "0",
								"default_done_ratio", "50", "position", "2")));
		long review = id(created);
		status("status move", review, m("position", "5"));
		status("status rename", review, m("name", "Reviewed", "default_done_ratio", ""));
		status("status close (issues get closed_on)", 2L, m("is_closed", "1"));
		status("status ratio garbage", review, m("default_done_ratio", "abc"));
		step("status delete in use", "tt_status_delete(1)", db -> deleted(() -> new IssueStatusAdmin(db.database(),
				new SettingsRepository(db.database())).delete(1)));
		step("status delete", "tt_status_delete(" + review + ")", db -> deleted(() -> new IssueStatusAdmin(db.database(),
				new SettingsRepository(db.database())).delete(review)));
		step("done ratio off", "tt_status_done_ratio", db -> new IssueStatusAdmin(db.database(), new SettingsRepository(db.database()))
				.updateIssueDoneRatios() ? "updated" : "no");
		compat.sqlOnBoth(pair, "insert into settings (name, value, updated_on) values ('issue_done_ratio', 'issue_status', now())");
		status("status ratio", 1L, m("default_done_ratio", "20"));
		step("done ratio by status", "tt_status_done_ratio", db -> new IssueStatusAdmin(db.database(), new SettingsRepository(db.database()))
				.updateIssueDoneRatios() ? "updated" : "no");
	}

	private void trackers() {
		tracker("tracker blank", null, m("name", "", "default_status_id", ""), null);
		tracker("tracker missing status", null, m("name", "Task", "default_status_id", "999"), null);
		tracker("tracker taken", null, m("name", "Bug", "default_status_id", "1"), null);
		long task = id(tracker("tracker create with copy", null, m("name", "Task", "default_status_id", "1", "is_in_roadmap", "0",
				"core_fields", List.of("", "assigned_to_id", "due_date"), "custom_field_ids", List.of(""), "project_ids", List.of("", "1", "2"),
				"description", "small things", "position", "1"), 1L));
		tracker("tracker update ids with invalid", task, m("name", "", "project_ids", List.of("3")), null);
		tracker("tracker update ids unknown project", task, m("project_ids", List.of("9999")), null);
		tracker("tracker update", task, m("name", "Tasks", "private_by_default", "1", "position", "3", "core_fields", List.of("")), null);
		step("tracker fields", "tt_tracker_fields(" + r(m("1", m("core_fields", List.of("", "done_ratio", "estimated_hours"),
				"custom_field_ids", List.of("")), "" + task, m("core_fields", List.of("", "category_id")), "999", m())) + ")", db -> {
					Map<String, Map<String, ?>> h = new LinkedHashMap<>();
					h.put("1", m("core_fields", List.of("", "done_ratio", "estimated_hours"), "custom_field_ids", List.of("")));
					h.put("" + task, m("core_fields", List.of("", "category_id")));
					h.put("999", m());
					new TrackerAdmin(db.database()).updateFields(h);
					return "ok";
				});
		step("tracker delete in use", "tt_tracker_delete(1)", db -> deleted(() -> new TrackerAdmin(db.database()).delete(1)));
		step("tracker delete", "tt_tracker_delete(" + task + ")", db -> deleted(() -> new TrackerAdmin(db.database()).delete(task)));
	}

	private void roles() {
		role("role blank", null, m("name", "", "issues_visibility", "bad", "users_visibility", "x", "time_entries_visibility", "y"), null);
		role("role taken", null, m("name", "Manager"), null);
		long qa = id(role("role create", null, m("name", "QA", "assignable", "0", "issues_visibility", "own", "permissions",
				List.of("", "view_issues", "add_issues", "view_issues", "log_time"), "permissions_all_trackers", m("view_issues", "0",
						"add_issues", "1"), "permissions_tracker_ids", m("view_issues", List.of("", "1", "2"), "add_issues", List.of("")),
				"managed_role_ids", List.of("", "3"), "all_roles_managed", "0", "position", "2"), 4L));
		role("role plain", null, m("name", "Plain"), null);
		role("role update ids with invalid", qa, m("name", "", "managed_role_ids", List.of("4", "5")), null);
		role("role update", qa, m("name", "QA team", "permissions", List.of("view_issues"), "users_visibility", "all", "position", "1",
				"permissions_tracker_ids", m("view_issues", List.of("3"))), null);
		role("role clear permissions", qa, m("permissions", List.of("")), null);
		role("role same permissions", 3L, m("permissions", List.of("add_project")), null);
		step("role permissions", "tt_role_permissions(" + r(m("4", List.of("view_issues", "edit_issues"), "" + qa, List.of("log_time"),
				"999", List.of("x"))) + ")", db -> {
					Map<String, List<String>> h = new LinkedHashMap<>();
					h.put("4", List.of("view_issues", "edit_issues"));
					h.put("" + qa, List.of("log_time"));
					h.put("999", List.of("x"));
					new RoleAdmin(db.database()).updatePermissions(h);
					return "ok";
				});
		step("role delete builtin", "tt_role_delete(1)", db -> deleted(() -> new RoleAdmin(db.database()).delete(1)));
		step("role delete with members", "tt_role_delete(3)", db -> deleted(() -> new RoleAdmin(db.database()).delete(3)));
		step("role delete", "tt_role_delete(" + qa + ")", db -> deleted(() -> new RoleAdmin(db.database()).delete(qa)));
	}

	private void workflows() {
		Map<String, Object> transitions = m("0", m("1", m("always", "1"), "2", m("always", "1", "author", "1")),
				"1", m("2", m("always", "1", "assignee", "1", "author", "no_change"), "3", m("always", "0", "author", "1"),
						"999", m("always", "1")),
				"2", m("1", m("always", "0", "assignee", "0", "author", "0"), "3", m("assignee", "1")));
		step("transitions", "tt_wf_transitions([1, 2], [3, 4], " + r(transitions) + ")", db -> {
			new WorkflowAdmin(db.database()).replaceTransitions(List.of(1L, 2L), List.of(3L, 4L), cast(transitions));
			return "ok";
		});
		Map<String, Object> again = m("1", m("2", m("always", "0", "author", "0"), "3", m("author", "0")),
				"2", m("3", m("assignee", "1", "author", "1")));
		step("transitions again", "tt_wf_transitions([1], [3], " + r(again) + ")", db -> {
			new WorkflowAdmin(db.database()).replaceTransitions(List.of(1L), List.of(3L), cast(again));
			return "ok";
		});
		Map<String, Object> perms = m("1", m("assigned_to_id", "required", "due_date", "readonly", "subject", "no_change", "bogus", "readonly",
				"2", "required", "estimated_hours", "other"), "2", m("assigned_to_id", "readonly"), "999", m("due_date", "readonly"));
		step("field permissions", "tt_wf_permissions([1, 2], [3], " + r(perms) + ")", db -> {
			new WorkflowAdmin(db.database()).replacePermissions(List.of(1L, 2L), List.of(3L), cast2(perms));
			return "ok";
		});
		Map<String, Object> perms2 = m("1", m("assigned_to_id", "", "due_date", "required"));
		step("field permissions again", "tt_wf_permissions([1], [3], " + r(perms2) + ")", db -> {
			new WorkflowAdmin(db.database()).replacePermissions(List.of(1L), List.of(3L), cast2(perms2));
			return "ok";
		});
		step("copy tracker to trackers", "tt_wf_copy(1, nil, [2, 3], [3, 4])", db -> {
			new WorkflowAdmin(db.database()).copy(1L, null, List.of(2L, 3L), List.of(3L, 4L));
			return "ok";
		});
		step("copy role to all", "tt_wf_copy(nil, 3, [], [])", db -> {
			new WorkflowAdmin(db.database()).copy(null, 3L, List.of(), List.of());
			return "ok";
		});
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Map<String, Map<String, String>>> cast(Map<String, Object> m) {
		return (Map<String, Map<String, Map<String, String>>>) (Map<?, ?>) m;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Map<String, String>> cast2(Map<String, Object> m) {
		return (Map<String, Map<String, String>>) (Map<?, ?>) m;
	}

	private void enumerations() {
		enumeration("enum unknown type", null, "Bogus", m("name", "x"));
		enumeration("enum blank", null, "IssuePriority", m("name", ""));
		enumeration("enum too long", null, "DocumentCategory", m("name", "x".repeat(31)));
		String low = step("first priority name", "IssuePriority.order(:position).first.name", db -> new EnumerationAdmin(db.database())
				.list("IssuePriority").get(0).name());
		enumeration("enum taken", null, "IssuePriority", m("name", low));
		enumeration("enum same name other type", null, "TimeEntryActivity", m("name", low));
		long p = id(enumeration("priority create default", null, "IssuePriority", m("name", "Trivial", "is_default", "1", "position", "1")));
		enumeration("priority move", p, null, m("position", "4"));
		enumeration("priority deactivate", p, null, m("active", "0"));
		enumeration("priority rename", p, null, m("name", "Minor"));
		long cat = id(enumeration("category create", null, "DocumentCategory", m("name", "Specs", "active", "1")));
		step("priority delete in use", "tt_enum_delete(1, nil)", db -> deleted(() -> new EnumerationAdmin(db.database()).delete(1, null)));
		step("priority delete with reassign", "tt_enum_delete(1, " + p + ")", db -> deleted(() -> new EnumerationAdmin(db.database())
				.delete(1, p)));
		step("priority delete unused", "tt_enum_delete(" + p + ", nil)", db -> deleted(() -> new EnumerationAdmin(db.database())
				.delete(p, null)));
		step("category delete", "tt_enum_delete(" + cat + ", nil)", db -> deleted(() -> new EnumerationAdmin(db.database())
				.delete(cat, null)));
	}
}
