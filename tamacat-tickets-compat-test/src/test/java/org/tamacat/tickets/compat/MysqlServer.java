/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Administration of the test databases on the verification MySQL server: create, drop and
 * clone {@code compat_*} databases. Names are checked, so nothing else can be touched.
 */
final class MysqlServer {

	private static final Pattern NAME = Pattern.compile("compat_[a-z0-9_]{1,50}");

	private final CompatEnv env;

	MysqlServer(CompatEnv env) {
		this.env = env;
	}

	static String checkName(String database) {
		if (!NAME.matcher(database).matches()) {
			throw new IllegalArgumentException("not a compat test database: " + database);
		}
		return database;
	}

	Connection connect() throws SQLException {
		Properties p = new Properties();
		p.setProperty("user", env.user());
		p.setProperty("password", env.password());
		p.setProperty("connectionTimeZone", "UTC");
		p.setProperty("forceConnectionTimeZoneToSession", "true");
		p.setProperty("allowMultiQueries", "false");
		return DriverManager.getConnection(env.jdbcUrl(), p);
	}

	boolean exists(String database) throws SQLException {
		try (Connection c = connect(); var ps = c.prepareStatement("select count(*) from information_schema.schemata where schema_name = ?")) {
			ps.setString(1, checkName(database));
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() && rs.getInt(1) > 0;
			}
		}
	}

	void create(String database) throws SQLException {
		try (Connection c = connect(); Statement st = c.createStatement()) {
			st.execute("create database `" + checkName(database) + "` character set utf8mb4 collate utf8mb4_0900_ai_ci");
		}
	}

	void drop(String database) throws SQLException {
		try (Connection c = connect(); Statement st = c.createStatement()) {
			st.execute("drop database if exists `" + checkName(database) + "`");
		}
	}

	/**
	 * Copies every table with its rows and its AUTO_INCREMENT counter, so that the same insert
	 * gets the same id in the copy. The copy has no foreign keys (only Redmine's OAuth tables
	 * have them, and no test writes those).
	 */
	void cloneDatabase(String source, String target) throws SQLException {
		checkName(source);
		drop(target);
		create(target);
		try (Connection c = connect(); Statement st = c.createStatement()) {
			st.execute("set session information_schema_stats_expiry = 0");
			Map<String, Long> autoIncrements = new TreeMap<>();
			List<String> tables = new ArrayList<>();
			try (ResultSet rs = st.executeQuery("select table_name, auto_increment from information_schema.tables"
					+ " where table_schema = '" + source + "' and table_type = 'BASE TABLE' order by table_name")) {
				while (rs.next()) {
					tables.add(rs.getString(1));
					long ai = rs.getLong(2);
					if (!rs.wasNull()) {
						autoIncrements.put(rs.getString(1), ai);
					}
				}
			}
			for (String t : tables) {
				st.execute("create table `" + target + "`.`" + t + "` like `" + source + "`.`" + t + "`");
				st.execute("insert into `" + target + "`.`" + t + "` select * from `" + source + "`.`" + t + "`");
			}
			for (Map.Entry<String, Long> e : autoIncrements.entrySet()) {
				st.execute("alter table `" + target + "`.`" + e.getKey() + "` auto_increment = " + e.getValue());
			}
		}
	}
}
