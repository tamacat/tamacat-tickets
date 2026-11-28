/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.store.schema.RedmineDatabase;

/**
 * The compat test fixture.
 * <ul>
 * <li>{@code compat_base}: a Redmine 7.0.3 database (tables and default data in Japanese, as in
 * T-004) with the sample data of {@code docs/reference/sample-data.rb}, written by Redmine itself.
 * Built once and reused; {@code TTKT_COMPAT_REBUILD=1} builds it again.</li>
 * <li>{@link #pair}: two identical copies of it, one for Redmine and one for tamacat-tickets.</li>
 * <li>{@link #redmine} / {@link #tickets}: run an operation on one copy and return its changes
 * ({@link DbDiff}); a test asserts that both sides changed the same rows.</li>
 * </ul>
 */
final class Compat {

	static final String BASE = "compat_base";

	final CompatEnv env;
	final MysqlServer server;
	final RedmineRunner runner;

	private Compat(CompatEnv env) {
		this.env = env;
		this.server = new MysqlServer(env);
		this.runner = new RedmineRunner(env);
	}

	/** The fixture, or the test is skipped (TTKT_COMPAT_JDBC_URL not set). */
	static Compat require() {
		Compat c = new Compat(CompatEnv.require());
		try {
			c.ensureBase();
		} catch (SQLException | IOException e) {
			throw new IllegalStateException("Cannot prepare " + BASE, e);
		}
		return c;
	}

	private synchronized void ensureBase() throws SQLException, IOException {
		boolean rebuild = "1".equals(System.getenv("TTKT_COMPAT_REBUILD"));
		if (server.exists(BASE) && !rebuild) {
			return;
		}
		server.drop(BASE);
		server.create(BASE);
		try (PooledDatabase p = DatabaseFactory.create(config(BASE, false), "db", "compat-base")) {
			new DatabaseInitializer(p.database()).initialize("ja", "admin");
		}
		// sample data written by Redmine (project, users, custom field, issues, journals, attachment, wiki, query, ...)
		Path sample = Path.of("..", "docs", "reference", "sample-data.rb");
		runner.run(BASE, Files.readString(sample, StandardCharsets.UTF_8));
	}

	/** Configuration of tamacat-tickets for a test database. */
	AppConfig config(String database, boolean extensions) {
		return new AppConfig(Map.of("db.url", env.url(database), "db.user", env.user(), "db.password", env.password(),
				"db.pool.max-size", "2", RedmineDatabase.EXTENSIONS_ENABLED, String.valueOf(extensions)));
	}

	/** Two copies of the base database for one test. */
	record Pair(String redmineDb, String ticketsDb) {
	}

	Pair pair(String test) {
		Pair p = new Pair(MysqlServer.checkName("compat_" + test + "_r"), MysqlServer.checkName("compat_" + test + "_t"));
		try {
			server.cloneDatabase(BASE, p.redmineDb());
			server.cloneDatabase(BASE, p.ticketsDb());
		} catch (SQLException e) {
			throw new IllegalStateException(e);
		}
		return p;
	}

	/** One copy of the base database that Redmine and tamacat-tickets share (interoperability). */
	String shared(String test) {
		String db = MysqlServer.checkName("compat_" + test);
		try {
			server.cloneDatabase(BASE, db);
		} catch (SQLException e) {
			throw new IllegalStateException(e);
		}
		return db;
	}

	/** Runs SQL on both copies (to prepare a state before the comparison). */
	void sqlOnBoth(Pair p, String... statements) {
		for (String db : List.of(p.redmineDb(), p.ticketsDb())) {
			try (Connection c = server.connect(); var st = c.createStatement()) {
				st.execute("use `" + db + "`");
				for (String s : statements) {
					st.execute(s);
				}
			} catch (SQLException e) {
				throw new IllegalStateException(e);
			}
		}
	}

	/** The changes Redmine makes running {@code ruby} on its copy. */
	List<String> redmine(Pair p, String ruby) {
		return capture(p.redmineDb(), () -> runner.run(p.redmineDb(), ruby));
	}

	/** The changes Redmine makes and the lines it prints ("OUT:" lines). */
	record Run(List<String> diff, List<String> out) {
	}

	Run redmineWithOutput(Pair p, String ruby) {
		List<List<String>> out = new java.util.ArrayList<>();
		List<String> diff = capture(p.redmineDb(), () -> out.add(runner.run(p.redmineDb(), ruby)));
		return new Run(diff, out.get(0));
	}

	/**
	 * The changes tamacat-tickets makes on its copy. The database is opened first (schema check,
	 * extension tables), so only the operation's own changes are captured.
	 */
	List<String> tickets(Pair p, Consumer<RedmineDatabase> operation) {
		try (RedmineDatabase db = RedmineDatabase.open(config(p.ticketsDb(), true))) {
			return capture(p.ticketsDb(), () -> operation.accept(db));
		}
	}

	private List<String> capture(String database, Runnable operation) {
		try (Connection c = server.connect()) {
			DbDiff.Snapshot before = DbDiff.snapshot(c, database);
			operation.run();
			List<String> diff = DbDiff.diff(before, DbDiff.snapshot(c, database));
			if (System.getenv("TTKT_COMPAT_DEBUG") != null) {
				System.out.println("---- changes in " + database);
				diff.forEach(l -> System.out.println("  " + l));
			}
			return diff;
		} catch (SQLException e) {
			throw new IllegalStateException(e);
		}
	}
}
