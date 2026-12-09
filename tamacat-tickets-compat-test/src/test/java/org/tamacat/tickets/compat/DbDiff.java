/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Golden-master comparison of database changes (after tamacat-monitor's GoldenMaster): a snapshot
 * of every table before and after an operation, and the changed rows as sorted text lines.
 * <p>
 * Both sides start from identical copies (ids and AUTO_INCREMENT counters included), so ids are
 * compared as they are. Changes are found on the raw values; the lines show values normalized
 * where the two runs cannot agree:
 * <ul>
 * <li>date-time columns: {@code <time>}, or {@code <time.frac>} when the value has a non-zero
 * fraction of a second (the precision is compared, the moment is not). Date columns are kept.</li>
 * <li>random values ({@link #RANDOM}): {@code <random>}.</li>
 * <li>{@code attachments.disk_filename}: the time stamp ("yyMMddHHmmss_") as {@code <stamp>_}.</li>
 * </ul>
 * A rewritten value shows as {@code <time> -> <time>}. tamacat-tickets' own tables
 * ({@code ttkt_*}) and {@code ar_internal_metadata} are left out.
 */
final class DbDiff {

	/** table.column whose value is random. */
	static final Set<String> RANDOM = Set.of("users.salt", "users.hashed_password", "users.twofa_totp_key",
			"users.twofa_totp_last_used_at", "tokens.value"); // the TOTP period used: the two runs may fall in different periods

	/** table -> row key -> column -> raw value; and table -> column -> SQL type name. */
	record Snapshot(Map<String, Map<String, Map<String, String>>> tables, Map<String, Map<String, String>> types) {
	}

	private DbDiff() {
	}

	static Snapshot snapshot(Connection c, String database) throws SQLException {
		MysqlServer.checkName(database);
		Map<String, Map<String, Map<String, String>>> tables = new TreeMap<>();
		Map<String, Map<String, String>> types = new HashMap<>();
		Map<String, List<String>> keys = primaryKeys(c, database);
		List<String> names = new ArrayList<>();
		try (PreparedStatement ps = c.prepareStatement("select table_name from information_schema.tables"
				+ " where table_schema = ? and table_type = 'BASE TABLE'")) {
			ps.setString(1, database);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					names.add(rs.getString(1));
				}
			}
		}
		try (Statement st = c.createStatement()) {
			for (String t : names) {
				if (t.startsWith("ttkt_") || t.equals("ar_internal_metadata")) {
					continue;
				}
				Map<String, Map<String, String>> rows = new HashMap<>();
				Map<String, String> colTypes = new HashMap<>();
				try (ResultSet rs = st.executeQuery("select * from `" + database + "`.`" + t + "`")) {
					ResultSetMetaData md = rs.getMetaData();
					for (int i = 1; i <= md.getColumnCount(); i++) {
						colTypes.put(md.getColumnLabel(i).toLowerCase(Locale.ROOT), md.getColumnTypeName(i).toUpperCase(Locale.ROOT));
					}
					while (rs.next()) {
						Map<String, String> row = new TreeMap<>();
						for (int i = 1; i <= md.getColumnCount(); i++) {
							String type = md.getColumnTypeName(i).toUpperCase(Locale.ROOT);
							// binary columns (wiki_content_versions.data, deflated) as hex: byte for byte
							byte[] bytes = type.contains("BLOB") || type.contains("BINARY") ? rs.getBytes(i) : null;
							row.put(md.getColumnLabel(i).toLowerCase(Locale.ROOT), bytes != null ? "x'" + java.util.HexFormat.of().formatHex(bytes) + "'"
									: rs.getString(i));
						}
						String key = key(keys.get(t), row);
						String k = key; // tables without a primary key: equal rows are numbered
						for (int n = 2; rows.containsKey(k); n++) {
							k = key + "#" + n;
						}
						rows.put(k, row);
					}
				}
				tables.put(t, rows);
				types.put(t, colTypes);
			}
		}
		return new Snapshot(tables, types);
	}

	private static String key(List<String> pk, Map<String, String> row) {
		if (pk == null || pk.isEmpty()) {
			return row.toString();
		}
		StringBuilder sb = new StringBuilder();
		for (String c : pk) {
			sb.append(c).append('=').append(row.get(c)).append(' ');
		}
		return sb.toString().strip();
	}

	private static Map<String, List<String>> primaryKeys(Connection c, String database) throws SQLException {
		Map<String, List<String>> keys = new HashMap<>();
		try (PreparedStatement ps = c.prepareStatement("select table_name, column_name from information_schema.key_column_usage"
				+ " where table_schema = ? and constraint_name = 'PRIMARY' order by table_name, ordinal_position")) {
			ps.setString(1, database);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					keys.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2).toLowerCase(Locale.ROOT));
				}
			}
		}
		return keys;
	}

	static String normalize(String table, String column, String type, String value) {
		if (value == null) {
			return "null";
		}
		if (RANDOM.contains(table + "." + column)) {
			return "<random>";
		}
		if (table.equals("attachments") && column.equals("disk_filename")) {
			return value.replaceFirst("^\\d{12}_", "<stamp>_"); // the time the file was written
		}
		if (type != null && (type.startsWith("DATETIME") || type.startsWith("TIMESTAMP"))) {
			int dot = value.indexOf('.');
			boolean fraction = dot >= 0 && !value.substring(dot + 1).matches("0*");
			return fraction ? "<time.frac>" : "<time>";
		}
		return value;
	}

	private static String render(String table, Map<String, String> types, Map<String, String> row) {
		List<String> cols = new ArrayList<>();
		row.forEach((col, v) -> cols.add(col + "=" + normalize(table, col, types.get(col), v)));
		return "{" + String.join(", ", cols) + "}";
	}

	/**
	 * The changes from {@code before} to {@code after}, one line each, sorted:
	 * <pre>
	 * tokens delete id=3: {action=session, ...}
	 * users update id=5: hashed_password &lt;random&gt; -&gt; &lt;random&gt;, must_change_passwd 1 -&gt; 0
	 * </pre>
	 */
	static List<String> diff(Snapshot before, Snapshot after) {
		List<String> lines = new ArrayList<>();
		Set<String> tables = new TreeSet<>(before.tables().keySet());
		tables.addAll(after.tables().keySet());
		for (String t : tables) {
			Map<String, String> types = after.types().getOrDefault(t, before.types().getOrDefault(t, Map.of()));
			Map<String, Map<String, String>> b = before.tables().getOrDefault(t, Map.of());
			Map<String, Map<String, String>> a = after.tables().getOrDefault(t, Map.of());
			for (var e : a.entrySet()) {
				Map<String, String> old = b.get(e.getKey());
				if (old == null) {
					lines.add(t + " insert " + e.getKey() + ": " + render(t, types, e.getValue()));
				} else if (!old.equals(e.getValue())) {
					List<String> cols = new ArrayList<>();
					e.getValue().forEach((col, v) -> {
						if (!Objects.equals(v, old.get(col))) {
							cols.add(col + " " + normalize(t, col, types.get(col), old.get(col)) + " -> "
									+ normalize(t, col, types.get(col), v));
						}
					});
					lines.add(t + " update " + e.getKey() + ": " + String.join(", ", cols));
				}
			}
			for (var e : b.entrySet()) {
				if (!a.containsKey(e.getKey())) {
					lines.add(t + " delete " + e.getKey() + ": " + render(t, types, e.getValue()));
				}
			}
		}
		lines.sort(null);
		return lines;
	}
}
