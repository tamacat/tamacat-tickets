/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.query;

import java.util.List;
import java.util.Objects;

/**
 * An issue list request with Redmine's query model (T-104): filters ({@code field operator
 * values}, as stored in {@code queries.filters}), sort criteria ({@code [column, asc|desc]}),
 * page; the column to group by ({@code group_by}, null for none) and the totals
 * ({@code totalable_names}, T-205). {@code projectId} null is the cross-project list.
 */
public record IssueQuery(Long projectId, List<Filter> filters, List<Sort> sort, int page, int perPage, String groupBy,
		List<String> totals) {

	/** One filter: {@code status_id o}, {@code tracker_id = [1, 2]}, {@code due_date >t- [3]}. */
	public record Filter(String field, String operator, List<String> values) {
		public Filter {
			Objects.requireNonNull(field, "field");
			Objects.requireNonNull(operator, "operator");
			values = values == null ? List.of() : List.copyOf(values);
		}
	}

	/** A sort criterion. */
	public record Sort(String column, boolean desc) {
	}

	/** Redmine's default: open issues, newest first. */
	public static final List<Filter> DEFAULT_FILTERS = List.of(new Filter("status_id", "o", List.of("")));
	public static final List<Sort> DEFAULT_SORT = List.of(new Sort("id", true));
	/** Setting {@code per_page_options} default "25,50,100". */
	public static final List<Integer> PER_PAGE_OPTIONS = List.of(25, 50, 100);

	public IssueQuery {
		filters = filters == null ? DEFAULT_FILTERS : List.copyOf(filters);
		sort = sort == null || sort.isEmpty() ? DEFAULT_SORT : List.copyOf(sort);
		page = Math.max(page, 1);
		perPage = perPage <= 0 ? PER_PAGE_OPTIONS.get(0) : Math.min(perPage, 1000);
		groupBy = groupBy == null || groupBy.isBlank() ? null : groupBy;
		totals = totals == null ? List.of() : List.copyOf(totals);
	}

	public IssueQuery(Long projectId, List<Filter> filters, List<Sort> sort, int page, int perPage) {
		this(projectId, filters, sort, page, perPage, null, List.of());
	}

	public static IssueQuery defaults(Long projectId) {
		return new IssueQuery(projectId, DEFAULT_FILTERS, DEFAULT_SORT, 1, PER_PAGE_OPTIONS.get(0));
	}
}
