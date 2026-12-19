/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.activity.ActivityService;
import org.tamacat.tickets.format.FormatContext;
import org.tamacat.tickets.format.TextFormatter;
import org.tamacat.tickets.issue.IssueDetailService;
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.issue.query.CsvExport;
import org.tamacat.tickets.issue.query.IssueQuery;
import org.tamacat.tickets.issue.query.IssueQueryService;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.mail.MailQueue;
import org.tamacat.tickets.mail.Notifier;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.project.ProjectSettingsService;
import org.tamacat.tickets.reaction.ReactionService;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.timelog.TimeEntryService;
import org.tamacat.tickets.timelog.TimeReport;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;
import org.tamacat.tickets.user.UserRepository;
import org.tamacat.tickets.version.CategoryService;

/**
 * C-04 {@code user_format} against Redmine 7.0.3: for each of the nine formats, and one that does
 * not exist, the names and their order on the same database. Names: every user, groups, the
 * anonymous user. Order: issues and spent time sorted by user, issue groups, watchers, the lists
 * of assignees, members and users who log time. Also the names in the history, the activity,
 * reactions, links to users in texts, the CSV exports, the spent time report and mails (From).
 */
class UserFormatCompatTest {

	static final List<String> FORMATS = List.of("firstname_lastname", "firstname_lastinitial", "firstinitial_lastname", "firstname",
			"lastname_firstname", "lastnamefirstname", "lastname_comma_firstname", "lastname", "username", "no_such_format");

	/**
	 * Names whose order depends on the format: kanji, accents, lower case, several words, initials,
	 * two users with the same last name, and a group whose name falls between the users'.
	 */
	static final String SETUP = """
			ActionMailer::Base.perform_deliveries = false
			User.current = admin = User.find(1)
			Setting.notified_events = []
			Setting.issue_group_assignment = "1"
			Setting.reactions_enabled = "1"
			role = Role.where(builtin: 0).order(:id).first
			mods = Redmine::AccessControl.available_project_modules.map(&:to_s)
			p = Project.create!(name: "Names", identifier: "names", enabled_module_names: mods, tracker_ids: Tracker.pluck(:id))
			users = [["w-taro", "太郎", "山田"], ["d-jiro", "次郎", "山田"], ["z-anna", "Anna", "阿部"], ["k-bob", "Bob", "Adams"],
			 ["a-jean", "Jean-Marc", "O'Brien"], ["x-mary", "mary ann", "van der Berg"], ["e-elodie", "Élodie", "Émard"],
			 ["c-john", "J. R.", "Smith"], ["b-zoe", "Zoe2", "carter"]].map do |l, f, n|
			  u = User.new(firstname: f, lastname: n, mail: "#{l}@example.com"); u.login = l; u.password = "Password123!"; u.save!; u
			end
			g = Group.new(lastname: "Middle"); g.save!
			outside = [["o-ken", "健", "佐藤"], ["n-liz", "liz", "Baker"], ["y-max", "Max", "Young"], ["q-eva", "Éva", "Ôno"]].map do |l, f, n|
			  u = User.new(firstname: f, lastname: n, mail: "#{l}@example.com"); u.login = l; u.password = "Password123!"; u.save!; u
			end
			Group.new(lastname: "Nobody").save!
			(users + [g]).each { |u| Member.create!(project: p, principal: u, role_ids: [role.id]) }
			cf = IssueCustomField.create!(name: "Reviewer", field_format: "user", is_for_all: true, tracker_ids: Tracker.pluck(:id))
			prio = IssuePriority.default || IssuePriority.first
			act = TimeEntryActivity.where(project_id: nil).order(:position).first
			issues = users.each_with_index.map do |u, n|
			  i = Issue.create!(project: p, tracker: Tracker.order(:id).first, subject: "by #{u.login}", author: u, priority: prio,
			    assigned_to: (n == 0 ? g : n == 1 ? nil : users[-n]), custom_field_values: {cf.id => users[(n + 3) % users.size].id.to_s})
			  TimeEntry.create!(project: p, issue: i, user: u, author: users[-n - 1], hours: 1, activity: act, spent_on: Date.new(2026, 11, 2))
			  i
			end
			first = issues.first
			(users + [g]).each { |u| first.add_watcher(u) unless first.watcher_user_ids.include?(u.id) } # authors watch theirs already
			users.each do |u|
			  first.reload; first.init_journal(u, "note"); first.assigned_to = u; first.save!
			  Reaction.create!(reactable: first, user: u)
			end
			first.reload; first.init_journal(admin, ""); first.assigned_to = g; first.save!
			issues.each { |i| i.add_watcher(users[3]) unless i.watcher_user_ids.include?(users[3].id) } # each mail has a recipient
			Setting.notified_events = ["issue_added"]
			puts "OUT:ok #{p.id} #{first.id} #{cf.id}"
			""";

