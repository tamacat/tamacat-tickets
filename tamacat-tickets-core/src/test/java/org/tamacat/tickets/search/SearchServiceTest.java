/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.search;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

/** {@code Redmine::Search::Tokenizer} (the queries are compared with Redmine in ActivitySearchCompatTest). */
class SearchServiceTest {

	@Test
	void tokens() {
		assertEquals(List.of("hello", "bye bye"), SearchService.tokens("hello \"bye bye\""));
		assertEquals(List.of("foo bar"), SearchService.tokens("\" foo bar \""));
		// at least 2 characters, or a Han character; distinct; 5 at most
		assertEquals(List.of("ab", "子"), SearchService.tokens("a ab 子 ab"));
		assertEquals(List.of("t1", "t2", "t3", "t4", "t5"), SearchService.tokens("t1 t2 t3 t4 t5 t6"));
		// ideographic space separates, a tab does not
		assertEquals(List.of("検索", "語"), SearchService.tokens("検索　語"));
		assertEquals(List.of("a\tb"), SearchService.tokens("a\tb"));
		assertEquals(List.of(), SearchService.tokens("   "));
	}
}
