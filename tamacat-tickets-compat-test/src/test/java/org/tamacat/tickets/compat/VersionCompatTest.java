/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;
import org.tamacat.tickets.version.CategoryService;
import org.tamacat.tickets.version.VersionEditService;
import org.tamacat.tickets.version.VersionService;

/**
 * T-204 versions and categories against Redmine 7.0.3: the roadmap (shared versions, versions of
 * subprojects, completed versions, trackers, the related issues and the progress of the visible
 * issues), the version page (estimated / remaining / spent time, issues by criteria), creating,
 * updating (sharing narrowed: issues of other projects lose the version, with a journal) and
 * deleting versions, closing completed versions, and the categories (create, update, delete with
 * the issues cleared or reassigned).
 */
class VersionCompatTest {

	static final String SETUP = """
			User.current = User.find(1)
			pub = Project.find_by_identifier("pub")
			sub = Project.new(name: "pubsub", identifier: "pubsub", is_public: true, enabled_module_names: Redmine::AccessControl.available_project_modules.map(&:to_s), tracker_ids: Tracker.pluck(:id))
			sub.save!; sub.set_parent!(pub); sub.reload
			closed = IssueStatus.where(is_closed: true).order(:position).first
			cf = VersionCustomField.create!(name: "Note", field_format: "string", default_value: "n/a")
			mk = ->(p, name, attrs = {}) { Version.create!({project: p, name: name}.merge(attrs)) }
			v1 = mk.(pub, "1.0", effective_date: Date.new(2020, 1, 10))
			v2 = mk.(pub, "2.0", effective_date: Date.new(2099, 1, 1), sharing: "descendants")
			v3 = mk.(pub, "Beta")
			v4 = mk.(pub, "alpha")
			v5 = mk.(pub, "old", status: "closed")
			vs = mk.(sub, "sub-1", effective_date: Date.new(2099, 6, 1))
			vsys = mk.(Project.find_by_identifier("priv"), "sys", sharing: "system")
			c1 = IssueCategory.create!(project: pub, name: "UI", assigned_to: User.find_by_login("carol"))
			c2 = IssueCategory.create!(project: pub, name: "DB")
			is = Issue.where(project: pub).order(:id).to_a
			is[0].update_columns(fixed_version_id: v2.id, estimated_hours: 4, done_ratio: 50, category_id: c1.id)
			is[1].update_columns(fixed_version_id: v2.id, status_id: closed.id, estimated_hours: 2, category_id: c1.id)
			is[2].update_columns(fixed_version_id: v2.id, done_ratio: 20)
			is[3].update_columns(fixed_version_id: v1.id, status_id: closed.id)
			is[4].update_columns(fixed_version_id: v3.id, done_ratio: 100, category_id: c2.id)
			is[5].update_columns(fixed_version_id: vsys.id)
			is[6].update_columns(fixed_version_id: v2.id, assigned_to_id: User.find_by_login("carol").id, done_ratio: 30)
			si = Issue.new(project: sub, tracker_id: Tracker.order(:id).first.id, subject: "sub-issue", author: User.find(1), priority: IssuePriority.default || IssuePriority.first)
			si.save!(validate: false); si.update_columns(fixed_version_id: v2.id, estimated_hours: 1.5)
			ch = Issue.new(project: pub, tracker_id: Tracker.order(:id).first.id, subject: "child", author: User.find(1), priority: IssuePriority.default || IssuePriority.first, parent_issue_id: is[2].id)
			ch.save!(validate: false); ch.update_columns(estimated_hours: 3, fixed_version_id: v3.id)
			t = TimeEntry.new(project: pub, issue: is[0], user: User.find(1), author: User.find(1), hours: 2.5, activity: TimeEntryActivity.shared.active.first, spent_on: Date.new(2026, 1, 5))
			t.save!(validate: false)
			puts "OUT:#{[v1, v2, v3, v4, v5, vs, vsys, c1, c2, cf].map(&:id).join(",")}"
			""";