	static final List<String> TEXTS = List.of("by user:w-taro", "hi @x-mary and @e-elodie", "user:c-john, user:a-jean");

	/** Prints one line per question: the format, the question and the answer in base64 (a list: one item per line). */
	private static String questions(long projectId, long issueId, long fieldId) {
		return CsvExportCompatTest.HELPERS + """
				ActionMailer::Base.perform_deliveries = false
				class TtText
				  include ERB::Util
				  include Rails.application.routes.url_helpers
				  include ActionView::Helpers
				  include ApplicationHelper
				  include Redmine::I18n
				  def controller = nil
				end
				texts = %s
				formats = %s
				formats.each do |fmt|
				  Setting.where(name: "user_format").delete_all
				  Setting.create!(name: "user_format", value: fmt)
				  Setting.clear_cache
				  User.current = User.find(1)
				  ::I18n.locale = :en
				  out = lambda { |key, list| puts "OUT:#{fmt}\\t#{key}\\t" + [Array(list).map(&:to_s).join("\\n")].pack("m0") }
				  p = Project.find(%d); i = Issue.find(%d); cf = IssueCustomField.find(%d)
				  displayed = lambda { |c| c.sort.partition { |x| x.is_a?(User) }.flatten.map(&:name) }

				  out.call("names", Principal.where(type: %%w[User AnonymousUser Group]).order(:id).map { |x| "#{x.id} #{x.name}" })
				  q = lambda do |sort, group = nil|
				    x = IssueQuery.new(name: "_", project: p); x.filters = {}; x.sort_criteria = sort; x.group_by = group; x
				  end
				  %%w[author assigned_to].each do |c|
				    %%w[asc desc].each { |d| out.call("issues by #{c} #{d}", q.call([[c, d], ["id", "asc"]]).issues.map { |x| "#{x.id} #{x.author} / #{x.assigned_to}" }) }
				    x = q.call([["id", "asc"]], c); counts = x.result_count_by_group
				    out.call("groups by #{c}", x.issues.map(&c.to_sym).uniq.map { |u| "#{u&.name} #{counts[u]}" })
				  end
				  out.call("watchers", i.watcher_users.sorted.map(&:name))
				  out.call("assignees", displayed.call(i.assignable_users))
				  out.call("new issue's watchers", displayed.call(p.principals.assignable_watchers.to_a))
				  out.call("user field", cf.possible_values_options(i).map(&:first).reject { |n| n.start_with?("<<") })
				  out.call("activity authors", Query.new(project: p).users.select(&:active?).map(&:name))
				  out.call("category assignees", displayed.call(p.assignable_users.to_a))
				  out.call("default assignees", displayed.call(p.assignable_users.to_a))
				  out.call("time entry users", displayed.call(TimeEntry.new(project: p).assignable_users))
				  by_role = p.principals_by_role
				  out.call("overview members", by_role.keys.sort.flat_map { |r| [r.name] + by_role[r].sort.map(&:name) })
				  out.call("settings members", p.memberships.preload(:project).sorted.to_a.map { |m| m.principal.name })
				  out.call("new members", Principal.active.visible.sorted.not_member_of(p).where(type: %%w[User Group]).map(&:name))
				  out.call("history", i.visible_journals_with_index.flat_map { |j|
				    [j.user.name] + j.details.select { |d| d.prop_key == "assigned_to_id" }.map { |d|
				      [d.old_value, d.value].map { |v| v.present? ? Principal.find(v).name : "" }.join(" -> ") } })
				  out.call("reactions", i.reaction_detail.visible_users.take(10).map(&:name))
				  %%w[user author].each do |c|
				    %%w[asc desc].each do |d|
				      t = TimeEntryQuery.new(name: "_", project: p); t.filters = {}; t.sort_criteria = [[c, d], ["id", "asc"]]
				      out.call("time entries by #{c} #{d}", t.results_scope.to_a.map { |x| "#{x.id} #{x.user} / #{x.author}" })
				    end
				  end
				  out.call("report", p.time_entries.map { |t| "#{t.user_id} #{t.user.name}" }.sort)
				  f = Redmine::Activity::Fetcher.new(User.current, project: p); f.scope = ["issues", "time_entries"]
				  out.call("activity", f.events(nil, nil).map { |e| "#{e.class.name.sub("TimeEntry", "time_entry").downcase} #{e.id} #{e.event_author.name}" }.sort)
				  h = TtText.new
				  out.call("texts", texts.map { |t| ActionView::Base.full_sanitizer.sanitize(h.textilizable(t, object: i, project: p)).gsub("&#39;", "'").strip })
				  out.call("mail from", Issue.where(project_id: p.id).order(:id).map { |x| Mailer.issue_add(User.find_by_login("k-bob"), x)[:from].display_names.first })
				  User.current = User.find(1)
				  puts "OUT:#{fmt}\\tissues csv\\t" + tt_issues("admin", "en", "names", [["status_id", "*", [""]]], [["author", "asc"]], ["all_inline", "last_notes"], "UTF-8", ",")
				  puts "OUT:#{fmt}\\ttime entries csv\\t" + tt_times("admin", "en", "names", [["spent_on", "*", [""]]], [["user", "asc"]], ["all_inline"], "UTF-8", ",")
				end
				""".formatted(IssueEditCompatTest.ruby(TEXTS), IssueEditCompatTest.ruby(FORMATS), projectId, issueId, fieldId);
	}

