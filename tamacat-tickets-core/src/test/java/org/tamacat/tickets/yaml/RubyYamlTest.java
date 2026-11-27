/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.yaml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** Cases beyond the Psych golden file: older (Syck-era) input, and what is rejected. */
class RubyYamlTest {

	private static RubySymbol sym(String name) {
		return RubySymbol.of(name);
	}

	@Test
	void writesRedmineValues() {
		Map<Object, Object> filters = new LinkedHashMap<>();
		filters.put("status_id", Map.of(sym("operator"), "o"));
		assertEquals("---\nstatus_id:\n  :operator: o\n", RubyYaml.dump(filters));
		assertEquals("---\n- :view_issues\n- :add_issues\n", RubyYaml.dump(List.of(sym("view_issues"), sym("add_issues"))));
		assertEquals("---\n- - id\n  - desc\n", RubyYaml.dump(List.of(List.of("id", "desc"))));
		assertEquals("---\n- '1'\n- '2'\n", RubyYaml.dump(List.of("1", "2")));
		Map<Object, Object> prefs = new LinkedHashMap<>();
		prefs.put(sym("my_page_settings"), Map.of());
		prefs.put(sym("n"), 1);
		assertEquals("---\n:my_page_settings: {}\n:n: 1\n", RubyYaml.dump(prefs));
		assertEquals("---\n- A社\n- B社\n", RubyYaml.dump(List.of("A社", "B社")));
	}

	@Test
	void readsSyckEraYaml() {
		// Syck wrote "--- " with a trailing space and "!map:" tags
		assertEquals(List.of(sym("view_issues"), sym("add_issues")), RubyYaml.load("--- \n- :view_issues\n- :add_issues\n"));
		Object h = RubyYaml.load("--- !map:HashWithIndifferentAccess \nurl_pattern: \"\"\n");
		RubyHash hash = assertInstanceOf(RubyHash.class, h);
		assertEquals(RubyHash.HASH_WITH_INDIFFERENT_ACCESS, hash.className());
		assertEquals(Map.of("url_pattern", ""), hash);
		// written back as Psych would
		assertEquals("--- !ruby/hash:ActiveSupport::HashWithIndifferentAccess\nurl_pattern: ''\n", RubyYaml.dump(h));
		assertEquals(Map.of("a", 1L), RubyYaml.load("--- !map:Hash\na: 1\n"));
	}

	@Test
	void readsOtherCommonForms() {
		assertEquals(Map.of("a", 1L, "b", List.of("x")), RubyYaml.load("--- {a: 1, b: [x]}\n"));
		assertEquals(List.of("a", "b"), RubyYaml.load("# comment\n---\n- a # trailing\n- 'b'\n"));
		assertEquals(Map.of("key", "value on next line"), RubyYaml.load("---\nkey:\n  value on next line\n"));
		assertEquals("folded text\nnext\n", RubyYaml.load("--- >\n  folded\n  text\n\n  next\n"));
		assertEquals(List.of("a", "b"), RubyYaml.load("---\r\n- a\r\n- b\r\n"));
		assertEquals(sym("a b"), RubyYaml.load("--- :'a b'\n"));
		assertEquals(1L, RubyYaml.load("--- ! '1'\n"));
		assertEquals(Map.of("x", 31L), RubyYaml.load("---\nx: 0x1F\n"));
		assertEquals(Boolean.TRUE, RubyYaml.load("--- yes\n"));
		assertEquals(null, RubyYaml.load("--- ~\n"));
	}

	@Test
	void rejectsWhatItCannotWriteBackLikePsych() {
		List<String> unsupported = List.of(
				"---\n- &a x\n- *a\n", // anchors and aliases
				"--- 1.5\n", // float
				"--- 2026-11-28\n", // date
				"--- 2026-11-28 12:34:56\n", // time
				"--- !binary |-\n  YWJj\n",
				"--- !ruby/object:Foo\na: 1\n",
				"--- !ruby/hash-with-ivars:Foo\nelements: {}\n",
				"--- a\n--- b\n", // several documents
				"%YAML 1.1\n--- a\n",
				"---\na: b: c\n",
				"---\n- a\n  b: 1\n");
		for (String y : unsupported) {
			assertThrows(UnsupportedYamlException.class, () -> RubyYaml.load(y), y);
		}
		assertThrows(UnsupportedYamlException.class, () -> RubyYaml.dump(List.of(1.5)));
		assertThrows(UnsupportedYamlException.class, () -> RubyYaml.dump(java.time.LocalDate.of(2026, 1, 1)));
	}
}
