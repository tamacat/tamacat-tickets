/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.Arrays;
import java.util.List;

/**
 * Where the verification environment is (docs/reference/README.md). Every value has the
 * default of that environment except the switch {@code TTKT_COMPAT_JDBC_URL}; without it the
 * compat tests are skipped.
 *
 * <pre>
 * TTKT_COMPAT_JDBC_URL       jdbc:mysql://127.0.0.1:13306/   the MySQL server, as seen from the tests
 * TTKT_COMPAT_USER           root          a user that may create and drop databases
 * TTKT_COMPAT_PASSWORD       rootpw
 * TTKT_COMPAT_REDMINE        podman exec redmine70        runs a command in the Redmine 7.0.3 container
 * TTKT_COMPAT_REDMINE_DB     redmine70-db:3306            the MySQL server, as seen from Redmine
 * </pre>
 * Test databases are named {@code compat_*}; only those are created and dropped.
 */
record CompatEnv(String jdbcUrl, String user, String password, List<String> redmineCommand, String redmineDbHost) {

	static final String SWITCH = "TTKT_COMPAT_JDBC_URL";

	/** The environment, or the test is skipped. */
	static CompatEnv require() {
		String url = System.getenv(SWITCH);
		assumeTrue(url != null && !url.isBlank(), SWITCH + " is not set: Redmine compat tests skipped");
		return new CompatEnv(url.endsWith("/") ? url : url + "/", env("TTKT_COMPAT_USER", "root"),
				env("TTKT_COMPAT_PASSWORD", "rootpw"),
				Arrays.asList(env("TTKT_COMPAT_REDMINE", "podman exec redmine70").trim().split("\\s+")),
				env("TTKT_COMPAT_REDMINE_DB", "redmine70-db:3306"));
	}

	private static String env(String name, String defaultValue) {
		String v = System.getenv(name);
		return v == null || v.isBlank() ? defaultValue : v;
	}

	/** JDBC URL of one database. */
	String url(String database) {
		return jdbcUrl + database;
	}
}
