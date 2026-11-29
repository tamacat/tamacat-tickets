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
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-206 bulk operations against Redmine 7.0.3: the context menu (the common statuses, trackers,
 * versions, assignees, categories, done ratios and custom field choices of the selected issues,
 * what may be edited and deleted), {@code bulk_update} (a journal per issue, blank values left
 * out, {@code none} clearing, an issue that does not validate left as it is) and {@code destroy}
 * (descendants, journals, time entries destroyed / nullified / reassigned, attachments, relations,
 * watchers, the nested set, the parent's derived values and its "subtask deleted" journal).
 */
class BulkCompatTest {

	static final String SETUP = """
			User.current = User.find(1)
			pub = Project.find_by_identifier("pub")
			carol = User.find_by_login("carol")
			trackers = Tracker.pluck(:id)
			sev = IssueCustomField.create!(name: "Sev", field_format: "list", possible_values: %w[a b c], is_for_all: true, tracker_ids: trackers)
			flag = IssueCustomField.create!(name: "Flag", field_format: "bool", is_for_all: true, tracker_ids: trackers)
			IssueCustomField.create!(name: "Text", field_format: "string", is_for_all: true, tracker_ids: trackers)
			v1 = Version.create!(project: pub, name: "1.0")
			Version.create!(project: pub, name: "old", status: "closed")
			vsys = Version.create!(project: Project.find_by_identifier("priv"), name: "sys", sharing: "system")
			c1 = IssueCategory.create!(project: pub, name: "UI")
			mk = ->(subj, parent = nil, attrs = {}) do
			  i = Issue.new({project: pub, tracker_id: trackers.first, subject: subj, author: User.find(1), priority: IssuePriority.default || IssuePriority.first, parent_issue_id: parent&.id}.merge(attrs))
			  i.save!; i.reload
			end
			par = mk.("parent")
			ch1 = mk.("child1", par, estimated_hours: 2, start_date: Date.new(2026, 1, 1), due_date: Date.new(2026, 1, 10))
			ch2 = mk.("child2", par, done_ratio: 50, start_date: Date.new(2026, 1, 5), due_date: Date.new(2026, 1, 20))
			gc = mk.("grandchild", ch2, estimated_hours: 3)
			is = Issue.where(project: pub, parent_id: nil).where.not(id: par.id).order(:id).to_a
			te = ->(issue, h) { t = TimeEntry.new(project: pub, issue: issue, user: User.find(1), author: User.find(1), hours: h, activity: TimeEntryActivity.shared.active.first, spent_on: Date.new(2026, 1, 5)); t.save!(validate: false) }
			te.(ch1, 2.0); te.(gc, 1.0); te.(is[1], 1.5)
			a = Attachment.new(container: gc, filename: "a.txt", disk_filename: "260101_bulk_a.txt", filesize: 1, author: User.find(1), digest: "0" * 64, content_type: "text/plain")
			a.save!(validate: false)
			ch2.reload; ch2.init_journal(User.find(1), "a note"); ch2.subject = "child2x"; ch2.save!
			IssueRelation.create!(issue_from: is[0], issue_to: ch2, relation_type: "relates")
			Watcher.create!(watchable: par, user: carol)
			Watcher.create!(watchable: is[0], user: carol)
			CustomValue.create!(customized: is[0], custom_field: sev, value: "a")
			# the lock versions depend on whether the saves above crossed a second: the same in both databases
			Issue.where(project_id: pub.id).update_all("lock_version = 1")
			puts "OUT:#{[par, ch1, ch2, gc, v1, vsys, c1, sev, flag].map(&:id).join(",")}"
			""";

	static final String HELPERS = """
			require "active_support/testing/time_helpers"
			include ActiveSupport::Testing::TimeHelpers
			def tt_user(login) = (User.current = login ? User.find_by_login(login) : User.anonymous)
			def tt_f(x) = x.to_f.round(4).to_s
			def tt_find(ids)
			  issues = Issue.find_with_preloads(ids)
			  return "notfound" if issues.empty?
			  return "forbidden" unless issues.all?(&:visible?)
			  issues
			end
			def tt_menu(login, ids)
			  u = tt_user(login)
			  issues = tt_find(ids)
			  return issues if issues.is_a?(String)
			  projects = issues.filter_map(&:project).uniq
			  project = projects.first if projects.size == 1
			  issue = issues.size == 1 ? issues.first : nil
			  edit = issues.all?(&:attributes_editable?)
			  st = issues.map(&:new_statuses_allowed_to).reduce(:&)
			  as = issues.map(&:assignable_users).reduce(:&)
			  tr = projects.map { |p| Issue.allowed_target_trackers(p) }.reduce(:&)
			  vs = projects.map { |p| p.shared_versions.open }.reduce(:&)
			  safe = issues.map(&:safe_attribute_names).reduce(:&)
			  pr = safe.include?("priority_id") ? IssuePriority.active.reverse.map(&:id) : []
			  vx = safe.include?("fixed_version_id") ? vs.sort.map(&:id) : []
			  ax = safe.include?("assigned_to_id") ? as.map(&:id) : []
			  me = safe.include?("assigned_to_id") && as.include?(u) ? 1 : 0
			  cat = safe.include?("category_id") && project ? project.issue_categories.map(&:id) : []
			  dr = safe.include?("done_ratio") && Issue.use_field_for_done_ratio? ? (0..100).step(Setting.issue_done_ratio_interval.to_i).to_a : []
			  cfs = []
			  if edit
			    issues.map(&:editable_custom_fields).reduce(:&).reject(&:multiple?).select { |f| f.format.bulk_edit_supported }.each do |f|
			      o = f.possible_values_options(projects)
			      cfs << "#{f.id}=#{o.map { |t, x| x || t }.join("|")}" if o.present?
			    end
			  end
			  w = u.logged? && Watcher.any_watched?(issues, u) ? 1 : 0
			  sel = issue ? [issue.status_id, issue.tracker_id, issue.priority_id, issue.fixed_version_id, issue.assigned_to_id, issue.category_id, issue.done_ratio].join(",") : "-"
			  all = Issue.self_and_descendants(issues).pluck(:id)
			  desc = issues.reject(&:leaf?).map { |i| i.descendants.ids }.flatten.uniq - issues.map(&:id)
			  "edit=#{edit ? 1 : 0} del=#{issues.all?(&:deletable?) ? 1 : 0} log=#{issue&.time_loggable? ? 1 : 0} st=#{st.map(&:id).join(",")}" \\
			    " tr=#{tr.map(&:id).join(",")} pr=#{pr.join(",")} pd=#{issues.any?(&:priority_derived?) ? 1 : 0} v=#{vx.join(",")}" \\
			    " as=#{ax.join(",")} me=#{me} cat=#{cat.join(",")} dr=#{dr.join(",")} dd=#{issues.any?(&:done_ratio_derived?) ? 1 : 0}" \\
			    " cf=#{cfs.join(";")} w=#{w} sel=#{sel} desc=#{desc.size} h=#{tt_f(TimeEntry.where(issue_id: all).sum(:hours))}"
			end
			def tt_bparams(h)
			  a = h.reject { |k, v| v.blank? }
			  a["custom_field_values"] = a["custom_field_values"].reject { |k, v| v.blank? } if a["custom_field_values"]
			  a.each_key { |k| a[k] = "" if a[k] == "none" }
			  if (c = a["custom_field_values"])
			    c.each_key { |k| c[k].is_a?(Array) ? (c[k] << "" if c[k].delete("__none__")) : (c[k] = "" if c[k] == "__none__") }
			  end
			  a
			end
			def tt_bulk(login, ids, params, notes)
			  u = tt_user(login)
			  issues = tt_find(ids)
			  return issues if issues.is_a?(String)
			  projects = issues.filter_map(&:project).uniq
			  return "forbidden" unless u.allowed_to?({controller: "issues", action: "bulk_update"}, projects)
			  issues.sort!
			  return "forbidden" unless issues.all?(&:attributes_editable?)
			  attrs = tt_bparams(params)
			  saved = []; unsaved = []
			  issues.each do |i|
			    i.reload
			    i.init_journal(u, notes)
			    i.safe_attributes = attrs
			    if i.save
			      saved << i.id
			    else
			      unsaved << "#{i.id}(#{i.errors.attribute_names.map(&:to_s).uniq.sort.join("/")})"
			    end
			  end
			  "saved #{saved.join(",")} unsaved #{unsaved.join(",")}"
			end
			def tt_destroy(login, ids, todo, reassign)
			  u = tt_user(login)
			  issues = tt_find(ids)
			  return issues if issues.is_a?(String)
			  projects = issues.filter_map(&:project).uniq
			  project = projects.first if projects.size == 1
			  return "forbidden" unless u.allowed_to?({controller: "issues", action: "destroy"}, projects)
			  return "forbidden" unless issues.all?(&:deletable?)
			  all = Issue.self_and_descendants(issues).pluck(:id)
			  te = TimeEntry.where(issue_id: all)
			  if te.sum(:hours).to_f > 0
			    case todo
			    when "destroy"
			    when "nullify"
			      return "errors issue_id" if Setting.timelog_required_fields.include?("issue_id")
			      te.update_all(issue_id: nil)
			    when "reassign"
			      r = project && project.issues.find_by_id(reassign)
			      return "errors reassign_to_id" if r.nil? || all.include?(r.id)
			      te.update_all(issue_id: r.id, project_id: r.project_id)
			    else
			      return "inuse"
			    end
			  end
			  issues.each do |i|
			    i.reload.destroy
			  rescue ActiveRecord::RecordNotFound
			  end
			  "ok"
			end
			""";

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();
	private final List<String> outputs = new ArrayList<>();

	private interface Op {
		String run(RedmineDatabase db, UserAccount user);
	}

	private static UserAccount user(RedmineDatabase db, String login) {
		return login == null ? null : new UserRepository(db.database()).findByLogin(login).orElseThrow();
	}

	private static IssueEditService service(RedmineDatabase db) {
		return new IssueEditService(db.database(), new SettingsRepository(db.database()), Clock.systemUTC());
	}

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
				result[0] = "errors " + String.join(",", new TreeSet<>(e.fieldErrors().keySet()));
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

	private static String rb(Object v) {
		return v == null ? "nil" : IssueEditCompatTest.ruby(v);
	}

	private static String join(List<?> l) {
		return l.stream().map(String::valueOf).collect(Collectors.joining(","));
	}

	private static String ids(List<IssueEditService.Option> l) {
		return l.stream().map(IssueEditService.Option::id).collect(Collectors.joining(","));
	}

	private static String f(double d) {
		return String.valueOf(Math.round(d * 10000) / 10000.0);
	}

	private void menu(String name, String login, List<Long> issues) {
		step(name, login, "tt_menu(" + rb(login) + ", " + rb(issues) + ")", (db, u) -> {
			IssueEditService.ContextMenu m = service(db).contextMenu(issues, u);
			Map<String, String> s = m.selected();
			String sel = s.isEmpty() ? "-"
					: String.join(",", List.of("status_id", "tracker_id", "priority_id", "fixed_version_id", "assigned_to_id", "category_id",
							"done_ratio").stream().map(k -> s.get(k) == null ? "" : s.get(k)).toList());
			return "edit=" + (m.canEdit() ? 1 : 0) + " del=" + (m.canDelete() ? 1 : 0) + " log=" + (m.canLogTime() ? 1 : 0) + " st="
					+ ids(m.statuses()) + " tr=" + ids(m.trackers()) + " pr=" + ids(m.priorities()) + " pd=" + (m.priorityDerived() ? 1 : 0)
					+ " v=" + join(m.versions().stream().map(IssueEditService.MenuVersion::id).toList()) + " as=" + ids(m.assignables())
					+ " me=" + (m.assignableMe() ? 1 : 0) + " cat=" + ids(m.categories()) + " dr=" + join(m.doneRatios()) + " dd="
					+ (m.doneRatioDerived() ? 1 : 0) + " cf=" + m.customFields().stream().map(c -> c.id() + "=" + c.options().stream()
							.map(IssueEditService.Option::id).collect(Collectors.joining("|"))).collect(Collectors.joining(";"))
					+ " w=" + (m.watched() ? 1 : 0) + " sel=" + sel + " desc=" + m.descendants() + " h=" + f(m.hours());
		});
	}

	private void bulk(String name, String login, List<Long> issues, Map<String, Object> params, String notes) {
		step(name, login, "tt_bulk(" + rb(login) + ", " + rb(issues) + ", " + rb(params) + ", " + rb(notes) + ")", (db, u) -> {
			IssueEditService.BulkResult r = service(db).bulkUpdate(issues, u, new LinkedHashMap<>(params), notes);
			return "saved " + join(r.saved()) + " unsaved " + r.unsaved().entrySet().stream().map(e -> e.getKey() + "(" + String.join("/",
					new TreeSet<>(e.getValue().keySet().stream().map(k -> k.startsWith("custom_field_values.") ? "custom_field_values" : k)
							.toList())) + ")").collect(Collectors.joining(","));
		});
	}

	private void destroy(String name, String login, List<Long> issues, String todo, Long reassign) {
		step(name, login, "tt_destroy(" + rb(login) + ", " + rb(issues) + ", " + rb(todo) + ", " + (reassign == null ? "nil" : reassign)
				+ ")", (db, u) -> {
					service(db).destroy(issues, u, todo, reassign == null ? null : String.valueOf(reassign));
					return "ok";
				});
	}

	private static Map<String, Object> attrs(Object... kv) {
		return IssueEditCompatTest.attrs(kv);
	}

	@Test
	void sameBulkOperationsAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("bulk");
		String out = null;
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			compat.runner.run(db, "Setting.notified_events = []\nputs 'OUT:ok'");
			out = compat.runner.run(db, SETUP).get(0);
		}
		long[] id = java.util.Arrays.stream(out.split(",")).mapToLong(Long::parseLong).toArray();
		long par = id[0], ch1 = id[1], ch2 = id[2], gc = id[3], v1 = id[4], vsys = id[5], c1 = id[6], sev = id[7], flag = id[8];
		List<Long> pub = issueIds("pub");
		List<Long> closed = issueIds("closed");
		List<Long> priv = issueIds("priv");
		long carolIssue = pub.get(6);
		long closedByCarol = closed.get(6);

		// the context menu
		menu("one issue", "carol", List.of(pub.get(0)));
		menu("two issues", "carol", List.of(pub.get(0), pub.get(2)));
		menu("a parent", "carol", List.of(par));
		menu("parent and child", "carol", List.of(par, ch2, gc));
		menu("two projects", "carol", List.of(carolIssue, closedByCarol));
		menu("non member", "bob", List.of(pub.get(0)));
		menu("empty role", "dave", List.of(pub.get(0)));
		menu("admin, two projects", "admin", List.of(pub.get(0), priv.get(0)));
		menu("not visible", "bob", List.of(priv.get(0)));
		menu("unknown", "carol", List.of(999999L));

		// bulk update
		long open2 = statusId("closed", false, 1);
		bulk("status and notes", "carol", List.of(pub.get(0), pub.get(2)), attrs("status_id", String.valueOf(open2)), "bulk note");
		bulk("assignee and version", "carol", List.of(pub.get(0), pub.get(2), pub.get(3)), attrs("assigned_to_id", userId("carol"),
				"fixed_version_id", String.valueOf(v1), "category_id", String.valueOf(c1), "priority_id", "", "done_ratio", "30"), "");
		bulk("none clears", "carol", List.of(pub.get(0), pub.get(2)), attrs("assigned_to_id", "none", "fixed_version_id", "none",
				"custom_field_values", attrs(String.valueOf(sev), "__none__", String.valueOf(flag), "1")), null);
		bulk("custom field", "carol", List.of(pub.get(0), pub.get(3)), attrs("custom_field_values", attrs(String.valueOf(sev), "b")), "");
		bulk("derived fields of a parent", "carol", List.of(par, ch1), attrs("done_ratio", "60", "priority_id",
				String.valueOf(priorityId(1))), "");
		bulk("one does not validate", "admin", List.of(pub.get(1), priv.get(1)), attrs("fixed_version_id", String.valueOf(v1)), "x");
		bulk("system version", "admin", List.of(pub.get(1), priv.get(1)), attrs("fixed_version_id", String.valueOf(vsys)), "");
		bulk("nothing changes", "carol", List.of(pub.get(4)), attrs(), "");
		bulk("only notes", "carol", List.of(pub.get(4)), attrs(), "just a note");
		bulk("close a parent", "carol", List.of(ch2, gc), attrs("status_id", String.valueOf(statusId("closed", true, 0))), "");
		bulk("no permission", "dave", List.of(pub.get(0)), attrs("status_id", String.valueOf(open2)), "");
		bulk("non member", "bob", List.of(pub.get(5)), attrs("subject", "x"), "");
		menu("after the changes", "carol", List.of(pub.get(0), pub.get(2)));

		// deleting
		destroy("spent time, no choice", "carol", List.of(pub.get(1)), null, null);
		destroy("reassign to itself", "carol", List.of(pub.get(1)), "reassign", pub.get(1));
		destroy("reassign to another project", "admin", List.of(pub.get(1)), "reassign", priv.get(0));
		destroy("reassign", "carol", List.of(pub.get(1)), "reassign", pub.get(2));
		destroy("not deletable", "dave", List.of(pub.get(3)), null, null);
		destroy("non member", "bob", List.of(pub.get(3)), null, null);
		destroy("a child, nullify", "carol", List.of(ch1), "nullify", null);
		destroy("parent with descendants", "carol", List.of(par, gc), "destroy", null);
		destroy("with a relation and a watcher", "carol", List.of(pub.get(0), pub.get(3)), null, null);
		destroy("unknown", "carol", List.of(999999L), null, null);
		menu("after deleting", "carol", List.of(pub.get(2)));
		assertEquals(List.of(), differences, differences.size() + " differences");
		outputs.forEach(System.out::println);
		assertTrue(outputs.stream().anyMatch(o -> o.startsWith("parent with descendants => ok")), "deleted");
		assertTrue(ch2 > 0 && gc > 0);
	}

	private List<Long> issueIds(String project) {
		List<Long> ids = new ArrayList<>();
		compat.tickets(pair, db -> ids.addAll(db.database().queryList(org.tamacat.dao.PreparedSql.of("select i.id from issues i"
				+ " join projects p on p.id = i.project_id where p.identifier = ? and i.parent_id is null and i.subject like ? order by i.id",
				project, project + "-%"), r -> r.getLong(1))));
		return ids;
	}

	private long statusId(String ignored, boolean closed, int index) {
		long[] id = new long[1];
		compat.tickets(pair, db -> id[0] = db.database().queryList(org.tamacat.dao.PreparedSql.of("select id from issue_statuses"
				+ " where is_closed = ? order by position", closed), r -> r.getLong(1)).get(index));
		return id[0];
	}

	private long priorityId(int index) {
		long[] id = new long[1];
		compat.tickets(pair, db -> id[0] = db.database().queryList(org.tamacat.dao.PreparedSql.of("select id from enumerations"
				+ " where type = ? order by position", "IssuePriority"), r -> r.getLong(1)).get(index));
		return id[0];
	}

	private String userId(String login) {
		long[] id = new long[1];
		compat.tickets(pair, db -> id[0] = new UserRepository(db.database()).findByLogin(login).orElseThrow().id());
		return String.valueOf(id[0]);
	}
}
