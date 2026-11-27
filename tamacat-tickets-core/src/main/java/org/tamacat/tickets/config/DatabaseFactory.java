/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.config;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.function.Supplier;

import org.tamacat.sql.Database;
import org.tamacat.sql.SqlListener;
import org.tamacat.sql.dialect.SqlDialect;
import org.tamacat.sql.pool.ConnectionFactory;
import org.tamacat.sql.pool.ConnectionPool;
import org.tamacat.sql.pool.DriverConnectionFactory;
import org.tamacat.sql.pool.PoolConfig;
import org.tamacat.sql.pool.ReadOnlyConnectionFactory;

/**
 * Creates a pooled {@link Database} from configuration keys under a prefix.
 *
 * <pre>
 * {prefix}.url                         JDBC URL (required, no credentials in it)
 * {prefix}.user                        user name
 * {prefix}.password / .password.file   password or Docker secret file
 * {prefix}.driver                      driver class (default by URL)
 * {prefix}.pool.min-idle               default 1
 * {prefix}.pool.max-size               default 10
 * {prefix}.pool.connection-timeout     seconds, default 30
 * {prefix}.pool.leak-detection         seconds, default 0 (off)
 * {prefix}.query-timeout               seconds, default 30
 * {prefix}.slow-query                  seconds, default 1
 * </pre>
 *
 * Redmine stores times in UTC, so every connection uses a UTC session time zone
 * (DESIGN.md 4.4). For H2 the settings that emulate Redmine's MySQL schema are added to the
 * URL unless the URL sets them itself.
 */
public final class DatabaseFactory {

	/** H2 settings added to the URL when it does not set them (DESIGN.md 4.1). */
	static final Map<String, String> H2_DEFAULTS;
	static {
		Map<String, String> m = new LinkedHashMap<>();
		m.put("MODE", "MySQL");
		m.put("DATABASE_TO_LOWER", "TRUE");
		m.put("CASE_INSENSITIVE_IDENTIFIERS", "TRUE");
		m.put("TIME ZONE", "UTC");
		H2_DEFAULTS = Collections.unmodifiableMap(m);
	}

	private DatabaseFactory() {
	}

	/** A database and the pool behind it; closing it closes the pool. */
	public record PooledDatabase(Database database, ConnectionPool pool) implements AutoCloseable {
		@Override
		public void close() {
			pool.close();
		}
	}

	public static PooledDatabase create(AppConfig config, String prefix, String name) {
		return create(config, prefix, name, false);
	}

	/**
	 * @param readOnly true to open every connection read-only ({@link ReadOnlyConnectionFactory}).
	 *                 MySQL then rejects writes on the server; H2 does not enforce it.
	 */
	public static PooledDatabase create(AppConfig config, String prefix, String name, boolean readOnly) {
		String url = config.required(prefix + ".url");
		if (url.toLowerCase(Locale.ROOT).contains("password=")) {
			throw new IllegalStateException("Do not put the password in " + prefix + ".url; use "
					+ prefix + ".password or " + prefix + ".password.file");
		}
		SqlDialect dialect = SqlDialect.fromJdbcUrl(url);
		if (dialect == SqlDialect.H2) {
			url = withH2Defaults(url);
		}
		String driver = config.get(prefix + ".driver", defaultDriver(dialect));
		String user = config.get(prefix + ".user").orElse(null);
		Supplier<String> password = () -> config.secret(prefix + ".password").orElse(null);

		PoolConfig poolConfig = PoolConfig.builder(name)
				.minIdle(config.getInt(prefix + ".pool.min-idle", 1))
				.maxSize(config.getInt(prefix + ".pool.max-size", 10))
				.connectionTimeout(config.getSeconds(prefix + ".pool.connection-timeout", Duration.ofSeconds(30)))
				.leakDetectionThreshold(config.getSeconds(prefix + ".pool.leak-detection", Duration.ZERO))
				.build();
		ConnectionFactory factory = new DriverConnectionFactory(driver, url, user, password, hardening(dialect));
		ConnectionPool pool = new ConnectionPool(poolConfig, readOnly ? new ReadOnlyConnectionFactory(factory) : factory);
		Database db = new Database(name, pool, dialect,
				config.getSeconds(prefix + ".query-timeout", Duration.ofSeconds(30)),
				SqlListener.logging(config.getSeconds(prefix + ".slow-query", Duration.ofSeconds(1))));
		return new PooledDatabase(db, pool);
	}

	public static String defaultDriver(SqlDialect dialect) {
		if (dialect == SqlDialect.H2) {
			return "org.h2.Driver";
		}
		return dialect == SqlDialect.POSTGRESQL ? "org.postgresql.Driver" : "com.mysql.cj.jdbc.Driver";
	}

	/** Driver properties that turn off risky features and fix the time zone, regardless of the URL. */
	public static Properties hardening(SqlDialect dialect) {
		Properties p = new Properties();
		if (dialect == SqlDialect.MYSQL) {
			p.setProperty("allowLoadLocalInfile", "false");
			p.setProperty("allowUrlInLocalInfile", "false");
			p.setProperty("allowMultiQueries", "false");
			p.setProperty("autoDeserialize", "false");
			p.setProperty("connectionTimeZone", "UTC");
			p.setProperty("forceConnectionTimeZoneToSession", "true");
			p.setProperty("characterEncoding", "UTF-8");
		}
		return p;
	}

	/** Appends each of {@link #H2_DEFAULTS} that the URL does not set. */
	static String withH2Defaults(String url) {
		StringBuilder sb = new StringBuilder(url);
		String[] parts = url.split(";");
		for (Map.Entry<String, String> e : H2_DEFAULTS.entrySet()) {
			boolean present = false;
			for (int i = 1; i < parts.length; i++) {
				int eq = parts[i].indexOf('=');
				String key = (eq < 0 ? parts[i] : parts[i].substring(0, eq)).strip();
				if (key.equalsIgnoreCase(e.getKey())) {
					present = true;
					break;
				}
			}
			if (!present) {
				sb.append(';').append(e.getKey()).append('=').append(e.getValue());
			}
		}
		return sb.toString();
	}
}
