/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.activity.ActivityService;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.issue.query.IssueQuery;
import org.tamacat.tickets.issue.query.IssueQueryService;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.search.SearchService;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-207 activity and search against Redmine 7.0.3: the event types and the scope (default, saved
 * in the preferences, all for an author), the days and the subprojects, the visibility of issues,
 * journals (private notes), wiki edits, spent time and files, the day in the user's time zone; the
 * search tokens, the types, the project scopes, titles only, all / any words, notes, custom
 * fields and attachments, open issues, the issue quick jump, paging, and the {@code any_searchable}
 * issue filter.
 */
class ActivitySearchCompatTest {

	static final String SETUP = """
			User.current = User.find(1)
			admin = User.find(1)
			pub = Project.find_by_identifier("pub"); priv = Project.find_by_identifier("priv"); child = Project.find_by_identifier("child")
			carol = User.find_by_login("carol")
			manager = Role.where(builtin: 0).order(:id).first
			cf = IssueCustomField.create!(name: "Secret", field_format: "string", searchable: true, visible: false, role_ids: [manager.id], is_for_all: true, tracker_ids: Tracker.pluck(:id))
			pcf = ProjectCustomField.create!(name: "Code", field_format: "string", searchable: true, visible: true)
			pi = Issue.where(project_id: pub.id).order(:id).to_a
			i1 = pi[0].reload; i1.init_journal(carol, "needle in the notes"); i1.custom_field_values = {cf.id => "hidden needle"}; i1.save!
			i2 = pi[1].reload; i2.init_journal(admin, "private needle"); i2.private_notes = true; i2.save!
			i3 = pi[2].reload; i3.init_journal(carol); i3.status = IssueStatus.where(is_closed: true).order(:id).first; i3.save!
			i4 = pi[3].reload; i4.subject = "needle subject"; i4.save!
			ic = Issue.where(project_id: child.id).order(:id).first.reload; ic.init_journal(admin, "child needle note"); ic.save!
			Attachment.create!(file: "x", filename: "needlefile.txt", description: "spec", author: carol, container: i1, content_type: "text/plain")
			v = Version.create!(project: pub, name: "v-act")
			Attachment.create!(file: "y", filename: "release.zip", author: carol, container: v, content_type: "application/zip")
			Attachment.create!(file: "z", filename: "projfile.txt", author: admin, container: pub, content_type: "text/plain")
			w = pub.wiki || Wiki.create!(project: pub, start_page: "Wiki")
			pg = WikiPage.new(wiki: w, title: "Needle_page"); pg.content = WikiContent.new(text: "a needle here", author: carol, comments: "first"); pg.save!
			pg.content.text = "changed text"; pg.content.comments = "second"; pg.content.save!
			pw = priv.wiki || Wiki.create!(project: priv, start_page: "Wiki")
			pv = WikiPage.new(wiki: pw, title: "Private_needle"); pv.content = WikiContent.new(text: "secret", author: admin); pv.save!
			act = TimeEntryActivity.where(project_id: nil).order(:position).first
			TimeEntry.create!(project: pub, issue: i1, user: carol, author: carol, hours: 2, activity: act, spent_on: Date.new(2026, 11, 2), comments: "work on needle")
			TimeEntry.create!(project: pub, issue: i2, user: carol, author: carol, hours: 1.5, activity: act, spent_on: Date.new(2026, 11, 2))
			TimeEntry.create!(project: priv, user: admin, author: admin, hours: 1, activity: act, spent_on: Date.new(2026, 11, 3))
			pub.reload; pub.custom_field_values = {pcf.id => "NEEDLE-01"}; pub.save!
			pr = carol.pref; pr.time_zone = "Tokyo"; pr.save!
			puts "OUT:ok #{i1.id} #{i2.id}"
			""";

	static final String[] TIMES = {
			"update issues set created_on = timestamp('2026-11-01 00:00:00') + interval (id * 5) hour",
			"update journals set created_on = timestamp('2026-11-02 00:10:00') + interval (id * 3) hour",
			"update wiki_content_versions set updated_on = timestamp('2026-11-05 00:20:00') + interval (id * 7) hour",
			"update time_entries set created_on = timestamp('2026-11-03 00:30:00') + interval (id * 4) hour",
			"update attachments set created_on = timestamp('2026-11-04 00:40:00') + interval (id * 6) hour",
			"update wiki_pages set created_on = timestamp('2026-10-20 00:50:00') + interval (id * 2) hour",
			"update projects set created_on = timestamp('2026-10-01 00:05:00') + interval id hour" };