	static final String HELPERS = """
			require "active_support/testing/time_helpers"
			include ActiveSupport::Testing::TimeHelpers
			def tt_user(login) = (User.current = login ? User.find_by_login(login) : User.anonymous)
			def tt_errors(o) = "errors " + o.errors.attribute_names.map(&:to_s).uniq.sort.join(",")
			def tt_f(x) = x.to_f.round(4).to_s
			def tt_roadmap(login, ident, tracker_ids, completed, with_sub)
			  u = tt_user(login); project = Project.find_by_identifier(ident)
			  return "forbidden" unless u.allowed_to?(:view_issues, project)
			  trackers = project.trackers.sorted.to_a
			  sel = tracker_ids ? tracker_ids.map { |i| i.to_i.to_s } : trackers.select(&:is_in_roadmap?).map { |t| t.id.to_s }
			  ws = with_sub.nil? ? Setting.display_subprojects_issues? : with_sub
			  pids = ws ? project.self_and_descendants.pluck(:id) : [project.id]
			  vs = project.shared_versions.to_a
			  vs += project.rolled_up_versions.visible.to_a if ws
			  vs = vs.uniq.sort
			  done = []
			  unless completed
			    done = vs.select(&:completed?).reverse
			    vs -= done
			  end
			  by = {}
			  if sel.any? && vs.any?
			    by = Issue.visible.includes(:project, :tracker).where(tracker_id: sel, project_id: pids, fixed_version_id: vs.map(&:id)).order("#{Project.table_name}.lft, #{Tracker.table_name}.position, #{Issue.table_name}.id").group_by(&:fixed_version)
			  end
			  vs.reject! { |v| !pids.include?(v.project_id) && by[v].blank? }
			  (vs + done).each(&:completed?) # css_classes / the overview
			  vs.map { |v| f = v.visible_fixed_issues; "#{v.id}[#{(by[v] || []).map(&:id).join(",")}]#{f.count}/#{f.closed_count}/#{tt_f(f.closed_percent)}/#{tt_f(f.completed_percent)}" }.join(";") + " done:" + done.map(&:id).join(",")
			end
			def tt_show(login, id, criteria)
			  u = tt_user(login); v = Version.find_by(id: id)
			  return "notfound" unless v
			  return "forbidden" unless u.allowed_to?(:view_issues, v.project)
			  f = v.visible_fixed_issues
			  v.completed? # the overview
			  criteria = "tracker" unless VersionsHelper::STATUS_BY_CRITERIAS.include?(criteria)
			  sp = u.allowed_to_view_all_time_entries?(v.project) ? tt_f(v.spent_hours) : "-"
			  sb = "none"
			  if v.fixed_issues.exists?
			    h = Hash.new { |k, x| k[x] = [0, 0] }
			    f.group(criteria).count.each { |c, s| h[c][0] = s }
			    f.open.group(criteria).count.each { |c, s| h[c][1] = s }
			    keys = h.keys.sort { |a, b| a.nil? ? 1 : (b.nil? ? -1 : a <=> b) }
			    sb = keys.map { |k| "#{k}:#{h[k][0]}/#{h[k][1]}" }.join(",")
			  end
			  is = f.includes(:status, :tracker, :priority).reorder("#{Tracker.table_name}.position, #{Issue.table_name}.id").map(&:id).join(",")
			  "#{tt_f(f.estimated_hours)} #{tt_f(f.estimated_remaining_hours)} #{sp} #{sb} #{is}"
			end
			def tt_vsave(v, params)
			  a = params.dup
			  a.delete("sharing") unless v.allowed_sharings.include?(a["sharing"])
			  v.safe_attributes = a
			  v.save ? "saved" : tt_errors(v)
			end
			def tt_vcreate(login, ident, params)
			  u = tt_user(login); p = Project.find_by_identifier(ident)
			  return "forbidden" unless u.allowed_to?(:manage_versions, p)
			  tt_vsave(p.versions.build, params)
			end
			def tt_vupdate(login, id, params)
			  u = tt_user(login); v = Version.find_by(id: id)
			  return "notfound" unless v
			  return "forbidden" unless u.allowed_to?(:manage_versions, v.project)
			  tt_vsave(v, params)
			end
			def tt_vdestroy(login, id)
			  u = tt_user(login); v = Version.find_by(id: id)
			  return "notfound" unless v
			  return "forbidden" unless u.allowed_to?(:manage_versions, v.project)
			  return "undeletable" unless v.deletable?
			  v.destroy; "ok"
			end
			def tt_close(login, ident)
			  u = tt_user(login); p = Project.find_by_identifier(ident)
			  return "forbidden" unless u.allowed_to?(:manage_versions, p)
			  p.close_completed_versions; "ok"
			end
			def tt_ccreate(login, ident, params)
			  u = tt_user(login); p = Project.find_by_identifier(ident)
			  return "forbidden" unless u.allowed_to?(:manage_categories, p)
			  c = p.issue_categories.build; c.safe_attributes = params
			  c.save ? "saved" : tt_errors(c)
			end
			def tt_cupdate(login, id, params)
			  u = tt_user(login); c = IssueCategory.find_by(id: id)
			  return "notfound" unless c
			  return "forbidden" unless u.allowed_to?(:manage_categories, c.project)
			  c.safe_attributes = params
			  c.save ? "saved" : tt_errors(c)
			end
			def tt_cdestroy(login, id, todo, reassign)
			  u = tt_user(login); c = IssueCategory.find_by(id: id)
			  return "notfound" unless c
			  return "forbidden" unless u.allowed_to?(:manage_categories, c.project)
			  n = c.issues.size
			  return "inuse" unless n == 0 || todo
			  r = nil
			  r = c.project.issue_categories.find_by_id(reassign) if reassign && (todo == "reassign" || todo.blank?)
			  c.destroy(r); "ok"
			end
			""";

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private interface Op {
		String run(RedmineDatabase db, UserAccount user);
	}

