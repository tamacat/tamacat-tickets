/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.timelog;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.issue.query.IssueQuery;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserNames;

/**
 * The spent time report (T-203, {@code Redmine::Helpers::TimeReport}): the hours of the entries
 * a time entry query selects, summed by up to three criteria (project, status, version,
 * category, user, tracker, activity, issue) and by period (year, month, week, day). Custom field
 * criteria are not here yet.
 */
public final class TimeReport {

	/** Criteria and their SQL (Redmine's available_criteria). */
	public static final Map<String, String> CRITERIA = new LinkedHashMap<>();
	static {
		CRITERIA.put("project", "time_entries.project_id");
		CRITERIA.put("status", "issues.status_id");
		CRITERIA.put("version", "issues.fixed_version_id");
		CRITERIA.put("category", "issues.category_id");
		CRITERIA.put("user", "time_entries.user_id");
		CRITERIA.put("tracker", "issues.tracker_id");
		CRITERIA.put("activity", "COALESCE(enumerations.parent_id, enumerations.id)");
		CRITERIA.put("issue", "time_entries.issue_id");
	}

	public static final List<String> COLUMNS = List.of("year", "month", "week", "day");

	/** Hours of one combination of criteria values in one period. */
	public record Row(List<Long> values, String period, double hours) {
	}

	/** The report: criteria, period type, the periods from the first to the last entry (at most 100), rows, total, names of the values. */
	public record Report(List<String> criteria, String columns, List<String> periods, List<Row> rows, double totalHours,
			Map<String, Map<Long, String>> names) {
	}

	private final Database db;
	private final SettingsRepository settings;

	public TimeReport(Database db, SettingsRepository settings) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
	}

	public Report run(Long projectId, List<IssueQuery.Filter> filters, List<String> criteria, String columns, AccessControl access,
			QueryContext ctx) {
		List<String> crit = criteria.stream().filter(CRITERIA::containsKey).distinct().toList();
		String cols = COLUMNS.contains(columns) ? columns : "month";
		if (crit.isEmpty()) {
			return new Report(crit, cols, List.of(), List.of(), 0, Map.of());
		}
		TimeEntryService entries = new TimeEntryService(db, settings, java.time.Clock.systemUTC());
		SqlFragment where = entries.where(projectId, filters, access, ctx);
		List<Object> args = new ArrayList<>(access.issueVisibleCondition().args());
		args.addAll(where.args());
		List<String> groups = new ArrayList<>(crit.stream().map(CRITERIA::get).toList());
		groups.addAll(List.of("time_entries.tyear", "time_entries.tmonth", "time_entries.tweek", "time_entries.spent_on"));
		String g = String.join(", ", groups);
		int n = crit.size();
		List<Object[]> raw = db.queryList(PreparedSql.of("select " + g + ", sum(time_entries.hours)" + TimeEntryService.FROM
				+ TimeEntryService.issueJoin(access) + " where " + where.sql() + " group by " + g, args.toArray()), r -> {
					Object[] o = new Object[n + 5];
					for (int i = 0; i < n; i++) {
						o[i] = r.getNullableLong(i + 1);
					}
					o[n] = r.getInt(n + 1);
					o[n + 1] = r.getInt(n + 2);
					o[n + 2] = r.getInt(n + 3);
					o[n + 3] = r.getLocalDate(n + 4);
					o[n + 4] = r.getDouble(n + 5);
					return o;
				});
		List<Row> rows = new ArrayList<>();
		double total = 0;
		LocalDate min = null;
		LocalDate max = null;
		for (Object[] o : raw) {
			List<Long> values = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				values.add((Long) o[i]);
			}
			LocalDate spent = (LocalDate) o[n + 3];
			String period = switch (cols) {
			case "year" -> String.valueOf(o[n]);
			case "week" -> spent.get(IsoFields.WEEK_BASED_YEAR) + "-" + o[n + 2];
			case "day" -> spent.toString();
			default -> o[n] + "-" + o[n + 1];
			};
			double h = (Double) o[n + 4];
			rows.add(new Row(values, period, h));
			total += h;
			min = min == null || spent.isBefore(min) ? spent : min;
			max = max == null || spent.isAfter(max) ? spent : max;
		}
		LocalDate today = ctx.today();
		List<String> periods = periods(cols, min == null ? today : min, max == null ? today : max);
		return new Report(crit, cols, periods, rows, total, names(crit, rows));
	}

	/** The periods from the first day to the last (at most 100), as Redmine lists them. */
	static List<String> periods(String columns, LocalDate from, LocalDate to) {
		List<String> out = new ArrayList<>();
		LocalDate d = from;
		while (!d.isAfter(to) && out.size() < 100) {
			switch (columns) {
			case "year" -> {
				out.add(String.valueOf(d.getYear()));
				d = d.plusYears(1).with(TemporalAdjusters.firstDayOfYear());
			}
			case "week" -> {
				out.add(d.get(IsoFields.WEEK_BASED_YEAR) + "-" + d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
				d = d.plusDays(7).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
			}
			case "day" -> {
				out.add(d.toString());
				d = d.plusDays(1);
			}
			default -> {
				out.add(d.getYear() + "-" + d.getMonthValue());
				d = d.plusMonths(1).with(TemporalAdjusters.firstDayOfMonth());
			}
			}
		}
		return out;
	}

	/** The names of the values that appear (format_criteria_value). */
	private Map<String, Map<Long, String>> names(List<String> crit, List<Row> rows) {
		Map<String, Map<Long, String>> out = new LinkedHashMap<>();
		for (int i = 0; i < crit.size(); i++) {
			String c = crit.get(i);
			int idx = i;
			List<Long> ids = rows.stream().map(r -> r.values().get(idx)).filter(Objects::nonNull).distinct().toList();
			Map<Long, String> m = new LinkedHashMap<>();
			if (!ids.isEmpty()) {
				String sql = switch (c) {
				case "project" -> "select id, name from projects where";
				case "status" -> "select id, name from issue_statuses where";
				case "version" -> "select id, name from versions where";
				case "category" -> "select id, name from issue_categories where";
				case "user" -> "select id, firstname, lastname, login from users where";
				case "tracker" -> "select id, name from trackers where";
				case "activity" -> "select id, name from enumerations where";
				default -> "select i.id, concat(t.name, ' #', i.id, ': ', i.subject) from issues i join trackers t on t.id = i.tracker_id where";
				};
				UserNames userNames = c.equals("user") ? UserNames.of(db) : null;
				String col = c.equals("issue") ? "i.id" : "id";
				db.queryList(SqlFragment.in(col, ids).toSql(sql), r -> new Object[] { r.getLong(1),
						userNames == null ? r.getString(2) : userNames.name(r.getString(2), r.getString(3), r.getString(4)) })
						.forEach(o -> m.put((Long) o[0], (String) o[1]));
			}
			out.put(c, m);
		}
		return out;
	}
}
