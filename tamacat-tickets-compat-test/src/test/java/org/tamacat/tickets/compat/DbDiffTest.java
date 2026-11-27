/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

/** The comparison itself (no database needed). */
class DbDiffTest {

	private static Map<String, String> row(String... kv) {
		Map<String, String> m = new TreeMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put(kv[i], kv[i + 1]);
		}
		return m;
	}

	private static DbDiff.Snapshot snap(Map<String, Map<String, String>> users) {
		return new DbDiff.Snapshot(Map.of("users", users), Map.of("users",
				Map.of("id", "INT", "login", "VARCHAR", "salt", "VARCHAR", "updated_on", "TIMESTAMP", "created_on", "DATETIME")));
	}

	@Test
	void normalization() {
		assertEquals("<time>", DbDiff.normalize("users", "updated_on", "TIMESTAMP", "2026-11-28 09:00:00"));
		assertEquals("<time>", DbDiff.normalize("issues", "closed_on", "DATETIME", "2026-11-28 09:00:00.000000"));
		assertEquals("<time.frac>", DbDiff.normalize("wiki_contents", "updated_on", "DATETIME", "2026-11-28 09:00:00.123456"));
		assertEquals("2026-11-28", DbDiff.normalize("issues", "due_date", "DATE", "2026-11-28"));
		assertEquals("<random>", DbDiff.normalize("users", "salt", "VARCHAR", "abc"));
		assertEquals("null", DbDiff.normalize("users", "salt", "VARCHAR", null));
		assertEquals("taro", DbDiff.normalize("users", "login", "VARCHAR", "taro"));
	}

	@Test
	void changesAreFoundOnRawValuesAndShownNormalized() {
		Map<String, Map<String, String>> before = new HashMap<>();
		before.put("id=1", row("id", "1", "login", "a", "salt", "s1", "updated_on", "2026-11-01 00:00:00", "created_on", "x"));
		before.put("id=2", row("id", "2", "login", "b", "salt", "s2", "updated_on", "2026-11-01 00:00:00", "created_on", "x"));
		Map<String, Map<String, String>> after = new HashMap<>();
		// id 1: only the time and the salt were rewritten; id 2 deleted; id 3 inserted
		after.put("id=1", row("id", "1", "login", "a", "salt", "s9", "updated_on", "2026-11-28 09:00:00", "created_on", "x"));
		after.put("id=3", row("id", "3", "login", "c", "salt", null, "updated_on", "2026-11-28 09:00:00", "created_on", "x"));
		assertEquals(List.of(
				"users delete id=2: {created_on=<time>, id=2, login=b, salt=<random>, updated_on=<time>}",
				"users insert id=3: {created_on=<time>, id=3, login=c, salt=null, updated_on=<time>}",
				"users update id=1: salt <random> -> <random>, updated_on <time> -> <time>"),
				DbDiff.diff(snap(before), snap(after)));
		assertEquals(List.of(), DbDiff.diff(snap(before), snap(before)));
	}

	@Test
	void onlyCompatDatabasesCanBeTouched() {
		assertEquals("compat_x_r", MysqlServer.checkName("compat_x_r"));
		for (String bad : new String[] { "redmine", "compat_", "compat_x; drop database redmine", "COMPAT_X", "ref_ja" }) {
			assertThrows(IllegalArgumentException.class, () -> MysqlServer.checkName(bad), bad);
		}
	}
}
