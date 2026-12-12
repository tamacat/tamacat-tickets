/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.admin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.SqlOperations;

/**
 * Redmine::Acts::Positioned ({@code acts_as_positioned}): a new record goes last unless a
 * position is given, the others move to make room, and they close the gap when one leaves. The
 * scope columns (e.g. {@code builtin} for roles) make separate lists.
 */
public final class Positioned {

	private final String table;
	private final List<String> scopeColumns;

	public Positioned(String table, String... scopeColumns) {
		this.table = table;
		this.scopeColumns = List.of(scopeColumns);
	}

	/** The scope values of a record, in column order. */
	public Map<String, Object> scope(Object... values) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < scopeColumns.size(); i++) {
			m.put(scopeColumns.get(i), values[i]);
		}
		return m;
	}

	private String where(Map<String, Object> scope, List<Object> binds) {
		StringBuilder sb = new StringBuilder("1=1");
		for (var e : scope.entrySet()) {
			if (e.getValue() == null) {
				sb.append(" and ").append(e.getKey()).append(" is null");
			} else {
				sb.append(" and ").append(e.getKey()).append(" = ?");
				binds.add(e.getValue());
			}
		}
		return sb.toString();
	}

	/** set_default_position: the position of a record saved without one. */
	public int defaultPosition(SqlOperations tx, Map<String, Object> scope, boolean isNew) {
		List<Object> binds = new ArrayList<>();
		String w = where(scope, binds);
		int max = tx.queryOne(PreparedSql.of("select coalesce(max(position), 0) from " + table + " where " + w, binds.toArray()),
				r -> r.getInt(1)).orElse(0);
		return max + (isNew ? 1 : 0);
	}

	/**
	 * update_position (after_save): {@code before} is the position before the save (null for a new
	 * record or one without a position), {@code scopeWas} the scope before (equal to {@code scope}
	 * when it did not change).
	 */
	public void afterSave(SqlOperations tx, long id, boolean isNew, Map<String, Object> scope, Map<String, Object> scopeWas, Integer before,
			int position) {
		if (!isNew && !Objects.equals(scope, scopeWas)) {
			remove(tx, id, scopeWas, before);
			insert(tx, id, scope, position);
		} else if (!Objects.equals(before, position) || isNew) {
			if (before == null) {
				insert(tx, id, scope, position);
			} else {
				shift(tx, id, scope, before, position);
			}
		}
	}

	/** remove_position (after_destroy). */
	public void afterDestroy(SqlOperations tx, long id, Map<String, Object> scope, Integer position) {
		remove(tx, id, scope, position);
	}

	private void insert(SqlOperations tx, long id, Map<String, Object> scope, int position) {
		List<Object> binds = new ArrayList<>();
		String w = where(scope, binds);
		binds.add(position);
		binds.add(id);
		tx.update(PreparedSql.of("update " + table + " set position = position + 1 where " + w + " and position >= ? and id <> ?",
				binds.toArray()));
	}

	private void remove(SqlOperations tx, long id, Map<String, Object> scope, Integer previous) {
		if (previous == null) {
			return; // "position >= NULL" matches nothing
		}
		List<Object> binds = new ArrayList<>();
		String w = where(scope, binds);
		binds.add(previous);
		binds.add(id);
		tx.update(PreparedSql.of("update " + table + " set position = position - 1 where " + w + " and position >= ? and id <> ?",
				binds.toArray()));
	}

	private void shift(SqlOperations tx, long id, Map<String, Object> scope, int before, int position) {
		int offset = Integer.compare(before, position);
		int min = Math.min(before, position);
		int max = Math.max(before, position);
		List<Object> binds = new ArrayList<>();
		String w = where(scope, binds);
		binds.add(id);
		binds.add(min);
		binds.add(max);
		int r = tx.update(PreparedSql.of("update " + table + " set position = position + (" + offset + ") where " + w
				+ " and id <> ? and position between ? and ?", binds.toArray()));
		if (r != max - min) {
			reset(tx, scope);
		}
	}

	/** reset_positions_in_list: 1, 2, 3, ... by position and id. */
	private void reset(SqlOperations tx, Map<String, Object> scope) {
		List<Object> binds = new ArrayList<>();
		String w = where(scope, binds);
		List<Long> ids = tx.queryList(PreparedSql.of("select id from " + table + " where " + w + " order by position, id", binds.toArray()),
				r -> r.getLong(1));
		for (int i = 0; i < ids.size(); i++) {
			tx.update(PreparedSql.of("update " + table + " set position = ? where id = ?", i + 1, ids.get(i)));
		}
	}
}
