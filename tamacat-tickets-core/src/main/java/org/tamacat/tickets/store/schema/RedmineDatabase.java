/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.store.schema;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.sql.Database;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.store.migration.Migrator;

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
 * <p>
 * Extension tables ({@code ttkt_*}, T-006) are migrated after the check when the database is
 * writable and {@code extensions.enabled} is true (the default). With {@code false} no
 * {@code ttkt_*} table is created or used ("pure compatibility", ISSUES.md Q-03), and features
 * that need them (passkeys, audit log, lockout) are off; so they are in read-only mode.
 */
public final class RedmineDatabase implements AutoCloseable {

	private static final Logger LOG = LoggerFactory.getLogger(RedmineDatabase.class);

	public static final String PREFIX = "db";
	public static final String EXTENSIONS_ENABLED = "extensions.enabled";

	/** Whether the extension tables can be used. */
	public enum Extensions {
		/** Migrated and writable. */
		READY,
		/** {@code extensions.enabled=false}: pure compatibility mode. */
		DISABLED,
		/** Read-only mode: not migrated, not written. */
		READ_ONLY
	}

	private final PooledDatabase pooled;
	private final SchemaStatus status;
	private final Extensions extensions;

	private RedmineDatabase(PooledDatabase pooled, SchemaStatus status, Extensions extensions) {
		this.pooled = pooled;
		this.status = status;
		this.extensions = extensions;
	}

	/**
	 * {@code db.init}: a language ({@code en} / {@code ja}). When set and the database has no
	 * Redmine tables, it is created at startup like {@link InitDatabaseCommand} (admin password
	 * from {@code admin.password(.file)}, else {@code admin}). Meant for containers; a database
	 * that has tables is never touched.
	 */
	public static final String DB_INIT = "db.init";

	public static RedmineDatabase open(AppConfig config) {
		SchemaCheck check = SchemaCheck.fromConfig(config);
		PooledDatabase pooled = DatabaseFactory.create(config, PREFIX, "redmine");
		SchemaStatus status;
		try {
			status = check.check(pooled.database());
			if (status.mode() == SchemaStatus.Mode.EMPTY && config.get(DB_INIT).isPresent()) {
				String adminPassword = config.secret("admin.password").orElseGet(() -> {
					LOG.warn("admin.password is not set: the admin password of the new database is \"admin\""
							+ " (must be changed at first sign-in)");
					return "admin";
				});
				new DatabaseInitializer(pooled.database()).initialize(config.get(DB_INIT).get(), adminPassword);
				status = check.check(pooled.database());
			}
			status.requireStartable();
		} catch (RuntimeException e) {
			pooled.close();
			throw e;
		}
		boolean enabled = config.getBoolean(EXTENSIONS_ENABLED, true);
		if (!status.writable()) {
			pooled.close();
			pooled = DatabaseFactory.create(config, PREFIX, "redmine", true);
			return new RedmineDatabase(pooled, status, enabled ? Extensions.READ_ONLY : Extensions.DISABLED);
		}
		if (!enabled) {
			return new RedmineDatabase(pooled, status, Extensions.DISABLED);
		}
		try {
			new Migrator(pooled.database()).migrate();
		} catch (RuntimeException e) {
			pooled.close();
			throw e;
		}
		return new RedmineDatabase(pooled, status, Extensions.READY);
	}

	public Extensions extensions() {
		return extensions;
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