	static final String HELPERS = """
			def tt_user(login) = (User.current = login ? User.find_by_login(login) : User.anonymous)
			TT_ACT = %w(issues files wiki_edits time_entries)
			TT_SEARCH = %w(issues wiki_pages projects)
			def tt_activity(login, project, params)
			  u = tt_user(login); p = project && Project.find_by_identifier(project)
			  return "forbidden" unless u.allowed_to?({controller: "activities", action: "index"}, p, global: true)
			  days = Setting.activity_days_default.to_i
			  date_to = nil
			  if params["from"]
			    begin; date_to = params["from"].to_date + 1; rescue; end
			  end
			  with_sub = params["with_subprojects"].nil? ? Setting.display_subprojects_issues? : (params["with_subprojects"] == "1")
			  author = nil
			  if params["user_id"].present?
			    author = User.visible.active.find_by(id: params["user_id"])
			    return "notfound" unless author
			  end
			  date_to ||= u.today + 1
			  date_from = date_to - days
			  a = Redmine::Activity::Fetcher.new(u, project: p, with_subprojects: with_sub, author: author)
			  pref = u.pref
			  a.scope_select { |t| !params["show_#{t}"].nil? }
			  if a.scope.present?
			    if params["submit"].present?
			      pref.activity_scope = a.scope
			      pref.save
			    end
			  elsif author.nil?
			    s = pref.activity_scope & a.event_types
			    a.scope = (s.presence || :default)
			  else
			    a.scope = :all
			  end
			  ev = a.events(date_from, date_to).map { |e| "#{e.class.name}:#{e.id}:#{u.time_to_date(e.event_datetime)}:#{e.event_type}" }.sort
			  "#{(a.event_types & TT_ACT).join(",")} | #{(a.scope & TT_ACT).join(",")} | #{date_from} #{date_to - 1} #{with_sub} | " + ev.join(" ")
			end
			def tt_search(login, project, params)
			  u = tt_user(login); p = project && Project.find_by_identifier(project)
			  return "forbidden" unless u.allowed_to?({controller: "search", action: "index"}, p, global: true)
			  q = params["q"]&.strip || ""
			  all_words = params["all_words"] ? params["all_words"].present? : true
			  titles_only = params["titles_only"] ? params["titles_only"].present? : false
			  att = params["attachments"].presence || "0"
			  open_issues = params["open_issues"] ? params["open_issues"].present? : false
			  limit = Setting.search_results_per_page.to_i; limit = 10 if limit == 0
			  if (m = q.match(/^#?(\\d+)$/)) && (issue = Issue.visible.find_by_id(m[1].to_i))
			    return "redirect #{issue.id}"
			  end
			  pts = case params["scope"]
			        when "all" then nil
			        when "my_projects" then u.projects
			        when "bookmarks" then Project.where(id: u.bookmarked_project_ids)
			        when "subprojects" then (p ? p.self_and_descendants.to_a : nil)
			        else p
			        end
			  ot = Redmine::Search.available_search_types.dup
			  if pts.is_a?(Project)
			    ot.delete("projects")
			    ot = ot.select { |o| u.allowed_to?(:"view_#{o}", pts) }
			  end
			  scope = ot.select { |t| params[t].present? }
			  scope = ot if scope.empty?
			  u.pref.time_zone
			  f = Redmine::Search::Fetcher.new(q, u, scope, pts, all_words: all_words, titles_only: titles_only, attachments: att, open_issues: open_issues, cache: false, params: params)
			  return "notokens #{(ot & TT_SEARCH).join(",")}" unless f.tokens.present?
			  ids = f.result_ids
			  page = [params["page"].to_i, 1].max
			  shown = ids[(page - 1) * limit, limit] || []
			  "#{(ot & TT_SEARCH).join(",")} | #{(scope & TT_SEARCH).join(",")} | #{f.tokens.join("/")} | #{ids.size} | " + ids.map { |t, i| "#{t}:#{i}" }.join(",") + " | " + shown.map { |t, i| "#{t}:#{i}" }.join(",")
			end
			def tt_any(login, project, filters)
			  tt_user(login)
			  q = IssueQuery.new(name: "_", project: project && Project.find_by_identifier(project)); q.filters = {}
			  filters.each { |f, op, v| q.add_filter(f, op, v) }
			  q.issue_ids.sort.join(",")
			end
			""";

