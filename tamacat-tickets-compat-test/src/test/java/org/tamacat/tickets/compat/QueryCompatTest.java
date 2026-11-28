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
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.issue.query.IssueQuery;
import org.tamacat.tickets.issue.query.IssueQuery.Filter;
import org.tamacat.tickets.issue.query.IssueQuery.Sort;
import org.tamacat.tickets.issue.query.IssueQueryService;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.issue.query.QueryEditService;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-205 issue queries against Redmine 7.0.3: the filters added in T-205 (history operators,
 * groups and roles, the target version's date and status, description, notes, attachments, spent
 * time, last updated by, relations, parent and subtasks, issue ids, custom fields), grouping
 * (counts and totals by group) and totals, and saving, updating and deleting queries
 * (visibility, roles, available filters, default columns, the projects' default query).
 */
class QueryCompatTest {

	static final String SETUP = """
			User.current = User.find(1)
			Setting.cross_project_issue_relations = "1"
			pub = Project.find_by_identifier("pub")
			priv = Project.find_by_identifier("priv")
			manager, developer = Role.where(builtin: 0).order(:id).first(2)
			closed = IssueStatus.where(is_closed: true).order(:position).first
			st2 = IssueStatus.order(:position).to_a[1]
			trackers = Tracker.pluck(:id)
			cf_s = IssueCustomField.create!(name: "Str", field_format: "string", is_for_all: true, is_filter: true, tracker_ids: trackers)
			cf_i = IssueCustomField.create!(name: "Num", field_format: "int", is_for_all: true, is_filter: true, tracker_ids: trackers)
			cf_l = IssueCustomField.create!(name: "Lst", field_format: "list", possible_values: ["A", "B", "C"], multiple: true, is_for_all: true, is_filter: true, tracker_ids: trackers)
			cf_d = IssueCustomField.create!(name: "Day", field_format: "date", is_for_all: true, is_filter: true, tracker_ids: trackers)
			cf_h = IssueCustomField.create!(name: "Hidden", field_format: "string", is_for_all: true, is_filter: true, visible: false, role_ids: [manager.id], tracker_ids: trackers)
			is = Issue.where(project: pub).order(:id).to_a
			cv = ->(i, f, v) { Array(v).each { |x| CustomValue.create!(customized: i, custom_field: f, value: x) } }
			cv.(is[0], cf_s, "hello world"); cv.(is[1], cf_s, "Hello"); cv.(is[2], cf_s, "")
			cv.(is[0], cf_i, "5"); cv.(is[1], cf_i, "12"); cv.(is[3], cf_i, "-3")
			cv.(is[0], cf_l, ["A", "B"]); cv.(is[1], cf_l, "C")
			cv.(is[0], cf_d, "2026-01-15"); cv.(is[2], cf_d, "2026-03-01")
			cv.(is[1], cf_h, "secret")
			v1 = Version.create!(project: pub, name: "v1", effective_date: Date.new(2026, 1, 31))
			v2 = Version.create!(project: pub, name: "v2", status: "locked")
			cat = IssueCategory.create!(project: pub, name: "c1")
			is[0].update_columns(fixed_version_id: v1.id, category_id: cat.id, estimated_hours: 2.5, done_ratio: 40, start_date: Date.new(2026, 1, 2), due_date: Date.new(2026, 2, 1), description: "the description text")
			is[1].update_columns(fixed_version_id: v2.id, estimated_hours: 1.25, done_ratio: 100, status_id: closed.id, closed_on: Time.utc(2026, 1, 10, 3))
			is[2].update_columns(estimated_hours: 4, start_date: Date.new(2026, 1, 2), created_on: Time.utc(2026, 1, 5, 10), updated_on: Time.utc(2026, 1, 6, 10))
			j = Journal.create!(journalized: is[0], user: User.find(1), notes: "first note about status")
			JournalDetail.create!(journal: j, property: "attr", prop_key: "status_id", old_value: st2.id.to_s, value: is[0].status_id.to_s)
			JournalDetail.create!(journal: j, property: "attr", prop_key: "tracker_id", old_value: trackers[1].to_s, value: trackers[0].to_s)
			Journal.create!(journalized: is[3], user: User.find_by_login("carol"), notes: "private remark", private_notes: true)
			Journal.create!(journalized: is[4], user: User.find_by_login("dave"), notes: "dave says hi")
			IssueRelation.create!(issue_from: is[0], issue_to: is[1], relation_type: "relates")
			IssueRelation.create!(issue_from: is[2], issue_to: is[3], relation_type: "blocks")
			IssueRelation.create!(issue_from: is[4], issue_to: Issue.where(project: priv).order(:id).first, relation_type: "relates")
			ch = Issue.new(project: pub, tracker_id: trackers[0], subject: "child", author: User.find(1), priority: IssuePriority.default || IssuePriority.first, parent_issue_id: is[0].id)
			ch.save!(validate: false)
			Attachment.new(container: is[0], filename: "report.pdf", disk_filename: "x.pdf", filesize: 1, content_type: "application/pdf", digest: "d", author: User.find(1), description: "Quarterly report").save!(validate: false)
			Attachment.new(container: is[2], filename: "image.png", disk_filename: "y.png", filesize: 1, content_type: "image/png", digest: "e", author: User.find(1)).save!(validate: false)
			act = TimeEntryActivity.shared.active.first
			TimeEntry.new(project: pub, issue: is[0], user: User.find(1), author: User.find(1), hours: 1.5, activity: act, spent_on: Date.new(2026, 1, 5)).save!(validate: false)
			TimeEntry.new(project: pub, issue: is[1], user: User.find(1), author: User.find(1), hours: 2.0, activity: act, spent_on: Date.new(2026, 1, 6)).save!(validate: false)
			puts "OUT:#{[cf_s, cf_i, cf_l, cf_d, cf_h, v1, v2, cat, manager, developer, st2, ch].map(&:id).join(",")},#{is.map(&:id).join("|")}"
			""";

	static final String HELPERS = """
			require "active_support/testing/time_helpers"
			include ActiveSupport::Testing::TimeHelpers
			def tt_user(login) = (User.current = login ? User.find_by_login(login) : User.anonymous)
			def tt_gk(k) = k.nil? ? "" : (k.respond_to?(:id) ? k.id.to_s : (k == true ? "1" : (k == false ? "0" : k.to_s)))
			def tt_q(login, project, filters, sort, group_by, totals)
			  tt_user(login)
			  q = IssueQuery.new(name: "_", project: project && Project.find_by_identifier(project)); q.filters = {}
			  filters.each { |f, op, v| q.add_filter(f, op, v) }
			  q.sort_criteria = sort; q.group_by = group_by; q.totalable_names = totals
			  ids = q.issue_ids.join(",")
			  g = q.grouped? ? q.result_count_by_group.map { |k, c| "#{tt_gk(k)}=#{c}" }.sort.join(";") : "-"
			  t = q.totals.map { |c, v| "#{c.name}=#{v}" }.join(";")
			  tg = q.grouped? ? q.totals_by_group.map { |c, h| "#{c.name}:" + h.map { |k, v| "#{tt_gk(k)}=#{v}" }.sort.join(",") }.join(";") : "-"
			  "#{ids} #{g} #{t} #{tg}"
			end
			def tt_qsave(login, id, project, params)
			  u = tt_user(login)
			  if id
			    q = Query.find_by(id: id)
			    return "notfound" unless q
			    return "forbidden" unless q.editable_by?(u)
			    pr = q.project
			  else
			    pr = project && Project.find_by_identifier(project)
			    return "forbidden" unless u.allowed_to?({controller: "queries", action: "create"}, pr, global: true)
			    q = IssueQuery.new; q.user = u; q.project = pr
			  end
			  params = params.with_indifferent_access
			  q.project = params[:query_is_for_all] ? nil : pr
			  q.build_from_params(params)
			  q.column_names = nil if params[:default_columns]
			  q.sort_criteria = (params[:query] && params[:query][:sort_criteria]) || q.sort_criteria
			  q.name = params[:query] && params[:query][:name]
			  q.description = params[:query] && params[:query][:description]
			  if u.allowed_to?(:manage_public_queries, q.project) || u.admin?
			    q.visibility = (params[:query] && params[:query][:visibility]) || Query::VISIBILITY_PRIVATE
			    q.role_ids = params[:query] && params[:query][:role_ids]
			  else
			    q.visibility = Query::VISIBILITY_PRIVATE
			  end
			  q.save ? "saved" : "errors"
			end
			def tt_qdel(login, id)
			  u = tt_user(login); q = Query.find_by(id: id)
			  return "notfound" unless q
			  return "forbidden" unless q.editable_by?(u)
			  q.destroy; "ok"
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

	private static AccessControl access(RedmineDatabase db, UserAccount u) {
		return u == null ? AccessControl.anonymous(db.database()) : AccessControl.forUser(db.database(), u);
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
				result[0] = "errors";
			} catch (ForbiddenException e) {
				result[0] = "forbidden";
			} catch (NotFoundException e) {
				result[0] = "notfound";
			} catch (IssueQueryService.UnsupportedFilterException e) {
				result[0] = "unsupported " + e.getMessage();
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

	private static Filter f(String field, String op, String... values) {
		return new Filter(field, op, List.of(values));
	}

	private static Long projectId(RedmineDatabase db, String identifier) {
		return identifier == null ? null
				: db.database().queryOne(PreparedSql.of("select id from projects where identifier = ?", identifier), r -> r.getLong(1))
						.orElseThrow();
	}

	private static String key(Object v) {
		return v == null ? "" : v instanceof Boolean b ? (b ? "1" : "0") : String.valueOf(v);
	}

	private static String num(Number n) {
		return String.valueOf(n);
	}

	private void query(String name, String login, String project, List<Filter> filters, List<Sort> sort, String groupBy, List<String> totals) {
		String ruby = "tt_q(" + rb(login) + ", " + rb(project) + ", [" + filters.stream().map(x -> "[" + rb(x.field()) + ", " + rb(x.operator())
				+ ", " + rb(x.values()) + "]").collect(Collectors.joining(", ")) + "], [" + sort.stream().map(s -> "[" + rb(s.column()) + ", "
						+ rb(s.desc() ? "desc" : "asc") + "]").collect(Collectors.joining(", ")) + "], " + rb(groupBy) + ", " + rb(totals) + ")";
		step(name, login, ruby, (db, u) -> {
			AccessControl a = access(db, u);
			Long pid = projectId(db, project);
			Set<String> available = new QueryEditService(db.database(), new SettingsRepository(db.database())).availableFilters(pid, a, u);
			List<Filter> kept = filters.stream().filter(x -> available.contains(x.field())).toList();
			IssueQuery q = new IssueQuery(pid, kept, sort.isEmpty() ? IssueQuery.DEFAULT_SORT : sort, 1, 1000, groupBy, totals);
			QueryContext ctx = QueryContext.of(db.database(), new SettingsRepository(db.database()), u, null, Clock.systemUTC());
			IssueQueryService s = new IssueQueryService(db.database(), new SettingsRepository(db.database()));
			String ids = s.ids(q, a, ctx).stream().map(String::valueOf).collect(Collectors.joining(","));
			List<IssueQueryService.Group> groups = s.groups(q, a, ctx);
			String g = groupBy == null || groups.isEmpty() && !IssueQueryService.groupable(groupBy) ? "-"
					: groups.stream().map(x -> key(x.value()) + "=" + x.count()).sorted().collect(Collectors.joining(";"));
			String t = s.totals(q, a, ctx).entrySet().stream().map(e -> e.getKey() + "=" + num(e.getValue())).collect(Collectors.joining(";"));
			String tg = "-";
			if (IssueQueryService.groupable(groupBy == null ? "" : groupBy)) {
				List<String> parts = new ArrayList<>();
				for (String total : totals) {
					parts.add(total + ":" + groups.stream().filter(x -> x.totals().containsKey(total))
							.map(x -> key(x.value()) + "=" + num(x.totals().get(total))).sorted()
							.collect(Collectors.joining(",")));
				}
				tg = String.join(";", parts);
			}
			return ids + " " + g + " " + t + " " + tg;
		});
	}

	private void query(String name, String login, String project, Filter... filters) {
		query(name, login, project, List.of(filters), List.of(new Sort("id", false)), null, List.of());
	}

	/** Redmine's request parameters as our Params. */
	@SuppressWarnings("unchecked")
	private static QueryEditService.Params params(Map<String, Object> p) {
		List<Filter> filters = null;
		if (p.get("f") instanceof List<?> fields) {
			Map<String, Object> ops = (Map<String, Object>) p.getOrDefault("op", Map.of());
			Map<String, Object> vals = (Map<String, Object>) p.getOrDefault("v", Map.of());
			filters = new ArrayList<>();
			for (Object field : fields) {
				Object v = vals.get(String.valueOf(field));
				filters.add(new Filter(String.valueOf(field), String.valueOf(ops.get(String.valueOf(field))), v == null ? List.of()
						: (List<String>) v));
			}
		}
		Map<String, Object> q = (Map<String, Object>) p.getOrDefault("query", Map.of());
		return new QueryEditService.Params(filters, (List<String>) p.get("c"), (List<String>) p.get("t"), (String) p.get("group_by"),
				(String) p.get("sort"), p.get("default_columns") != null, p.get("query_is_for_all") != null, (String) q.get("name"),
				(String) q.get("description"), (String) q.get("visibility"), (List<String>) q.get("role_ids"));
	}

	private void save(String name, String login, Long id, String project, Map<String, Object> p) {
		step(name, login, "tt_qsave(" + rb(login) + ", " + (id == null ? "nil" : id) + ", " + rb(project) + ", " + rb(p) + ")", (db, u) -> {
			QueryEditService s = new QueryEditService(db.database(), new SettingsRepository(db.database()));
			if (id == null) {
				s.create(projectId(db, project), u, params(p));
			} else {
				s.update(id, u, params(p));
			}
			return "saved";
		});
	}

	private static Map<String, Object> m(Object... kv) {
		Map<String, Object> x = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			x.put((String) kv[i], kv[i + 1]);
		}
		return x;
	}

	@Test
	void sameQueriesAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("query");
		String out = null;
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			compat.runner.run(db, "Setting.notified_events = []\nputs 'OUT:ok'");
			out = compat.runner.run(db, SETUP).get(0);
		}
		String[] parts = out.split(",");
		String cfS = "cf_" + parts[0], cfI = "cf_" + parts[1], cfL = "cf_" + parts[2], cfD = "cf_" + parts[3], cfH = "cf_" + parts[4];
		String v1 = parts[5], v2 = parts[6], manager = parts[8], developer = parts[9], st2 = parts[10], child = parts[11];
		String[] is = parts[12].split("\\|");
		String g1 = groupId();

		// history operators
		query("status has been", "carol", "pub", f("status_id", "ev", st2));
		query("status has never been", "carol", "pub", f("status_id", "!ev", st2));
		query("status changed from", "carol", "pub", f("status_id", "cf", st2));
		query("tracker changed from", "admin", null, f("tracker_id", "cf", "2"));
		// people
		query("author's group", "carol", "pub", f("author.group", "=", g1));
		query("assignee's group", "carol", "pub", f("member_of_group", "=", g1));
		query("assigned to any group", "carol", "pub", f("member_of_group", "*", ""));
		query("assigned to no group", "carol", "pub", f("member_of_group", "!*", ""));
		query("author's role", "admin", null, f("author.role", "=", manager));
		query("assignee's role", "admin", null, f("assigned_to_role", "=", developer));
		query("assignee is a member", "carol", "pub", f("assigned_to_role", "*", ""));
		query("assignee is not a member", "carol", "pub", f("assigned_to_role", "!*", ""));
		query("assignee without the role", "admin", null, f("assigned_to_role", "!", developer));
		query("last updated by carol", "admin", null, f("last_updated_by", "=", userId("carol")));
		query("last updated by me (bob)", "bob", null, f("last_updated_by", "=", "me"));
		// versions
		query("version due before", "carol", "pub", f("fixed_version.due_date", "<=", "2026-02-01"));
		query("version without date", "carol", "pub", f("fixed_version.due_date", "!*", ""));
		query("version locked", "carol", "pub", f("fixed_version.status", "=", "locked"));
		query("version not open", "carol", "pub", f("fixed_version.status", "!", "open"));
		// texts
		query("description", "carol", "pub", f("description", "~", "description"));
		query("notes", "carol", "pub", f("notes", "~", "note"));
		query("no such notes", "carol", "pub", f("notes", "!~", "note"));
		query("private notes, manager", "carol", "pub", f("notes", "~", "remark"));
		query("private notes, other", "bob", "pub", f("notes", "~", "remark"));
		query("any notes", "carol", "pub", f("notes", "*", ""));
		query("attachment name", "carol", "pub", f("attachment", "~", "report"));
		query("with attachments", "carol", "pub", f("attachment", "*", ""));
		query("without attachments", "carol", "pub", f("attachment", "!*", ""));
		query("attachment starts", "carol", "pub", f("attachment", "^", "ima"));
		query("attachment description", "carol", "pub", f("attachment_description", "~", "quarterly"));
		query("attachment described", "carol", "pub", f("attachment_description", "*", ""));
		// time
		query("spent at least 1.5", "carol", "pub", f("spent_time", ">=", "1.5"));
		query("spent 2:00", "carol", "pub", f("spent_time", "=", "2:00"));
		query("no time spent", "carol", "pub", f("spent_time", "!*", ""));
		query("estimated 1:15", "carol", "pub", f("estimated_hours", "=", "1:15"));
		query("estimated >= 2h30", "carol", "pub", f("estimated_hours", ">=", "2h30"));
		query("updated", "carol", "pub", f("updated_on", "*", ""));
		query("never updated", "carol", "pub", f("updated_on", "!*", ""));
		// relations and the tree
		query("relates to", "carol", "pub", f("relates", "=", is[1]));
		query("related to anything", "admin", null, f("relates", "*", ""));
		query("no relation", "carol", "pub", f("relates", "!*", ""));
		query("blocks an open issue", "carol", "pub", f("blocks", "*o", ""));
		query("blocked", "carol", "pub", f("blocked", "*", ""));
		query("related in project", "carol", "pub", f("relates", "=p", projectIdOf("priv")));
		query("related not in project", "carol", "pub", f("relates", "=!p", projectIdOf("priv")));
		query("no relation in project", "carol", "pub", f("relates", "!p", projectIdOf("priv")));
		query("parent", "carol", "pub", f("parent_id", "=", is[0]));
		query("descendants", "carol", "pub", f("parent_id", "~", is[0]));
		query("with parent", "carol", "pub", f("parent_id", "*", ""));
		query("child", "carol", "pub", f("child_id", "=", child));
		query("ancestor", "carol", "pub", f("child_id", "~", child));
		query("with subtasks", "carol", "pub", f("child_id", "*", ""));
		query("leaves", "carol", "pub", f("child_id", "!*", ""));
		query("issue ids", "carol", "pub", f("issue_id", "=", is[0] + ", " + is[2] + " " + is[4]));
		query("issue id >=", "carol", "pub", f("issue_id", ">=", is[3]));
		// custom fields
		query("cf contains", "carol", "pub", f(cfS, "~", "hello"));
		query("cf is", "carol", "pub", f(cfS, "=", "Hello"));
		query("cf is not", "carol", "pub", f(cfS, "!", "Hello"));
		query("cf none", "carol", "pub", f(cfS, "!*", ""));
		query("cf any", "carol", "pub", f(cfS, "*", ""));
		query("cf int >=", "carol", "pub", f(cfI, ">=", "5"));
		query("cf int =", "carol", "pub", f(cfI, "=", "12"));
		query("cf int between", "carol", "pub", f(cfI, "><", "-5", "6"));
		query("cf list", "carol", "pub", f(cfL, "=", "A"));
		query("cf list not", "carol", "pub", f(cfL, "!", "A"));
		query("cf date after", "carol", "pub", f(cfD, ">=", "2026-02-01"));
		query("cf date in January", "carol", "pub", f(cfD, "><", "2026-01-01", "2026-01-31"));
		query("hidden cf, manager", "carol", "pub", f(cfH, "*", ""));
		query("hidden cf, other", "bob", "pub", f(cfH, "*", ""));
		// grouping and totals
		List<String> totals = List.of("estimated_hours", "estimated_remaining_hours", "spent_hours", cfI);
		List<Filter> all = List.of(f("status_id", "*", ""));
		query("by status", "carol", "pub", all, List.of(new Sort("id", false)), "status", totals);
		query("by assignee, priority sorted", "carol", "pub", all, List.of(new Sort("priority", true)), "assigned_to", totals);
		query("by version", "carol", "pub", all, List.of(), "fixed_version", totals);
		query("by tracker, all projects", "admin", null, all, List.of(new Sort("subject", false)), "tracker", List.of("estimated_hours"));
		query("by creation date", "carol", "pub", all, List.of(), "created_on", List.of("estimated_hours"));
		query("by done ratio", "carol", "pub", all, List.of(new Sort("done_ratio", true)), "done_ratio", List.of());
		query("by start date", "carol", "pub", all, List.of(), "start_date", List.of("spent_hours"));
		query("by category", "carol", "pub", all, List.of(), "category", List.of());
		query("by project", "admin", null, all, List.of(new Sort("project", true)), "project", List.of("estimated_remaining_hours"));
		query("totals only", "carol", "pub", all, List.of(), null, totals);
		query("totals, non member", "bob", "pub", all, List.of(), null, List.of("estimated_hours", cfI));

		// saving queries
		Map<String, Object> filters = m("f", List.of("status_id", "tracker_id", "project_id", "subject", "assigned_to_id"),
				"op", m("status_id", "o", "tracker_id", "=", "project_id", "=", "subject", "~", "assigned_to_id", "!*"),
				"v", m("tracker_id", List.of("1", "2"), "project_id", List.of("1"), "subject", List.of("abc")));
		save("private query", "carol", null, "pub", merge(filters, m("query", m("name", "Mine", "description", "my query"))));
		save("public query with columns", "carol", null, "pub", merge(filters, m("c", List.of("tracker", "subject", "status"),
				"t", List.of("estimated_hours"), "group_by", "status", "sort", "priority:desc,id,priority", "query", m("name", "Public",
						"visibility", "2"))));
		save("roles query", "carol", null, "pub", m("f", List.of("status_id"), "op", m("status_id", "c"), "query", m("name", "Roles",
				"visibility", "1", "role_ids", List.of(manager, developer))));
		save("roles query without roles", "carol", null, "pub", m("query", m("name", "NoRoles", "visibility", "1")));
		save("default columns", "carol", null, "pub", m("c", List.of("tracker", "status", "priority", "subject", "assigned_to", "updated_on"),
				"query", m("name", "Defaults", "visibility", "2")));
		save("for all projects, not admin", "carol", null, "pub", m("query_is_for_all", "1", "query", m("name", "Global", "visibility", "2")));
		save("for all projects, admin", "admin", null, null, merge(filters, m("query", m("name", "AdminGlobal", "visibility", "2"))));
		save("blank name", "carol", null, "pub", m("query", m("name", "")));
		save("filter without value", "carol", null, "pub", m("f", List.of("subject"), "op", m("subject", "~"), "query", m("name", "x")));
		save("anonymous", null, null, "pub", m("query", m("name", "anon")));
		long[] ids = queryIds();
		long mine = ids[0];
		long pub = ids[1];
		long roles = ids[2];
		compat.sqlOnBoth(pair, "update projects set default_issue_query_id = " + pub + " where identifier = 'pub'");
		save("update the public query", "carol", pub, null, merge(filters, m("t", List.of("spent_hours"), "query", m("name", "Public 2",
				"visibility", "2"))));
		save("public query made private", "carol", pub, null, m("query", m("name", "Public 3", "visibility", "0")));
		save("roles query made public", "carol", roles, null, m("query", m("name", "Roles 2", "visibility", "2")));
		save("other's private query", "dave", mine, null, m("query", m("name", "x")));
		save("own private query, unchanged", "carol", mine, null, m("query", m("name", "Mine", "description", "my query")));
		step("delete", "carol", "tt_qdel(\"carol\", " + roles + ")", (db, u) -> {
			new QueryEditService(db.database(), new SettingsRepository(db.database())).destroy(roles, u);
			return "ok";
		});
		step("delete other's", "dave", "tt_qdel(\"dave\", " + mine + ")", (db, u) -> {
			new QueryEditService(db.database(), new SettingsRepository(db.database())).destroy(mine, u);
			return "ok";
		});
		outputs.forEach(System.out::println);
		assertEquals(List.of(), differences, differences.size() + " differences");
		assertTrue(outputs.stream().anyMatch(o -> o.startsWith("by status => ") && o.contains("estimated_hours=")), "totals computed");
		assertTrue(v1 != null && v2 != null);
	}

	private static Map<String, Object> merge(Map<String, Object> a, Map<String, Object> b) {
		Map<String, Object> x = new LinkedHashMap<>(a);
		x.putAll(b);
		return x;
	}

	private String groupId() {
		String[] id = new String[1];
		compat.tickets(pair, db -> id[0] = String.valueOf(db.database().queryOne(PreparedSql.of("select id from users where type = 'Group'"
				+ " and lastname = 'G1'"), r -> r.getLong(1)).orElseThrow()));
		return id[0];
	}

	private String userId(String login) {
		long[] id = new long[1];
		compat.tickets(pair, db -> id[0] = new UserRepository(db.database()).findByLogin(login).orElseThrow().id());
		return String.valueOf(id[0]);
	}

	private String projectIdOf(String identifier) {
		String[] id = new String[1];
		compat.tickets(pair, db -> id[0] = String.valueOf(projectId(db, identifier)));
		return id[0];
	}

	private long[] queryIds() {
		long[][] ids = new long[1][];
		compat.tickets(pair, db -> ids[0] = db.database().queryList(PreparedSql.of("select id from queries where name in ('Mine', 'Public',"
				+ " 'Roles') order by name"), r -> r.getLong(1)).stream().mapToLong(Long::longValue).toArray());
		// order by name: Mine, Public, Roles
		return ids[0];
	}
}