	private static UserAccount user(RedmineDatabase db, String login) {
		return login == null ? null : new UserRepository(db.database()).findByLogin(login).orElseThrow();
	}

	private static AccessControl access(RedmineDatabase db, UserAccount u) {
		return u == null ? AccessControl.anonymous(db.database()) : AccessControl.forUser(db.database(), u);
	}

	private final List<String> outputs = new ArrayList<>();

	private void step(String name, String login, String ruby, Op ours) {
		Compat.Run byRedmine = compat.redmineWithOutput(pair, HELPERS + "travel_to(Time.now.change(usec: 0)) { puts \"OUT:\" + (" + ruby
				+ ").to_s }\n");
		String redmineOut = byRedmine.out().isEmpty() ? "(nothing)" : byRedmine.out().get(byRedmine.out().size() - 1);
		outputs.add(name + " => " + redmineOut);
		String[] result = new String[1];
		List<String> byTickets = compat.tickets(pair, db -> {
			try {
				result[0] = ours.run(db, user(db, login));
			} catch (ValidationException e) {
				result[0] = e.fieldErrors().containsKey("base") ? "undeletable"
						: "errors " + String.join(",", new TreeSet<>(e.fieldErrors().keySet().stream()
								.map(k -> k.startsWith("custom_field_values.") ? "custom_field_values" : k).toList()));
			} catch (ConflictException e) {
				result[0] = "inuse";
			} catch (ForbiddenException e) {
				result[0] = "forbidden";
			} catch (NotFoundException e) {
				result[0] = "notfound";
			}
		});
		if (!redmineOut.equals(result[0])) {
			differences.add(name + " result\n    redmine: " + redmineOut + "\n    tickets: " + result[0]);
		}
		if (!byRedmine.diff().equals(byTickets)) {
			differences.add(name + " changes\n    redmine: " + String.join("\n             ", byRedmine.diff())
					+ "\n    tickets: " + String.join("\n             ", byTickets));
		}
	}

