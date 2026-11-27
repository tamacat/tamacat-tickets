/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.store.schema;

import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;

/**
 * Command line: reports how tamacat-tickets would use the database named by {@code db.url}
 * (read-write, read-only, or not at all). Reads only.
 *
 * <pre>
 * mvn -pl tamacat-tickets-core exec:java -Dexec.mainClass=org.tamacat.tickets.store.schema.SchemaCheckCommand
 * </pre>
 *
 * Exit status: 0 normal, 3 read-only, 1 unsupported or empty.
 */
public final class SchemaCheckCommand {

	private SchemaCheckCommand() {
	}

	public static void main(String[] args) {
		AppConfig config = AppConfig.load();
		SchemaStatus s;
		try (PooledDatabase pdb = DatabaseFactory.create(config, RedmineDatabase.PREFIX, "check", true)) {
			s = SchemaCheck.fromConfig(config).check(pdb.database());
		} catch (RuntimeException e) {
			System.err.println("Failed: " + e.getMessage());
			System.exit(1);
			return;
		}
		System.out.println(s.mode() + ": " + s.message());
		s.missing().forEach(v -> System.out.println("  missing " + v));
		s.extra().forEach(v -> System.out.println("  extra   " + v));
		s.ignored().forEach(v -> System.out.println("  ignored " + v));
		System.exit(switch (s.mode()) {
			case NORMAL -> 0;
			case READ_ONLY -> 3;
			default -> 1;
		});
	}
}
