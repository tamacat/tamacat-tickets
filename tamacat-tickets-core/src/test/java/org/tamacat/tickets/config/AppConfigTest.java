/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AppConfigTest {

	@TempDir
	Path dir;

	@Test
	void environmentOverridesFileAndSystemPropertiesOverrideEnvironment() throws Exception {
		Path file = dir.resolve("tamacat-tickets.properties");
		Files.writeString(file, "db.url=jdbc:mysql://file/redmine\ndb.pool.max-size=5\ndb.user=fromfile\n");
		Map<String, String> env = Map.of(
				"TTKT_CONFIG", file.toString(),
				"TTKT_DB_URL", "jdbc:mysql://env/redmine",
				"TTKT_DB_POOL_MAX_SIZE", "20",
				"PATH", "ignored");
		Properties sys = new Properties();
		sys.setProperty("ttkt.db.user", "fromsys");

		AppConfig c = AppConfig.load(env, sys, null);
		assertEquals("jdbc:mysql://env/redmine", c.required("db.url"));
		assertEquals(20, c.getInt("db.pool.max-size", 1));
		assertEquals("fromsys", c.required("db.user"));
		assertTrue(c.get("path").isEmpty());
	}

	@Test
	void secretIsReadFromFile() throws Exception {
		Path secret = dir.resolve("pw.txt");
		Files.writeString(secret, "s3cret\n");
		AppConfig c = AppConfig.load(Map.of("TTKT_DB_PASSWORD_FILE", secret.toString()), new Properties(), null);
		assertEquals("s3cret", c.secret("db.password").orElseThrow());
		assertTrue(c.secret("other.password").isEmpty());
	}

	@Test
	void missingRequiredKeyNamesTheEnvironmentVariable() {
		AppConfig c = new AppConfig(Map.of());
		IllegalStateException e = assertThrows(IllegalStateException.class, () -> c.required("db.url"));
		assertTrue(e.getMessage().contains("TTKT_DB_URL"));
		assertEquals(Duration.ofSeconds(7), c.getSeconds("x", Duration.ofSeconds(7)));
		assertEquals(true, new AppConfig(Map.of("flag", "TRUE")).getBoolean("flag", false));
	}
}