	private static Map<String, Object> attrs(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	private static String rb(Object v) {
		return v == null ? "nil" : IssueEditCompatTest.ruby(v);
	}

	private static String f(double d) {
		return String.valueOf(Math.round(d * 10000) / 10000.0);
	}

	private static long projectId(RedmineDatabase db, String identifier) {
		return db.database().queryOne(PreparedSql.of("select id from projects where identifier = ?", identifier), r -> r.getLong(1))
				.orElseThrow();
	}

	private static VersionService versions(RedmineDatabase db) {
		return new VersionService(db.database(), new SettingsRepository(db.database()), Clock.systemUTC());
	}

	private static VersionEditService edit(RedmineDatabase db) {
		return new VersionEditService(db.database(), new SettingsRepository(db.database()), Clock.systemUTC());
	}

	private static CategoryService categories(RedmineDatabase db) {
		return new CategoryService(db.database(), new SettingsRepository(db.database()));
	}

	private void roadmap(String name, String login, String project, List<Long> trackers, boolean completed, Boolean withSub) {
		step(name, login, "tt_roadmap(" + rb(login) + ", " + rb(project) + ", " + (trackers == null ? "nil" : rb(trackers)) + ", " + completed
				+ ", " + (withSub == null ? "nil" : withSub) + ")", (db, u) -> {
					AccessControl a = access(db, u);
					VersionService.Roadmap r = versions(db).roadmap(projectId(db, project), trackers, withSub, completed, a, u);
					return r.versions().stream().map(v -> v.version().id() + "[" + r.issues().getOrDefault(v.version().id(), List.of()).stream()
							.map(i -> String.valueOf(i.id())).collect(Collectors.joining(",")) + "]" + v.progress().total() + "/"
							+ v.progress().closed() + "/" + f(v.progress().closedPercent()) + "/" + f(v.progress().completedPercent()))
							.collect(Collectors.joining(";")) + " done:"
							+ r.completedVersions().stream().map(v -> String.valueOf(v.version().id())).collect(Collectors.joining(","));
				});
	}

	private void show(String name, String login, long id, String criteria) {
		step(name, login, "tt_show(" + rb(login) + ", " + id + ", " + rb(criteria) + ")", (db, u) -> {
			VersionService.Detail d = versions(db).detail(id, criteria, access(db, u), u);
			String sb = d.statusBy() == null ? "none"
					: d.statusBy().stream().map(s -> (s.name() == null ? "" : s.name()) + ":" + s.total() + "/" + s.open())
							.collect(Collectors.joining(","));
			return f(d.estimatedHours()) + " " + f(d.estimatedRemainingHours()) + " " + (d.spentHours() == null ? "-" : f(d.spentHours()))
					+ " " + sb + " " + d.issues().stream().map(i -> String.valueOf(i.id())).collect(Collectors.joining(","));
		});
	}

	private void vcreate(String name, String login, String project, Map<String, Object> params) {
		step(name, login, "tt_vcreate(" + rb(login) + ", " + rb(project) + ", " + rb(params) + ")", (db, u) -> {
			edit(db).create(projectId(db, project), u, new LinkedHashMap<>(params));
			return "saved";
		});
	}

	private void vupdate(String name, String login, long id, Map<String, Object> params) {
		step(name, login, "tt_vupdate(" + rb(login) + ", " + id + ", " + rb(params) + ")", (db, u) -> {
			edit(db).update(id, u, new LinkedHashMap<>(params));
			return "saved";
		});
	}

	private void cupdate(String name, String login, long id, Map<String, Object> params) {
		step(name, login, "tt_cupdate(" + rb(login) + ", " + id + ", " + rb(params) + ")", (db, u) -> {
			categories(db).update(id, u, new LinkedHashMap<>(params));
			return "saved";
		});
	}

	private void ccreate(String name, String login, String project, Map<String, Object> params) {
		step(name, login, "tt_ccreate(" + rb(login) + ", " + rb(project) + ", " + rb(params) + ")", (db, u) -> {
			categories(db).create(projectId(db, project), u, new LinkedHashMap<>(params));
			return "saved";
		});
	}

	private void cdestroy(String name, String login, long id, String todo, Long reassign) {
		step(name, login, "tt_cdestroy(" + rb(login) + ", " + id + ", " + rb(todo) + ", " + (reassign == null ? "nil" : reassign) + ")",
				(db, u) -> {
					categories(db).destroy(id, u, todo, reassign);
					return "ok";
				});
	}

	@Test
	void sameVersionsAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("version");
		String ids = null;
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			compat.runner.run(db, "Setting.notified_events = []\nputs 'OUT:ok'");
			ids = compat.runner.run(db, SETUP).get(0);
		}
		long[] id = java.util.Arrays.stream(ids.split(",")).mapToLong(Long::parseLong).toArray();
		long v1 = id[0], v2 = id[1], v3 = id[2], v4 = id[3], v5 = id[4], vs = id[5], vsys = id[6], c1 = id[7], c2 = id[8], cf = id[9];
		long bug = 1;
		long feature = 2;

		// the roadmap
		roadmap("default trackers", "carol", "pub", null, false, null);
		roadmap("bug and feature", "carol", "pub", List.of(bug, feature), false, null);
		roadmap("completed versions too", "carol", "pub", List.of(bug, feature), true, null);
		roadmap("without subprojects", "carol", "pub", List.of(bug, feature), false, false);
		roadmap("non member", "bob", "pub", List.of(bug, feature), false, null);
		roadmap("anonymous", null, "pub", List.of(bug), true, null);
		roadmap("subproject", "carol", "pubsub", List.of(bug, feature), true, null);
		roadmap("tracker 0 only", "carol", "pub", List.of(0L), false, null);

