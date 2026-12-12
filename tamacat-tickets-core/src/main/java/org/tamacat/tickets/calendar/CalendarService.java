/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.calendar;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.sql.Database;
import org.tamacat.tickets.issue.query.IssueQuery;
import org.tamacat.tickets.issue.query.IssueQueryService;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;

/**
 * Redmine 7.0.3's calendar (T-605): {@code CalendarsController#show} and
 * {@code Redmine::Helpers::Calendar}. A month from its week's first day to the last week's last
 * day, with the issues of the query starting or due in it and the visible versions of the query's
 * projects whose date is in it. Read only; {@code view_calendar} in the project (or some project).
 */
public final class CalendarService {

	public static final String MODULE = "calendar";

	/** The month shown: {@code startdt} .. {@code enddt}, the first day of the week (1 Monday .. 7 Sunday). */
	public record Month(int year, int month, LocalDate start, LocalDate end, int firstWday) {
	}

	public record Version(long id, String name, LocalDate effectiveDate, long projectId, String projectName, String projectIdentifier,
			String sharing) {
	}

	private final Database db;
	private final SettingsRepository settings;

	public CalendarService(Database db, SettingsRepository settings) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
	}

	/**
	 * The year and month asked ({@code year} &gt; 1900, {@code month} 1..12, else today's) and the
	 * days shown.
	 */
	public Month month(String year, String month, LocalDate today) {
		int y = today.getYear();
		int m = today.getMonthValue();
		long yy = rubyToI(year);
		if (yy > 1900) {
			y = (int) Math.min(yy, 9999);
			long mm = rubyToI(month);
			m = mm > 0 && mm < 13 ? (int) mm : today.getMonthValue();
		}
		int first = firstWday();
		int last = (first + 5) % 7 + 1;
		LocalDate startOfMonth = LocalDate.of(y, m, 1);
		LocalDate endOfMonth = startOfMonth.with(TemporalAdjusters.lastDayOfMonth());
		LocalDate start = startOfMonth.minusDays(Math.floorMod(startOfMonth.getDayOfWeek().getValue() - first, 7));
		LocalDate end = endOfMonth.plusDays(Math.floorMod(last - endOfMonth.getDayOfWeek().getValue(), 7));
		return new Month(y, m, start, end, first);
	}

	/** {@code Calendar#first_wday}: the setting when 1, 6 or 7, else the language's (7 in English and Japanese). */
	public int firstWday() {
		int s = settings.getInt("start_of_week", 0);
		return s == 1 || s == 6 || s == 7 ? s : DayOfWeek.SUNDAY.getValue();
	}

	/** {@code non_working_week_days} (1 Monday .. 7 Sunday). */
	public List<Integer> nonWorkingDays() {
		return settings.getStringList("non_working_week_days", List.of("6", "7")).stream().map(String::strip).filter(x -> x.matches("\\d+"))
				.map(Integer::valueOf).toList();
	}

	/** The issues starting or due in the month (see {@link IssueQueryService#startingOrDue}). */
	public List<IssueQueryService.Row> issues(IssueQuery query, AccessControl access, QueryContext ctx, Month m) {
		return new IssueQueryService(db, settings).startingOrDue(query, access, ctx, m.start(), m.end());
	}

	/**
	 * {@code IssueQuery#versions}: {@code Version.visible} (view_issues in the version's project) in
	 * the query's projects ({@code project_statement}), dated in the month.
	 */
	public List<Version> versions(IssueQuery query, AccessControl access, Month m) {
		List<SqlFragment> parts = new ArrayList<>();
		parts.add(access.projectCondition("view_issues"));
		IssueQuery.Filter subproject = query.filters().stream().filter(f -> f.field().equals("subproject_id")).findFirst().orElse(null);
		SqlFragment ps = new IssueQueryService(db, settings).projectStatement(query.projectId(), subproject);
		if (ps != null) {
			parts.add(ps);
		}
		parts.add(SqlFragment.of("versions.effective_date BETWEEN ? AND ?", m.start(), m.end()));
		PreparedSql sql = SqlFragment.join("AND", parts).toSql("select versions.id, versions.name, versions.effective_date, projects.id,"
				+ " projects.name, projects.identifier, versions.sharing from versions join projects on projects.id = versions.project_id where")
				.append("order by versions.id");
		return db.queryList(sql, r -> new Version(r.getLong(1), r.getString(2), r.getLocalDate("effective_date"), r.getLong(4), r.getString(5),
				r.getString(6), r.getString(7)));
	}

	/** Ruby's {@code String#to_i}: the leading integer, else 0. */
	static long rubyToI(String s) {
		if (s == null) {
			return 0;
		}
		java.util.regex.Matcher x = java.util.regex.Pattern.compile("\\A\\s*([+-]?\\d+)").matcher(s);
		if (!x.find()) {
			return 0;
		}
		try {
			return Long.parseLong(x.group(1));
		} catch (NumberFormatException e) {
			return x.group(1).startsWith("-") ? Long.MIN_VALUE : Long.MAX_VALUE;
		}
	}
}
