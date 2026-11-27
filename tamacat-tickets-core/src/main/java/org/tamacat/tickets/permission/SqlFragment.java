/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.permission;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.tamacat.dao.PreparedSql;

/** A piece of a WHERE clause with its bound values (the dao binds every value). */
public record SqlFragment(String sql, List<Object> args) {

	public SqlFragment {
		args = List.copyOf(args);
	}

	public static SqlFragment of(String sql, Object... args) {
		return new SqlFragment(sql, List.of(args));
	}

	/** {@code column IN (?, ?, ...)}; an empty list gives {@code 1=0}. */
	public static SqlFragment in(String column, Collection<? extends Number> ids) {
		if (ids.isEmpty()) {
			return of("1=0");
		}
		return new SqlFragment(column + " IN (" + String.join(", ", java.util.Collections.nCopies(ids.size(), "?")) + ")",
				new ArrayList<Object>(ids));
	}

	/** {@code (a) AND (b)}. */
	public SqlFragment and(SqlFragment other) {
		return join("AND", List.of(this, other));
	}

	/** Parts joined with AND / OR, each in parentheses, the whole in parentheses. */
	public static SqlFragment join(String operator, List<SqlFragment> parts) {
		StringBuilder sb = new StringBuilder("(");
		List<Object> args = new ArrayList<>();
		for (int i = 0; i < parts.size(); i++) {
			if (i > 0) {
				sb.append(' ').append(operator).append(' ');
			}
			sb.append('(').append(parts.get(i).sql()).append(')');
			args.addAll(parts.get(i).args());
		}
		return new SqlFragment(sb.append(')').toString(), args);
	}

	/** A statement: {@code prefix} + this fragment. */
	public PreparedSql toSql(String prefix) {
		return PreparedSql.of(prefix + " " + sql, args.toArray());
	}
}
