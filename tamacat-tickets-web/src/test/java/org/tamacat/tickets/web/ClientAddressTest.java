/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ClientAddressTest {

	static final String HTTPD = "127.0.0.1"; // tamacat-httpd, in the same process
	private final ClientAddress none = ClientAddress.of("");
	private final ClientAddress lb = ClientAddress.of("10.0.0.0/8, 192.0.2.10, 2001:db8::/32");

	@Test
	void withoutTrustedProxiesThePeerIsTheClient() {
		assertEquals("203.0.113.9", none.resolve(HTTPD, "203.0.113.9", null));
		assertEquals("10.1.2.3", none.resolve(HTTPD, "10.1.2.3", "198.51.100.7"), "the chain is ignored");
		assertEquals("10.1.2.3", lb.resolve(HTTPD, "10.1.2.3", null), "trusted peer but no chain");
	}

	@Test
	void behindTrustedProxiesTheRightmostUntrustedAddressIsTheClient() {
		assertEquals("203.0.113.9", lb.resolve(HTTPD, "10.1.2.3", "203.0.113.9"));
		assertEquals("203.0.113.9", lb.resolve(HTTPD, "10.1.2.3", "198.51.100.66, 203.0.113.9"),
				"the left entry was sent by the client and can be forged");
		assertEquals("203.0.113.9", lb.resolve(HTTPD, "192.0.2.10", "203.0.113.9, 10.9.9.9"), "two proxies");
		assertEquals("2001:db9::1", lb.resolve(HTTPD, "2001:db8::5", "2001:db9::1"));
		assertEquals("10.5.5.5", lb.resolve(HTTPD, "10.1.2.3", "10.5.5.5, 10.4.4.4"), "only proxies: the leftmost");
		assertEquals("10.1.2.3", lb.resolve(HTTPD, "10.1.2.3", "evil.example, "), "garbage stops the walk");
		assertEquals("203.0.113.9", lb.resolve(HTTPD, "10.1.2.3", "bad-value, 203.0.113.9"));
	}

	@Test
	void anUntrustedPeerCannotChooseItsAddress() {
		assertEquals("198.51.100.7", lb.resolve(HTTPD, "198.51.100.7", "10.0.0.1"));
		assertEquals("198.51.100.7", lb.resolve(HTTPD, "198.51.100.7", "203.0.113.9"));
	}

	@Test
	void headersAreIgnoredWhenNotThroughTamacatHttpd() {
		assertEquals("198.51.100.7", lb.resolve("198.51.100.7", "10.0.0.1", "203.0.113.9"));
		assertEquals(HTTPD, lb.resolve(HTTPD, null, "203.0.113.9"));
		assertEquals(HTTPD, lb.resolve(HTTPD, "not-an-ip", "203.0.113.9"));
	}

	@Test
	void rangesAndLiterals() {
		assertTrue(lb.isTrusted("10.255.255.255"));
		assertFalse(lb.isTrusted("11.0.0.0"));
		assertTrue(lb.isTrusted("192.0.2.10"));
		assertFalse(lb.isTrusted("192.0.2.11"));
		assertTrue(ClientAddress.of("192.168.4.0/22").isTrusted("192.168.7.200"));
		assertFalse(ClientAddress.of("192.168.4.0/22").isTrusted("192.168.8.1"));
		assertTrue(ClientAddress.of("0.0.0.0/0").isTrusted("8.8.8.8"));
		assertFalse(lb.isTrusted("localhost"), "no DNS lookups");
		assertNull(ClientAddress.literal("999.1.1.1"));
		assertNull(ClientAddress.literal("example.com"));
		assertThrows(IllegalArgumentException.class, () -> ClientAddress.of("10.0.0.0/33"));
		assertThrows(IllegalArgumentException.class, () -> ClientAddress.of("lb.example"));
		assertFalse(none.hasTrustedProxies());
	}
}
