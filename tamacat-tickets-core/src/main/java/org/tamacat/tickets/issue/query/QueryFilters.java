/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.query;

import java.util.List;

import org.tamacat.tickets.permission.SqlFragment;

/**
 * Redmine's {@code Query#sql_for_field} by filter type, shared by the queries of other objects
 * (time entries): the same operators and SQL as the issue query.
 */
public final class QueryFilters {

	private QueryFilters() {
	}

	/** {@code =} / {@code !} on a list (ids or strings); {@code *} / {@code !*} for an optional list. */
	public static SqlFragment list(String column, IssueQuery.Filter f, boolean optional) {
		return switch (f.operator()) {
		case "*" -> SqlFragment.of(column + " IS NOT NULL");
		case "!*" -> SqlFragment.of(column + " IS NULL");
		default -> IssueQueryService.listFilter(column, f.operator(), f.values(), f);
		};
	}

	/** Text operators ({@code ~ !~ ^ $ * !*}, words). */
	public static SqlFragment text(String column, IssueQuery.Filter f) {
		return IssueQueryService.textFilter(column, f.operator(), f.values().isEmpty() ? "" : f.values().get(0));
	}

	/** Number operators on a decimal column ({@code = >= <= >< * !*}). */
	public static SqlFragment hours(String column, IssueQuery.Filter f) {
		return IssueQueryService.numberFilter(column, f.operator(), f.values(), IssueQueryService.Type.HOUR, f);
	}

	/** Date operators (absolute and relative to today in the user's time zone). */
	public static SqlFragment date(String column, IssueQuery.Filter f, QueryContext ctx) {
		return IssueQueryService.dateFilter(column, f.operator(), f.values(), ctx, f);
	}

	/** Ruby's {@code map(&:to_i)}. */
	public static List<Long> ids(List<String> values) {
		return IssueQueryService.longs(values);
	}
}
