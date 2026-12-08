/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.admin;

import java.util.ArrayList;
import java.util.List;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.common.ValidationException;

/** ActiveRecord validations used by the admin screens, collecting errors by attribute. */
final class Checks {

	final ValidationException.Collector errors = new ValidationException.Collector();

	/** validates_presence_of: nil or blank (whitespace only). */
	Checks presence(String field, Object value) {
		if (value == null || (value instanceof String s && s.isBlank())) {
			errors.add(field, "error.blank");
		}
		return this;
	}

	/** validates_length_of maximum, in characters; nil passes. */
	Checks maxLength(String field, String value, int max) {
		if (value != null && value.codePointCount(0, value.length()) > max) {
			errors.add(field, "error.tooLong");
		}
		return this;
	}

	/**
	 * validates_uniqueness_of with case_sensitive: true (a binary comparison in MySQL);
	 * {@code scope} is "col = ?" conditions with their values.
	 */
	Checks unique(SqlOperations tx, String field, String table, String column, String value, Long id, String scope, Object... scopeBinds) {
		if (value == null) {
			return this;
		}
		List<Object> binds = new ArrayList<>();
		binds.add(value);
		StringBuilder sql = new StringBuilder("select count(*) from " + table + " where binary " + column + " = binary ?");
		if (id != null) {
			sql.append(" and id <> ?");
			binds.add(id);
		}
		if (scope != null && !scope.isEmpty()) {
			sql.append(" and ").append(scope);
			binds.addAll(List.of(scopeBinds));
		}
		if (tx.queryOne(PreparedSql.of(sql.toString(), binds.toArray()), r -> r.getLong(1)).orElse(0L) > 0) {
			errors.add(field, "error.taken");
		}
		return this;
	}

	Checks inclusion(String field, Object value, List<?> allowed) {
		if (!allowed.contains(value)) {
			errors.add(field, "error.inclusion");
		}
		return this;
	}

	Checks add(String field, String key) {
		errors.add(field, key);
		return this;
	}

	void throwIfAny() {
		errors.throwIfAny();
	}
}
