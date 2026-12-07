/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.Charset;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.issue.query.CsvExport;
import org.tamacat.tickets.issue.query.CsvWriter;
import org.tamacat.tickets.issue.query.IssueQuery;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-210 CSV exports against Redmine 7.0.3's {@code query_to_csv}: the issue list (default, selected
 * and all columns, description and last notes, custom fields, relations, watchers, spent time,
 * hours, dates and times) and the spent time, in English and Japanese, UTF-8 (with a BOM), CP932
 * and ISO-8859-1, with "," or ";": the bytes must be the same.
 */
class CsvExportCompatTest {

	static final String SETUP = """
			User.current = User.find(1)
			Setting.notified_events = []
			pub = Project.find_by_identifier("pub")
			carol = User.find_by_login("carol"); dave = User.find_by_login("dave")
			bug = Tracker.order(:id).first
			prio = IssuePriority.default || IssuePriority.first
			cf = IssueCustomField.create!(name: "区分", field_format: "list", possible_values: ["A", "B,C"], multiple: true, is_for_all: true, tracker_ids: Tracker.pluck(:id))
			ci = IssueCustomField.create!(name: "Num", field_format: "float", is_for_all: true, tracker_ids: Tracker.pluck(:id))
			v = Version.create!(project: pub, name: "v1")
			cat = IssueCategory.create!(project: pub, name: "カテゴリ")
			a = Issue.create!(project: pub, tracker: bug, subject: "親 \\"quoted\\", comma", author: carol, priority: prio, assigned_to: carol,
			  fixed_version: v, category: cat, start_date: Date.new(2026, 11, 1), due_date: Date.new(2026, 11, 30), estimated_hours: 2.5,
			  description: "line1\\nline2 😀", custom_field_values: {cf.id => ["B,C", "A"], ci.id => "1.5"})
			b = Issue.create!(project: pub, tracker: bug, subject: "child", author: carol, priority: prio, parent_issue_id: a.id, estimated_hours: 1, done_ratio: 40)
			c = Issue.create!(project: pub, tracker: bug, subject: "other", author: dave, priority: prio)
			IssueRelation.create!(issue_from: a, issue_to: c, relation_type: "precedes", delay: 2)
			IssueRelation.create!(issue_from: c, issue_to: b, relation_type: "blocks")
			a.reload; a.init_journal(carol, "最初の注記"); a.save!
			a.reload; a.init_journal(carol, "private"); a.private_notes = true; a.save!
			Watcher.create!(watchable: a, user: dave)
			Attachment.create!(file: "x", filename: "f,1.txt", author: carol, container: a, content_type: "text/plain")
			act = TimeEntryActivity.where(project_id: nil).order(:position).first
			TimeEntry.create!(project: pub, issue: b, user: carol, author: carol, hours: 1.25, activity: act, spent_on: Date.new(2026, 11, 2), comments: "a, b")
			TimeEntry.create!(project: pub, issue: a, user: User.find(1), author: carol, hours: 3, activity: act, spent_on: Date.new(2026, 11, 3))
			TimeEntry.create!(project: pub, user: carol, author: carol, hours: 0.5, activity: act, spent_on: Date.new(2026, 11, 4), comments: "改行\\nあり")
			b.reload; b.status = IssueStatus.where(is_closed: true).order(:id).first; b.save!
			puts "OUT:ok #{a.id} #{cf.id} #{ci.id}"
			""";

	static final String[] TIMES = {
			"update issues set created_on = timestamp('2026-11-01 01:02:00') + interval (id * 5) hour,"
					+ " updated_on = timestamp('2026-11-02 13:04:00') + interval (id * 3) hour,"
					+ " closed_on = case when closed_on is null then null else timestamp('2026-11-03 23:59:00') end",
			"update time_entries set created_on = timestamp('2026-11-04 09:30:00') + interval (id * 2) hour" };

	static final String HELPERS = """
			class TtCsv
			  include ERB::Util
			  include ActionView::Helpers
			  include ApplicationHelper
			  include QueriesHelper
			  include Redmine::I18n
			  attr_reader :params
			  def initialize(p) = (@params = ActionController::Parameters.new(p))
			end
			def tt_user(login) = (User.current = login ? User.find_by_login(login) : User.anonymous)
			def tt_q(klass, login, lang, project, filters, sort, cols)
			  tt_user(login); ::I18n.locale = lang
			  q = klass.new(name: "_", project: project && Project.find_by_identifier(project)); q.filters = {}
			  filters.each { |f, op, v| q.add_filter(f, op, v) }
			  q.sort_criteria = sort
			  q.column_names = cols if cols
			  q
			end
			def tt_issues(login, lang, project, filters, sort, cols, enc, sep)
			  q = tt_q(IssueQuery, login, lang, project, filters, sort, cols)
			  issues = q.issues(limit: Setting.issues_export_limit.to_i)
			  [TtCsv.new(encoding: enc, field_separator: sep).query_to_csv(issues, q, {})].pack("m0")
			end
			def tt_times(login, lang, project, filters, sort, cols, enc, sep)
			  q = tt_q(TimeEntryQuery, login, lang, project, filters, sort, cols)
			  [TtCsv.new(encoding: enc, field_separator: sep).query_to_csv(q.results_scope.to_a, q, {})].pack("m0")
			end
			""";

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private static String rb(Object v) {
		return v == null ? "nil" : IssueEditCompatTest.ruby(v);
	}

	private static String rubyFilters(List<IssueQuery.Filter> filters) {
		return "[" + filters.stream().map(f -> "[" + rb(f.field()) + ", " + rb(f.operator()) + ", " + rb(f.values()) + "]")
				.collect(Collectors.joining(", ")) + "]";
	}

