/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.store.schema;

import org.tamacat.sql.Database;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;

/**
 * The Redmine database as the application uses it: opened from {@code db.*}, with its schema
 * checked at startup (DESIGN.md 4.2, ROADMAP.md T-005).
 * <ul>
 * <li>{@link SchemaStatus.Mode#NORMAL}: a read-write pool</li>
 * <li>{@link SchemaStatus.Mode#READ_ONLY}: the pool is reopened with read-only connections</li>
 * <li>{@link SchemaStatus.Mode#UNSUPPORTED} / {@link SchemaStatus.Mode#EMPTY}: does not open
 * ({@link IllegalStateException} with the reason)</li>
 * </ul>
 * Code that writes checks {@link #requireWritable()} first; the read-only connections are a
 * second line of defense on MySQL.
 */
public final class RedmineDatabase implements AutoCloseable {

	public static final String PREFIX = "db";

	private final PooledDatabase pooled;
	private final SchemaStatus status;

	private RedmineDatabase(PooledDatabase pooled, SchemaStatus status) {
		this.pooled = pooled;
		this.status = status;
	}

	public static RedmineDatabase open(AppConfig config) {
		SchemaCheck check = SchemaCheck.fromConfig(config);
		PooledDatabase pooled = DatabaseFactory.create(config, PREFIX, "redmine");
		SchemaStatus status;
		try {
			status = check.check(pooled.database()).requireStartable();
		} catch (RuntimeException e) {
			pooled.close();
			throw e;
		}
		if (!status.writable()) {
			pooled.close();
			pooled = DatabaseFactory.create(config, PREFIX, "redmine", true);
		}
		return new RedmineDatabase(pooled, status);
	}

	public Database database() {
		return pooled.database();
	}

	public SchemaStatus schemaStatus() {
		return status;
	}

	public boolean writable() {
		return status.writable();
	}

	/** Throws {@link ReadOnlyException} in read-only mode. */
	public void requireWritable() {
		if (!status.writable()) {
			throw new ReadOnlyException(status.message());
		}
	}

	@Override
	public void close() {
		pooled.close();
	}

	/** A write was attempted in read-only mode. */
	public static final class ReadOnlyException extends RuntimeException {
		private static final long serialVersionUID = 1L;

		public ReadOnlyException(String message) {
			super(message);
		}
	}
}
