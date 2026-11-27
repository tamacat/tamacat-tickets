/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.store.migration;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.Session;

/**
 * Minimal migration of the extension tables ({@code ttkt_*}), ported from tamacat-monitor
 * (no Flyway, DESIGN.md 2 and 4.1).
 * <ul>
 * <li>Scripts live in {@code db/ttkt/} and are listed, in order, in {@code db/ttkt/migrations.list}
 * (classpath scanning of a WAR is unreliable).</li>
 * <li>Every statement must change a {@code ttkt_*} table only ({@link ExtensionTableRule}); all
 * scripts are checked before anything runs.</li>
 * <li>Applied versions are recorded in {@code ttkt_schema_version} with a SHA-256 checksum; a
 * script changed after it was applied stops startup.</li>
 * <li>A named DB lock keeps two instances from migrating at the same time (MySQL).</li>
 * </ul>
 * MySQL commits DDL implicitly, so a script that fails half way must be repaired by hand;
 * keep one logical change per script.
 */
public final class Migrator {

	private static final Logger LOG = LoggerFactory.getLogger(Migrator.class);
	private static final String LOCK_NAME = "ttkt.schema_migration";
	public static final String VERSION_TABLE = "ttkt_schema_version";
	public static final String DEFAULT_LOCATION = "db/ttkt";

	private final Database db;
	private final ClassLoader loader;
	private final String location;
	private final Duration lockTimeout;
	private final Clock clock;

	public Migrator(Database db) {
		this(db, Migrator.class.getClassLoader(), DEFAULT_LOCATION, Duration.ofSeconds(60), Clock.systemUTC());
	}

	public Migrator(Database db, ClassLoader loader, String location, Duration lockTimeout, Clock clock) {
		this.db = db;
		this.loader = loader;
		this.location = location;
		this.lockTimeout = lockTimeout;
		this.clock = clock;
	}

	/** Loads and checks the scripts listed in {@code migrations.list}. */
	public List<Migration> load() {
		List<Migration> list = new ArrayList<>();
		for (String file : readLines(location + "/migrations.list")) {
			Migration m = Migration.of(file, readResource(location + "/" + file));
			for (String stmt : m.statements()) {
				ExtensionTableRule.check(file, stmt);
			}
			list.add(m);
		}
		list.sort(Comparator.comparingInt(Migration::version));
		for (int i = 1; i < list.size(); i++) {
			if (list.get(i).version() == list.get(i - 1).version()) {
				throw new IllegalStateException("Duplicate migration version: " + list.get(i).version());
			}
		}
		return list;
	}

	/** Applies pending migrations. @return the versions applied by this call */
	public List<Integer> migrate() {
		List<Migration> migrations = load();
		return db.withSession(s -> {
			acquireLock(s);
			try {
				return apply(s, migrations);
			} finally {
				s.queryOne(s.dialect().releaseLock(LOCK_NAME), r -> r.getInt(1));
			}
		});
	}

	/** The latest version known to this build (0 when there is none). */
	public int latestVersion() {
		List<Migration> list = load();
		return list.isEmpty() ? 0 : list.getLast().version();
	}

	private List<Integer> apply(Session s, List<Migration> migrations) {
		s.update(PreparedSql.of("create table if not exists " + VERSION_TABLE + " ("
				+ "version int not null primary key, "
				+ "description varchar(200) not null, "
				+ "checksum char(64) not null, "
				+ "installed_at datetime(3) not null)"));
		Map<Integer, String> applied = new HashMap<>();
		for (var row : s.queryList(PreparedSql.of("select version, checksum from " + VERSION_TABLE),
				r -> Map.entry(r.getInt("version"), r.getString("checksum")))) {
			applied.put(row.getKey(), row.getValue());
		}
		int latest = migrations.isEmpty() ? 0 : migrations.getLast().version();
		applied.keySet().stream().filter(v -> v > latest).max(Integer::compare).ifPresent(v -> LOG.warn(
				"The extension tables are at V{}, newer than this build (V{}): a newer tamacat-tickets migrated them", v, latest));
		List<Integer> done = new ArrayList<>();
		for (Migration m : migrations) {
			String checksum = applied.get(m.version());
			if (checksum != null) {
				if (!checksum.equals(m.checksum())) {
					throw new IllegalStateException("Migration V" + m.version()
							+ " was changed after it was applied (checksum mismatch). Add a new migration instead.");
				}
				continue;
			}
			LOG.info("Applying migration V{} {}", m.version(), m.description());
			for (String stmt : m.statements()) {
				s.update(new PreparedSql(stmt, List.of()));
			}
			s.update(PreparedSql.of("insert into " + VERSION_TABLE + " (version, description, checksum, installed_at)"
					+ " values (?, ?, ?, ?)", m.version(), m.description(), m.checksum(), clock.instant()));
			done.add(m.version());
		}
		if (done.isEmpty()) {
			LOG.info("Extension tables are up to date (V{})", latest);
		}
		return done;
	}

	private void acquireLock(Session s) {
		long deadline = System.nanoTime() + lockTimeout.toNanos();
		while (true) {
			int got = s.queryOne(s.dialect().tryLock(LOCK_NAME), r -> r.getInt(1)).orElse(0);
			if (got == 1) {
				return;
			}
			if (System.nanoTime() > deadline) {
				throw new IllegalStateException("Timed out waiting for the migration lock");
			}
			try {
				Thread.sleep(500);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException("Interrupted while waiting for the migration lock", e);
			}
		}
	}

	private List<String> readLines(String resource) {
		List<String> lines = new ArrayList<>();
		for (String line : readResource(resource).split("\n")) {
			String t = line.strip();
			if (!t.isEmpty() && !t.startsWith("#")) {
				lines.add(t);
			}
		}
		return lines;
	}

	private String readResource(String resource) {
		try (InputStream in = loader.getResourceAsStream(resource)) {
			if (in == null) {
				throw new IllegalStateException("Resource not found: " + resource);
			}
			return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
		} catch (IOException e) {
			throw new IllegalStateException("Cannot read " + resource, e);
		}
	}
}
