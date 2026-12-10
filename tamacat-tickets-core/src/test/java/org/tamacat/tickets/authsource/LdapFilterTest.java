/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.authsource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class LdapFilterTest {

	@Test
	void validFilters() {
		assertEquals("", LdapFilter.normalize(null));
		assertEquals("", LdapFilter.normalize("  "));
		assertEquals("(objectClass=person)", LdapFilter.normalize("objectClass=person"), "Net::LDAP accepts it without parentheses");
		assertEquals("(&(objectClass=inetOrgPerson)(!(employeeType=disabled)))",
				LdapFilter.normalize(" (&(objectClass=inetOrgPerson)(!(employeeType=disabled))) "));
		assertEquals("(|(ou=a*)(ou=*b)(cn=x\\28y\\29))", LdapFilter.normalize("(|(ou=a*)(ou=*b)(cn=x\\28y\\29))"));
		assertEquals("(memberOf:1.2.840.113556.1.4.1941:=cn=g,dc=example,dc=org)",
				LdapFilter.normalize("(memberOf:1.2.840.113556.1.4.1941:=cn=g,dc=example,dc=org)"));
		assertEquals("(uidNumber>=1000)", LdapFilter.normalize("(uidNumber>=1000)"));
	}

	@Test
	void invalidFilters() {
		assertNull(LdapFilter.normalize("(objectClass=person"));
		assertNull(LdapFilter.normalize("(&)"));
		assertNull(LdapFilter.normalize("(=x)"));
		assertNull(LdapFilter.normalize("(cn=a(b)"));
		assertNull(LdapFilter.normalize("(cn=a)(cn=b)"), "two filters without & or |");
		assertNull(LdapFilter.normalize("(cn=\\zz)"));
	}
}
