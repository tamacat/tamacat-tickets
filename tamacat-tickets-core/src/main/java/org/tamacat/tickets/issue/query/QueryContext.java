/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.query;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.issue.RailsTimeZones;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;

/**
 * What a query needs to know about the user (Redmine's {@code User.current}): the user id and
 * groups for "me", the time zone and today's date for date filters, the first day of the week.
 *
 * @param userId         null for an anonymous visitor ("me" then matches nothing)
 * @param zone           {@code user_preferences.time_zone}, else the server's ({@code Time.local}; UTC by default)
 * @param firstDayOfWeek 1 Monday .. 7 Sunday ({@code start_of_week}, else the language's: 7 for en / ja)
 * @param userZone       whether the zone is the user's ({@code User#time_zone} set): Redmine then converts
 *                       timestamps to dates with {@code CONVERT_TZ} when grouping
 */
public record QueryContext(Long userId, List<Long> groupIds, ZoneId zone, LocalDate today, int firstDayOfWeek, boolean userZone) {

	public QueryContext(Long userId, List<Long> groupIds, ZoneId zone, LocalDate today, int firstDayOfWeek) {
		this(userId, groupIds, zone, today, firstDayOfWeek, false);
	}

	public static QueryContext of(Database db, SettingsRepository settings, UserAccount user, ZoneId serverZone, Clock clock) {
		ZoneId zone = serverZone == null ? ZoneOffset.UTC : serverZone;
		List<Long> groups = List.of();
		Long id = null;
		boolean userZone = false;
		if (user != null) {
			id = user.id();
			groups = db.queryList(PreparedSql.of("select group_id from groups_users where user_id = ? order by group_id", user.id()),
					r -> r.getLong(1));
			java.util.Optional<ZoneId> own = db.queryOne(PreparedSql.of("select time_zone from user_preferences where user_id = ? order by id limit 1",
					user.id()), r -> r.getString(1)).flatMap(RailsTimeZones::zone);
			userZone = own.isPresent();
			zone = own.orElse(zone);
		}
		int start = settings.getInt("start_of_week", 0);
		int firstDay = start >= 1 && start <= 7 ? start : DayOfWeek.SUNDAY.getValue();
		return new QueryContext(id, groups, zone, LocalDate.now(clock.withZone(zone)), firstDay, userZone);
	}
}