		// the version page
		show("version 2.0 by tracker", "carol", v2, "tracker");
		show("by status", "carol", v2, "status");
		show("by assignee", "carol", v2, "assigned_to");
		show("by category", "carol", v2, "category");
		show("by author, non member", "bob", v2, "author");
		show("unknown criteria", "carol", v3, "xyz");
		show("no criteria", "carol", v3, null);
		show("no issues", "carol", v4, "priority");
		show("system version", "admin", vsys, "tracker");
		show("not visible", "dave", vs, "tracker");

		// creating and updating versions
		vcreate("create", "carol", "pub", attrs("name", "3.0", "description", "next", "effective_date", "2099-03-01", "sharing", "tree",
				"default_project_version", "1", "custom_field_values", attrs(String.valueOf(cf), "x")));
		vcreate("system sharing not allowed", "carol", "pub", attrs("name", "3.1", "sharing", "system"));
		vcreate("duplicate name", "carol", "pub", attrs("name", "2.0"));
		vcreate("name of another case", "carol", "pub", attrs("name", "BETA", "status", "locked"));
		vcreate("blank name, bad date", "carol", "pub", attrs("name", " ", "effective_date", "2099-02-30"));
		vcreate("too long", "carol", "pub", attrs("name", "n".repeat(61), "wiki_page_title", "w".repeat(256)));
		vcreate("bad status", "carol", "pub", attrs("name", "4.0", "status", "frozen"));
		vcreate("no permission", "dave", "pub", attrs("name", "x"));
		vcreate("system sharing as admin", "admin", "pub", attrs("name", "4.1", "sharing", "system", "due_date", "2099-04-01"));
		vupdate("rename", "carol", v4, attrs("name", "alpha2", "description", ""));
		vupdate("nothing changed", "carol", v4, attrs("name", "alpha2"));
		vupdate("narrow the sharing", "carol", v2, attrs("sharing", "none"));
		vupdate("default version", "carol", v3, attrs("default_project_version", "1", "status", "locked"));
		vupdate("other project", "carol", vsys, attrs("name", "x"));

		// deleting, closing
		step("delete a used version", "carol", "tt_vdestroy(\"carol\", " + v2 + ")", (db, u) -> {
			edit(db).destroy(v2, u);
			return "ok";
		});
		step("delete the default version", "carol", "tt_vdestroy(\"carol\", " + v4 + ")", (db, u) -> {
			edit(db).destroy(v4, u);
			return "ok";
		});
		step("delete a closed version", "carol", "tt_vdestroy(\"carol\", " + v5 + ")", (db, u) -> {
			edit(db).destroy(v5, u);
			return "ok";
		});
		step("close completed", "carol", "tt_close(\"carol\", \"pub\")", (db, u) -> {
			edit(db).closeCompleted(projectId(db, "pub"), u);
			return "ok";
		});
		roadmap("after the changes", "carol", "pub", List.of(bug, feature), false, null);

		// categories
		ccreate("create a category", "carol", "pub", attrs("name", "API", "assigned_to_id", userId("carol")));
		ccreate("duplicate category", "carol", "pub", attrs("name", "UI"));
		ccreate("other case", "carol", "pub", attrs("name", "ui"));
		ccreate("blank", "carol", "pub", attrs("name", ""));
		ccreate("no permission", "bob", "pub", attrs("name", "x"));
		cupdate("rename a category", "carol", c2, attrs("name", "Database", "assigned_to_id", ""));
		cupdate("rename to a taken name", "carol", c2, attrs("name", "UI"));
		cdestroy("delete a used category", "carol", c1, null, null);
		cdestroy("reassign", "carol", c1, "reassign", c2);
		cdestroy("nullify", "carol", c2, "nullify", null);
		assertEquals(List.of(), differences, differences.size() + " differences");
		outputs.forEach(System.out::println);
		assertTrue(outputs.stream().anyMatch(o -> o.startsWith("bug and feature => ") && o.contains(v2 + "[")), "roadmap lists 2.0");
		assertTrue(v1 > 0 && vs > 0);
	}

	private String userId(String login) {
		long[] id = new long[1];
		compat.tickets(pair, db -> id[0] = new UserRepository(db.database()).findByLogin(login).orElseThrow().id());
		return String.valueOf(id[0]);
	}
}
