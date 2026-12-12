/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.common;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class LogTextTest {

	@Test
	void controlCharacters() {
		assertEquals("alice_2026-12-12 INFO forged", LogText.of("alice\n2026-12-12 INFO forged"));
		assertEquals("a_b_c_d", LogText.of("a\rb\tc\u0000d"));
		assertEquals("日本語 😀 ok", LogText.of("日本語 😀 ok"));
		assertEquals("null", LogText.of(null));
	}
}