	private static IssueQuery query(long projectId, String column, boolean desc, String groupBy) {
		List<IssueQuery.Sort> sort = column.equals("id") ? List.of(new IssueQuery.Sort("id", false))
				: List.of(new IssueQuery.Sort(column, desc), new IssueQuery.Sort("id", false));
		return new IssueQuery(projectId, List.of(), sort, 1, 1000, groupBy, List.of());
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}

	private static <T> List<String> map(List<T> list, Function<T, String> f) {
		return list.stream().map(f).toList();
	}

	/** The answers of tamacat-tickets with the format that is in the settings. */
	private static Map<String, String> answers(Database db, long pid, long issueId, long fieldId) {
		Map<String, String> out = new LinkedHashMap<>();
		Clock clock = Clock.systemUTC();
		SettingsRepository settings = new SettingsRepository(db);
		UserAccount admin = new UserRepository(db).findByLogin("admin").orElseThrow();
		AccessControl access = AccessControl.forUser(db, admin);
		QueryContext ctx = QueryContext.of(db, settings, admin, null, clock);

		UserNames names = UserNames.of(db);
		put(out, "names", db.queryList(PreparedSql.of("select id, type, firstname, lastname, login from users"
				+ " where type in ('User', 'AnonymousUser', 'Group') order by id"),
				r -> r.getLong(1) + " " + names.principal(r.getString(2), r.getString(3), r.getString(4), r.getString(5))));
		IssueQueryService issues = new IssueQueryService(db, settings);
		for (String c : List.of("author", "assigned_to")) {
			for (boolean desc : new boolean[] { false, true }) {
				put(out, "issues by " + c + (desc ? " desc" : " asc"), map(issues.run(query(pid, c, desc, null), access, ctx).issues(),
						i -> i.id() + " " + i.authorName() + " / " + nz(i.assignedToName())));
			}
			List<IssueQueryService.Group> groups = issues.groups(query(pid, "id", false, c), access, ctx);
			Map<Object, String> labels = issues.groupLabels(c, groups.stream().map(IssueQueryService.Group::value).toList());
			put(out, "groups by " + c, map(groups, g -> (g.value() == null ? "" : labels.get(g.value())) + " " + g.count()));
		}
		IssueDetailService.IssueDetail detail = new IssueDetailService(db, settings).detail(issueId, access, admin);
		put(out, "watchers", map(detail.watchers(), w -> w.name()));
		IssueEditService edit = new IssueEditService(db, settings, clock);
		IssueEditService.Form form = edit.form(admin, issueId, Map.of());
		put(out, "assignees", map(form.assignees(), o -> o.name()));
		put(out, "new issue's watchers", map(edit.form(admin, null, Map.of("project_id", String.valueOf(pid))).watchers(), o -> o.name()));
		put(out, "user field", map(form.customFields().stream().filter(f -> f.id() == fieldId).findFirst().orElseThrow().options(), o -> o.name()));
		ActivityService activity = new ActivityService(db, settings, clock);
		put(out, "activity authors", map(activity.authors(new ProjectOverviewService(db, settings).visibleProject("names", access), admin, access),
				a -> a.name()));
		put(out, "category assignees", map(new CategoryService(db, settings).assignable(pid), o -> o.name()));
		ProjectSettingsService.Settings ps = new ProjectSettingsService(db, settings, clock).settings(pid, admin);
		put(out, "default assignees", map(ps.assignables(), o -> o.name()));
		TimeEntryService time = new TimeEntryService(db, settings, clock);
		put(out, "time entry users", map(time.form(admin, pid).users(), o -> o.name()));
		List<String> members = new ArrayList<>();
		new ProjectOverviewService(db, settings).overview("names", access).members().forEach(r -> {
			members.add(r.roleName());
			r.principals().forEach(x -> members.add(x.name()));
		});
		put(out, "overview members", members);
		put(out, "settings members", map(ps.members(), m -> m.name()));
		List<Long> builtin = db.queryList(PreparedSql.of("select id from users where type like 'Group_%'"), r -> r.getLong(1));
		put(out, "new members", map(ps.principals().stream().filter(o -> !builtin.contains(o.id())).toList(), o -> o.name()));
		List<String> history = new ArrayList<>();
		for (IssueDetailService.JournalView j : detail.journals()) {
			history.add(j.userName());
			j.details().stream().filter(d -> "assigned_to_id".equals(d.propKey())).forEach(d -> history.add(
					(d.oldValue() == null ? "" : d.oldValue().text()) + " -> " + (d.newValue() == null ? "" : d.newValue().text())));
		}
		put(out, "history", history);
		put(out, "reactions", new ReactionService(db, settings, clock).detail(access, admin, ReactionService.ISSUE, issueId).names());
		for (String c : List.of("user", "author")) {
			for (boolean desc : new boolean[] { false, true }) {
				put(out, "time entries by " + c + (desc ? " desc" : " asc"), map(time.query(pid, List.of(), List.of(new IssueQuery.Sort(c, desc),
						new IssueQuery.Sort("id", false)), 1, 1000, access, ctx).entries(), t -> t.id() + " " + t.userName() + " / " + t.authorName()));
			}
		}
		put(out, "report", new TimeReport(db, settings).run(pid, List.of(), List.of("user"), "month", access, ctx).names().get("user").entrySet()
				.stream().map(e -> e.getKey() + " " + e.getValue()).sorted().toList());
		put(out, "activity", activity.events(List.of("issues", "time_entries"), null, null,
				new ProjectOverviewService(db, settings).visibleProject("names", access), true, null, admin, access).stream()
				.map(e -> e.provider() + " " + e.id() + " " + e.authorName()).sorted().toList());
		TextFormatter formatter = new TextFormatter(db, settings);
		FormatContext format = new FormatContext(access, admin, pid, List.of(), "");
		put(out, "texts", map(TEXTS, t -> Jsoup.parse(formatter.toHtml(t, format)).text()));
		// the event of each issue: the From name is its author's
		Notifier notifier = new Notifier(db, settings, (lang, key) -> key, new MailQueue.Memory(), clock);
		List<Long> ids = db.queryList(PreparedSql.of("select id from issues where project_id = ? order by id", pid), r -> r.getLong(1));
		put(out, "mail from", map(ids, id -> {
			String from = notifier.build(new MailEvents.IssueAdded(id)).get(0).from();
			return from.substring(0, from.lastIndexOf('<')).strip().replaceAll("^\"|\"$", "");
		}));
		CsvExport csv = new CsvExport(db, settings);
		out.put("issues csv", new String(csv.issues(new IssueQuery(pid, List.of(new IssueQuery.Filter("status_id", "*", List.of(""))),
				List.of(new IssueQuery.Sort("author", false)), 1, 1000), List.of("all_inline", "last_notes"), "en", "UTF-8", ",", access, ctx),
				StandardCharsets.UTF_8));
		out.put("time entries csv", new String(csv.timeEntries(pid, List.of(new IssueQuery.Filter("spent_on", "*", List.of(""))),
				List.of(new IssueQuery.Sort("user", false)), List.of("all_inline"), "en", "UTF-8", ",", access, ctx), StandardCharsets.UTF_8));
		return out;
	}