	private static String rubySort(List<IssueQuery.Sort> sort) {
		return "[" + sort.stream().map(s -> "[" + rb(s.column()) + ", " + rb(s.desc() ? "desc" : "asc") + "]").collect(Collectors.joining(", "))
				+ "]";
	}

	private void csv(String name, boolean issues, String login, String lang, String project, List<IssueQuery.Filter> filters,
			List<IssueQuery.Sort> sort, List<String> cols, String enc, String sep) {
		String call = (issues ? "tt_issues(" : "tt_times(") + rb(login) + ", " + rb(lang) + ", " + rb(project) + ", " + rubyFilters(filters) + ", "
				+ rubySort(sort) + ", " + rb(cols) + ", " + rb(enc) + ", " + rb(sep) + ")";
		List<String> out = compat.runner.run(pair.redmineDb(), HELPERS + "puts \"OUT:\" + " + call + "\n");
		byte[] expected = Base64.getMimeDecoder().decode(out.isEmpty() ? "" : out.get(out.size() - 1));
		byte[][] actual = new byte[1][];
		compat.tickets(pair, db -> {
			UserAccount u = login == null ? null : new UserRepository(db.database()).findByLogin(login).orElseThrow();
			AccessControl access = u == null ? AccessControl.anonymous(db.database()) : AccessControl.forUser(db.database(), u);
			SettingsRepository settings = new SettingsRepository(db.database());
			QueryContext ctx = QueryContext.of(db.database(), settings, u, null, Clock.systemUTC());
			Long pid = project == null ? null
					: db.database().queryOne(PreparedSql.of("select id from projects where identifier = ?", project), r -> r.getLong(1)).orElseThrow();
			CsvExport e = new CsvExport(db.database(), settings);
			actual[0] = issues ? e.issues(new IssueQuery(pid, filters, sort, 1, 1000), cols, lang, enc, sep, access, ctx)
					: e.timeEntries(pid, filters, sort, cols, lang, enc, sep, access, ctx);
		});
		if (!java.util.Arrays.equals(expected, actual[0])) {
			Charset cs = CsvWriter.charset(enc == null ? (lang.equals("ja") ? "CP932" : "ISO-8859-1") : enc);
			differences.add(name + "\n  redmine:\n" + new String(expected, cs) + "\n  tickets:\n" + new String(actual[0], cs));
		}
	}

	private static IssueQuery.Filter f(String field, String op, String... values) {
		return new IssueQuery.Filter(field, op, List.of(values));
	}

	@Test
	void sameCsvAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("csv");
		String out = null;
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			out = compat.runner.run(db, SETUP).get(0);
		}
		assertTrue(out.startsWith("ok"), out);
		compat.sqlOnBoth(pair, TIMES);
		String cf = out.split(" ")[2];
		String ci = out.split(" ")[3];
		List<IssueQuery.Filter> all = List.of(f("status_id", "*", ""));
		List<IssueQuery.Sort> byId = List.of(new IssueQuery.Sort("id", false));

		csv("issues, default columns, ja, UTF-8", true, "carol", "ja", "pub", all, byId, null, "UTF-8", ",");
		csv("issues, default columns, ja, CP932", true, "carol", "ja", "pub", all, byId, null, null, ",");
		csv("issues everywhere, en, ISO-8859-1, semicolon", true, "carol", "en", null, all, byId, null, null, ";");
		csv("issues, all columns and blocks, ja", true, "carol", "ja", "pub", all, byId, List.of("all_inline", "description", "last_notes"),
				"UTF-8", ",");
		csv("issues, all columns, en, as dave", true, "dave", "en", "pub", all, byId, List.of("all_inline", "last_notes"), "UTF-8", ",");
		csv("issues, all columns, admin", true, "admin", "en", null, List.of(f("status_id", "*", ""), f("project_id", "=", "mine")),
				List.of(new IssueQuery.Sort("subject", true)), List.of("all_inline"), "UTF-8", ",");
		csv("issues, selected columns", true, "carol", "ja", "pub", List.of(f("status_id", "o", "")), List.of(new IssueQuery.Sort("priority", true)),
				List.of("subject", "cf_" + cf, "cf_" + ci, "relations", "spent_hours", "total_spent_hours", "estimated_remaining_hours",
						"total_estimated_hours", "watcher_users", "attachments", "parent.subject", "last_updated_by"), "UTF-8", ",");
		csv("time entries, default, ja", false, "carol", "ja", "pub", List.of(f("spent_on", "*")), List.of(new IssueQuery.Sort("spent_on", true)),
				null, "UTF-8", ",");
		csv("time entries, all, en, ISO-8859-1", false, "carol", "en", null, List.of(f("spent_on", "*")),
				List.of(new IssueQuery.Sort("spent_on", false)), List.of("all_inline"), null, ",");
		csv("time entries, all, ja, CP932, as dave", false, "dave", "ja", "pub", List.of(f("spent_on", "*")),
				List.of(new IssueQuery.Sort("hours", true)), List.of("all_inline"), null, ";");
		compat.sqlOnBoth(pair, "delete from settings where name in ('date_format', 'time_format')",
				"insert into settings (name, value, updated_on) values ('date_format', '%d %b %Y', now())",
				"insert into settings (name, value, updated_on) values ('time_format', '%I:%M %p', now())");
		csv("issues, date and time settings, ja", true, "carol", "ja", "pub", all, byId, List.of("start_date", "due_date", "created_on"), "UTF-8",
				",");
		csv("issues, date and time settings, en", true, "carol", "en", "pub", all, byId, List.of("start_date", "due_date", "created_on"), "UTF-8",
				",");

		assertEquals(List.of(), differences, differences.size() + " differences");
	}
}
