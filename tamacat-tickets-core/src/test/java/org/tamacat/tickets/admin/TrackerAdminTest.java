/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.store.schema.DatabaseInitializer;

/** The trackers' administration on H2. */
class TrackerAdminTest {

	@Test
	void newTrackerStartsWithTheFirstOfSeveralStatuses() {
		try (PooledDatabase pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url",
				"jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "db.user", "sa")), "db", "tracker")) {
			Database db = pdb.database();
			new DatabaseInitializer(db).initialize("en", "admin");
			long first = db.queryOne(PreparedSql.of("select id from issue_statuses order by position, id limit 1"), r -> r.getLong(1))
					.orElseThrow();
			assertEquals(first, new TrackerAdmin(db).newTracker(null).tracker().defaultStatusId());
		}
	}
}