	private static void put(Map<String, String> out, String key, List<String> list) {
		out.put(key, String.join("\n", list));
	}

	@Test
	void sameNamesAsRedmine() {
		Compat compat = Compat.require();
		String shared = compat.shared("userformat");
		String[] ids = compat.runner.run(shared, SETUP).get(0).split(" ");
		assertEquals("ok", ids[0], String.join(" ", ids));
		long projectId = Long.parseLong(ids[1]);
		long issueId = Long.parseLong(ids[2]);
		long fieldId = Long.parseLong(ids[3]);
		Map<String, Map<String, String>> expected = new LinkedHashMap<>();
		for (String line : compat.runner.run(shared, questions(projectId, issueId, fieldId))) {
			String[] x = line.split("\t", -1);
			expected.computeIfAbsent(x[0], k -> new LinkedHashMap<>()).put(x[1],
					new String(Base64.getMimeDecoder().decode(x[2]), StandardCharsets.UTF_8));
		}
		assertEquals(FORMATS, List.copyOf(expected.keySet()));

		List<String> differences = new ArrayList<>();
		try (RedmineDatabase rdb = RedmineDatabase.open(compat.config(shared, false))) {
			Database db = rdb.database();
			for (String format : FORMATS) {
				db.update(PreparedSql.of("delete from settings where name = 'user_format'"));
				db.update(PreparedSql.of("insert into settings (name, value, updated_on) values ('user_format', ?, now())", format));
				Map<String, String> actual = answers(db, projectId, issueId, fieldId);
				assertEquals(expected.get(format).keySet(), actual.keySet(), "the same questions");
				expected.get(format).forEach((key, redmine) -> {
					assertTrue(!redmine.isBlank(), format + " " + key + " has an answer");
					if (!redmine.equals(actual.get(key))) {
						differences.add(format + ", " + key + "\n    redmine: " + redmine.replace("\n", " | ") + "\n    tickets: "
								+ actual.get(key).replace("\n", " | "));
					}
				});
			}
		}
		// the formats really differ: 9 sets of names (the unknown one is the default)
		assertEquals(9, expected.values().stream().map(m -> m.get("names")).distinct().count());
		assertEquals(List.of(), differences, differences.size() + " differences");
	}
}
