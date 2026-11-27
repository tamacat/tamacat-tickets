/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.store.schema;

import java.util.Locale;

import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;

/**
 * Command line: creates a new Redmine 7.0.3 database (tables, {@code schema_migrations},
 * default data) in the database named by {@code db.url}.
 *
 * <pre>
 * TTKT_DB_URL=jdbc:h2:file:./data/tickets TTKT_DB_USER=sa \
 *   mvn -pl tamacat-tickets-core exec:java -Dexec.args="--lang=ja"
 * </pre>
 *
 * The admin password is {@code admin.password} / {@code admin.password.file}
 * ({@code TTKT_ADMIN_PASSWORD_FILE}); without it the password is {@code admin}, as in Redmine.
 * Either way the admin must change it at the first login.
 */
public final class InitDatabaseCommand {

	private InitDatabaseCommand() {
	}

	public static void main(String[] args) {
		String lang = "en";
		for (String arg : args) {
			if (arg.startsWith("--lang=")) {
				lang = arg.substring("--lang=".length()).toLowerCase(Locale.ROOT);
			} else {
				System.err.println("Usage: InitDatabaseCommand [--lang=en|ja]");
				System.exit(2);
			}
		}
		AppConfig config = AppConfig.load();
		String adminPassword = config.secret("admin.password").orElse(null);
		if (adminPassword == null) {
			System.err.println("admin.password is not set: the admin password is \"admin\" (must be changed at first login)");
			adminPassword = "admin";
		}
		try (PooledDatabase pdb = DatabaseFactory.create(config, "db", "init")) {
			DatabaseInitializer.Result r = new DatabaseInitializer(pdb.database()).initialize(lang, adminPassword);
			System.out.printf("Created a Redmine %s database: %d tables, %d migrations, %d rows of default data (%s)%n",
					RedmineSchema.VERSION, r.tables(), r.migrations(), r.rows(), lang);
		} catch (RuntimeException e) {
			System.err.println("Failed: " + e.getMessage());
			System.exit(1);
		}
	}
}
