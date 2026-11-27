/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.sql.dialect;

import org.tamacat.dao.PreparedSql;

/**
 * H2 2.x, used in MySQL mode for local development and tests.
 * <p>
 * H2 has no named session locks ({@code GET_LOCK}). H2 is used embedded by a single
 * application process, so {@link #tryLock(String)} always succeeds; callers still get
 * mutual exclusion within one process from their own transaction.
 */
public final class H2Dialect implements SqlDialect {

	H2Dialect() {
	}

	@Override
	public String name() {
		return "H2";
	}

	@Override
	public PreparedSql tryLock(String lockName) {
		return PreparedSql.of("select 1");
	}

	@Override
	public PreparedSql releaseLock(String lockName) {
		return PreparedSql.of("select 1");
	}
}