	private static final Map<String, String> CLASSES = Map.of("issue", "Issue", "journal", "Journal", "wiki_edit", "WikiContentVersion",
			"time_entry", "TimeEntry", "attachment", "Attachment");

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private interface Op {
		String run(RedmineDatabase db, UserAccount user, AccessControl access, Project project);
	}

	private void step(String name, String login, String project, String ruby, Op ours) {
		Compat.Run byRedmine = compat.redmineWithOutput(pair, HELPERS + "puts \"OUT:\" + (" + ruby + ").to_s\n");
		String redmineOut = byRedmine.out().isEmpty() ? "(nothing)" : byRedmine.out().get(byRedmine.out().size() - 1);
		String[] result = new String[1];
		List<String> byTickets = compat.tickets(pair, db -> {
			UserAccount u = login == null ? null : new UserRepository(db.database()).findByLogin(login).orElseThrow();
			AccessControl access = u == null ? AccessControl.anonymous(db.database()) : AccessControl.forUser(db.database(), u);
			Project p = project == null ? null : new ProjectRepository(db.database()).find(project).orElseThrow();
			try {
				result[0] = ours.run(db, u, access, p);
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

	private static Map<String, Object> params(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	private static String rb(Object v) {
		return v == null ? "nil" : IssueEditCompatTest.ruby(v);
	}

	private static String str(Map<String, Object> p, String key) {
		Object v = p.get(key);
		return v == null ? null : String.valueOf(v);
	}

	private void activity(String name, String login, String project, Map<String, Object> p) {
		step(name, login, project, "tt_activity(" + rb(login) + ", " + rb(project) + ", " + rb(p) + ")", (db, u, access, proj) -> {
			if (proj != null ? !access.allowedTo("view_project", proj.id()) : !access.allowedToGlobally("view_project")) {
				return "forbidden";
			}
			SettingsRepository settings = new SettingsRepository(db.database());
			List<String> show = p.keySet().stream().filter(k -> k.startsWith("show_")).map(k -> k.substring(5)).toList();
			ActivityService s = new ActivityService(db.database(), settings, Clock.systemUTC());
			ActivityService.Result r = s.index(proj, new ActivityService.Params(str(p, "from"), str(p, "with_subprojects"), str(p, "user_id"),
					show, p.get("submit") != null && !String.valueOf(p.get("submit")).isEmpty()), u, access);
			QueryContext ctx = QueryContext.of(db.database(), settings, u, null, Clock.systemUTC());
			String events = r.events().stream().map(e -> CLASSES.get(e.provider()) + ":" + e.id() + ":" + LocalDate.ofInstant(e.datetime(), ctx.zone())
					+ ":" + e.eventType()).sorted().collect(Collectors.joining(" "));
			return String.join(",", r.eventTypes()) + " | " + String.join(",", r.scope()) + " | " + r.from() + " " + r.to() + " "
					+ r.withSubprojects() + " | " + events;
		});
	}

	private void search(String name, String login, String project, Map<String, Object> p) {
		step(name, login, project, "tt_search(" + rb(login) + ", " + rb(project) + ", " + rb(p) + ")", (db, u, access, proj) -> {
			if (proj != null ? !access.allowedTo("view_project", proj.id()) : !access.allowedToGlobally("view_project")) {
				return "forbidden";
			}
			SettingsRepository settings = new SettingsRepository(db.database());
			SearchService s = new SearchService(db.database(), settings, Clock.systemUTC());
			String allWords = str(p, "all_words");
			String titles = str(p, "titles_only");
			String open = str(p, "open_issues");
			SearchService.Options o = new SearchService.Options(allWords == null || !allWords.isBlank(), titles != null && !titles.isBlank(),
					str(p, "attachments"), open != null && !open.isBlank());
			List<String> types = SearchService.TYPES.stream().filter(t -> p.get(t) != null && !String.valueOf(p.get(t)).isBlank()).toList();
			int page = p.get("page") == null ? 1 : Integer.parseInt(String.valueOf(p.get("page")));
			SearchService.Result r = s.search(str(p, "q"), proj, str(p, "scope"), types, o, page, u, access);
			if (r.redirectIssueId() != null) {
				return "redirect " + r.redirectIssueId();
			}
			if (r.tokens().isEmpty()) {
				return "notokens " + String.join(",", r.objectTypes());
			}
			// the whole result, page by page, and the page asked for
			String all = String.join(",", allRefs(s, r, o, u, access, proj, str(p, "scope")));
			String shown = r.hits().stream().map(h -> h.type() + ":" + h.id()).collect(Collectors.joining(","));
			return String.join(",", r.objectTypes()) + " | " + String.join(",", r.scope()) + " | " + String.join("/", r.tokens()) + " | "
					+ r.count() + " | " + all + " | " + shown;
		});
	}

	/** The refs of the whole result (the service pages them). */
	private static List<String> allRefs(SearchService s, SearchService.Result r, SearchService.Options o, UserAccount u, AccessControl access,
			Project proj, String scope) {
		SearchService.Result whole = s.search(r.question(), proj, scope, r.scope(), o, 1, u, access);
		List<String> out = new ArrayList<>();
		int pages = (int) Math.max(1, (whole.count() + whole.perPage() - 1) / whole.perPage());
		for (int i = 1; i <= pages; i++) {
			s.search(r.question(), proj, scope, r.scope(), o, i, u, access).hits().forEach(h -> out.add(h.type() + ":" + h.id()));
		}
		return out;
	}

	private static String rubyFilters(List<IssueQuery.Filter> filters) {
		return "[" + filters.stream().map(f -> "[" + rb(f.field()) + ", " + rb(f.operator()) + ", " + rb(f.values()) + "]")
				.collect(Collectors.joining(", ")) + "]";
	}

	private void any(String name, String login, String project, List<IssueQuery.Filter> filters) {
		step(name, login, project, "tt_any(" + rb(login) + ", " + rb(project) + ", " + rubyFilters(filters) + ")", (db, u, access, proj) -> {
			SettingsRepository settings = new SettingsRepository(db.database());
			QueryContext ctx = QueryContext.of(db.database(), settings, u, null, Clock.systemUTC());
			IssueQuery q = new IssueQuery(proj == null ? null : proj.id(), filters, IssueQuery.DEFAULT_SORT, 1, 1000);
			return new IssueQueryService(db.database(), settings).ids(q, access, ctx).stream().sorted().map(String::valueOf)
					.collect(Collectors.joining(","));
		});
	}

	private static IssueQuery.Filter f(String field, String op, String... values) {
		return new IssueQuery.Filter(field, op, List.of(values));
	}

	@Test
	void sameActivityAndSearchAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("activity");
		String ids = null;
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			compat.runner.run(db, "Setting.notified_events = []\nputs 'OUT:ok'");
			ids = compat.runner.run(db, SETUP).get(0);
		}
		assertTrue(ids.startsWith("ok"), ids);
		compat.sqlOnBoth(pair, TIMES);
		String i1 = ids.split(" ")[1];
		String i2 = ids.split(" ")[2];
		String carolId = userId("carol");

		// activity
		String from = "2026-11-10";
		activity("anonymous, everywhere", null, null, params("from", from));
		activity("carol, everywhere (default scope)", "carol", null, params("from", from));
		activity("carol, pub, all types", "carol", "pub",
				params("from", from, "show_issues", "1", "show_files", "1", "show_wiki_edits", "1", "show_time_entries", "1"));
		activity("carol saves the scope", "carol", "pub", params("from", from, "show_wiki_edits", "1", "show_time_entries", "1", "submit", "1"));
		activity("carol, the saved scope", "carol", "pub", params("from", from));
		activity("carol saves the same scope", "carol", "pub", params("from", from, "show_wiki_edits", "1", "show_time_entries", "1", "submit", "1"));
		activity("admin, priv with subprojects", "admin", "priv", params("from", from, "show_issues", "1", "show_wiki_edits", "1",
				"show_time_entries", "1", "with_subprojects", "1"));
		activity("admin, priv without subprojects", "admin", "priv", params("from", from, "show_issues", "1", "with_subprojects", "0"));
		activity("bob, carol's events", "bob", "pub", params("from", from, "user_id", carolId));
		activity("unknown author", "bob", null, params("from", from, "user_id", "99999"));
		activity("dave, issues everywhere", "dave", null, params("from", from, "show_issues", "1", "show_time_entries", "1"));
		activity("alice, priv", "alice", "priv", params("from", from, "show_issues", "1", "show_wiki_edits", "1"));
		activity("anonymous, pub", null, "pub", params("from", from, "show_issues", "1", "show_wiki_edits", "1", "show_files", "1"));
		activity("anonymous, priv", null, "priv", params("from", from));
		activity("today", "admin", null, params("show_issues", "1", "show_time_entries", "1"));
		activity("not a date", "admin", null, params("from", "abc", "show_issues", "1"));
		compat.sqlOnBoth(pair, "delete from settings where name = 'activity_days_default'",
				"insert into settings (name, value, updated_on) values ('activity_days_default', '3', now())");
		activity("3 days", "carol", "pub", params("from", "2026-11-03", "show_issues", "1", "show_time_entries", "1", "show_files", "1"));
		compat.sqlOnBoth(pair, "delete from settings where name = 'activity_days_default'");

		// search
		search("carol, needle everywhere", "carol", null, params("q", "needle"));
		search("bob, needle everywhere", "bob", null, params("q", "needle"));
		search("anonymous, needle", null, null, params("q", "needle"));
		search("carol, needle in pub", "carol", "pub", params("q", "needle"));
		search("titles only", "carol", null, params("q", "needle", "titles_only", "1"));
		search("with attachments", "carol", null, params("q", "needle", "attachments", "1"));
		search("attachments only", "carol", null, params("q", "needle", "attachments", "only"));
		search("titles and attachments only", "carol", null, params("q", "needle", "attachments", "only", "titles_only", "1"));
		search("all words", "admin", null, params("q", "needle zzz"));
		search("any word", "admin", null, params("q", "needle zzz", "all_words", ""));
		search("quoted phrase", "admin", null, params("q", "\"in the notes\" needle"));
		search("issue id", "admin", null, params("q", "#" + i1));
		search("issue id not visible", "bob", null, params("q", "#" + i2));
		search("a Han character", "admin", null, params("q", "子"));
		search("too short", "admin", null, params("q", "a"));
		search("subprojects of priv", "admin", "priv", params("q", "needle", "scope", "subprojects"));
		search("priv only", "admin", "priv", params("q", "needle"));
		search("my projects", "carol", null, params("q", "needle", "scope", "my_projects"));
		search("bookmarks", "carol", null, params("q", "needle", "scope", "bookmarks"));
		search("issues only", "carol", null, params("q", "needle", "issues", "1"));
		search("wiki and projects", "admin", null, params("q", "needle", "wiki_pages", "1", "projects", "1"));
		search("open issues", "admin", null, params("q", "needle", "open_issues", "1", "attachments", "1"));
		search("project code", "dave", null, params("q", "NEEDLE-01"));
		compat.sqlOnBoth(pair, "delete from settings where name = 'search_results_per_page'",
				"insert into settings (name, value, updated_on) values ('search_results_per_page', '2', now())");
		search("page 2", "admin", null, params("q", "needle", "page", "2"));
		search("page beyond", "admin", null, params("q", "needle", "page", "9"));
		compat.sqlOnBoth(pair, "delete from settings where name = 'search_results_per_page'");

		// the any_searchable issue filter
		any("all words in pub", "carol", "pub", List.of(f("status_id", "*", ""), f("any_searchable", "~", "needle")));
		any("any word everywhere", "carol", null, List.of(f("status_id", "*", ""), f("any_searchable", "*~", "needle zzz")));
		any("not found, open", "carol", null, List.of(f("status_id", "o", ""), f("any_searchable", "!~", "needle")));
		any("my projects", "carol", null, List.of(f("status_id", "*", ""), f("project_id", "=", "mine"), f("any_searchable", "~", "needle")));
		any("other projects", "admin", null, List.of(f("status_id", "*", ""), f("project_id", "!", projectId("pub")),
				f("any_searchable", "~", "needle")));
		any("nothing found", "admin", null, List.of(f("any_searchable", "~", "zzzz")));
		any("priv and subprojects", "admin", "priv", List.of(f("status_id", "*", ""), f("any_searchable", "~", "needle")));
		any("priv only", "admin", "priv", List.of(f("status_id", "*", ""), f("subproject_id", "!*", ""), f("any_searchable", "~", "needle")));

		assertEquals(List.of(), differences, differences.size() + " differences");
	}

	private String userId(String login) {
		long[] id = new long[1];
		compat.tickets(pair, db -> id[0] = new UserRepository(db.database()).findByLogin(login).orElseThrow().id());
		return String.valueOf(id[0]);
	}

	private String projectId(String identifier) {
		long[] id = new long[1];
		compat.tickets(pair, db -> id[0] = db.database().queryOne(PreparedSql.of("select id from projects where identifier = ?", identifier),
				r -> r.getLong(1)).orElseThrow());
		return String.valueOf(id[0]);
	}
}
