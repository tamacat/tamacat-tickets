/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.authsource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Against a directory server: {@code TTKT_TEST_LDAP} = host:port of an OpenLDAP with the users of
 * docs/OPERATIONS.md (dc=example,dc=org; LDAPS on {@code TTKT_TEST_LDAPS} host:port).
 */
class LdapClientTest {

	private String host;
	private int port;

	@BeforeEach
	void server() {
		String hp = System.getenv("TTKT_TEST_LDAP");
		assumeTrue(hp != null && !hp.isBlank(), "TTKT_TEST_LDAP not set");
		host = hp.substring(0, hp.lastIndexOf(':'));
		port = Integer.parseInt(hp.substring(hp.lastIndexOf(':') + 1));
	}

	private AuthSource source(String account, String password, boolean onthefly, String filter) {
		return new AuthSource(1, "test", host, port, account, password, "ou=people,dc=example,dc=org", "uid", "givenName", "sn", "mail",
				onthefly, false, false, filter, 5);
	}

	private AuthSource reader(boolean onthefly) {
		return source("cn=reader,dc=example,dc=org", "Reader-Pass1", onthefly, null);
	}

	@Test
	void authenticateWithAnAccount() {
		var a = LdapClient.authenticate(reader(true), "lduser1", "Ldap-Pass1").orElseThrow();
		assertEquals("Ldap", a.firstname());
		assertEquals("User1", a.lastname());
		assertEquals("lduser1@example.org", a.mail());
		assertTrue(LdapClient.authenticate(reader(true), "lduser1", "wrong").isEmpty());
		assertTrue(LdapClient.authenticate(reader(true), "nobody", "Ldap-Pass1").isEmpty());
		assertTrue(LdapClient.authenticate(reader(true), "lduser1", "").isEmpty(), "an empty password is an anonymous bind");
		assertEquals("山田", LdapClient.authenticate(reader(true), "yamada", "Ldap-Pass3").orElseThrow().lastname());
		assertEquals(null, LdapClient.authenticate(reader(false), "lduser1", "Ldap-Pass1").orElseThrow().mail(),
				"attributes only for on-the-fly registration");
	}

	@Test
	void injectionInTheLoginDoesNotMatch() {
		assertTrue(LdapClient.authenticate(reader(true), "*", "Ldap-Pass1").isEmpty());
		assertTrue(LdapClient.authenticate(reader(true), "lduser1)(uid=*", "Ldap-Pass1").isEmpty());
	}

	@Test
	void searchAsTheUser() {
		AuthSource asUser = source("uid=$login,ou=people,dc=example,dc=org", null, true, null);
		assertEquals("lduser1@example.org", LdapClient.authenticate(asUser, "lduser1", "Ldap-Pass1").orElseThrow().mail());
		assertTrue(LdapClient.authenticate(asUser, "lduser1", "wrong").isEmpty());
		assertTrue(LdapClient.authenticate(asUser, "lduser1,ou=x", "Ldap-Pass1").isEmpty(), "the login is escaped in the DN");
	}

	@Test
	void filter() {
		AuthSource f = source("cn=reader,dc=example,dc=org", "Reader-Pass1", true, "(!(employeeType=disabled))");
		assertTrue(LdapClient.authenticate(f, "disabled1", "Ldap-Pass4").isEmpty());
		assertTrue(LdapClient.authenticate(f, "lduser1", "Ldap-Pass1").isPresent());
	}

	@Test
	void anonymousSearchIsRefusedByThisServer() {
		assertTrue(LdapClient.authenticate(source(null, null, true, null), "lduser1", "Ldap-Pass1").isEmpty());
	}

	@Test
	void testConnectionAndSearch() {
		LdapClient.testConnection(reader(true));
		AuthSourceException e = assertThrows(AuthSourceException.class,
				() -> LdapClient.testConnection(source("cn=reader,dc=example,dc=org", "wrong", true, null)));
		assertEquals("error.authSource.bindCredentials", e.getMessage());
		assertEquals(2, LdapClient.search(reader(true), "lduser").size());
		assertEquals(0, LdapClient.search(source("uid=$login,ou=people,dc=example,dc=org", null, true, null), "lduser").size());
	}

	@Test
	void unreachable() {
		AuthSource down = new AuthSource(1, "down", host, 1, "cn=reader,dc=example,dc=org", "Reader-Pass1", "dc=example,dc=org", "uid",
				null, null, null, false, false, false, null, 2);
		assertThrows(AuthSourceException.class, () -> LdapClient.authenticate(down, "lduser1", "Ldap-Pass1"));
	}

	@Test
	void ldaps() {
		String hp = System.getenv("TTKT_TEST_LDAPS");
		assumeTrue(hp != null && !hp.isBlank(), "TTKT_TEST_LDAPS not set");
		String h = hp.substring(0, hp.lastIndexOf(':'));
		int p = Integer.parseInt(hp.substring(hp.lastIndexOf(':') + 1));
		AuthSource none = new AuthSource(1, "s", h, p, "cn=reader,dc=example,dc=org", "Reader-Pass1", "ou=people,dc=example,dc=org", "uid",
				null, null, null, false, true, false, null, 5);
		assertTrue(LdapClient.authenticate(none, "lduser1", "Ldap-Pass1").isPresent(), "self-signed accepted with verify none");
		AuthSource peer = new AuthSource(1, "s", h, p, "cn=reader,dc=example,dc=org", "Reader-Pass1", "ou=people,dc=example,dc=org", "uid",
				null, null, null, false, true, true, null, 5);
		assertThrows(AuthSourceException.class, () -> LdapClient.authenticate(peer, "lduser1", "Ldap-Pass1"),
				"a self-signed certificate is refused with verify peer");
	}
}
