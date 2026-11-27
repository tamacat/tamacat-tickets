/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.store.schema;

import java.util.List;

/**
 * The result of {@link SchemaCheck}: how tamacat-tickets may use the database (DESIGN.md 4.2).
 *
 * @param mode    what tamacat-tickets may do
 * @param missing Redmine 7.0.3 migrations that the database lacks (an older Redmine)
 * @param extra   migrations the database has but Redmine 7.0.3 does not (a newer Redmine or a plugin)
 * @param ignored plugin migrations ignored by {@code schema.ignored-plugins}
 */
public record SchemaStatus(Mode mode, List<String> missing, List<String> extra, List<String> ignored) {

	public enum Mode {
		/** The schema is Redmine 7.0.3: read and write. */
		NORMAL,
		/** Newer or plugin migrations: read only, nothing is written. */
		READ_ONLY,
		/** Migrations of Redmine 7.0.3 are missing: do not start. */
		UNSUPPORTED,
		/** No Redmine tables: create the database first (InitDatabaseCommand). */
		EMPTY
	}

	public SchemaStatus {
		missing = List.copyOf(missing);
		extra = List.copyOf(extra);
		ignored = List.copyOf(ignored);
	}

	public boolean writable() {
		return mode == Mode.NORMAL;
	}

	/** Throws unless the application may start ({@link Mode#NORMAL} or {@link Mode#READ_ONLY}). */
	public SchemaStatus requireStartable() {
		if (mode == Mode.UNSUPPORTED || mode == Mode.EMPTY) {
			throw new IllegalStateException(message());
		}
		return this;
	}

	/** A message for logs and the admin status page. Lists at most a few versions. */
	public String message() {
		return switch (mode) {
			case NORMAL -> "Redmine " + RedmineSchema.VERSION + " schema"
					+ (ignored.isEmpty() ? "" : " (ignored plugin migrations: " + ignored.size() + ")");
			case READ_ONLY -> "Read-only: the database has " + extra.size()
					+ " migration(s) unknown to Redmine " + RedmineSchema.VERSION + ", e.g. " + sample(extra)
					+ ". Plugin migrations can be allowed with schema.ignored-plugins";
			case UNSUPPORTED -> "Unsupported schema: " + missing.size() + " migration(s) of Redmine "
					+ RedmineSchema.VERSION + " are missing, e.g. " + sample(missing)
					+ ". Upgrade the database with Redmine " + RedmineSchema.VERSION + " first";
			case EMPTY -> "The database has no Redmine tables. Create them with InitDatabaseCommand";
		};
	}

	private static String sample(List<String> versions) {
		return versions.size() <= 3 ? versions.toString()
				: versions.subList(0, 3).toString().replace("]", ", ...]");
	}
}
