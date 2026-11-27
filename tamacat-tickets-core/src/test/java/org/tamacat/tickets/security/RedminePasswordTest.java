/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RedminePasswordTest {

	@Test
	void matchesTheAdminOfAReferenceRedmineInstall() {
		// users row 1 of a fresh Redmine 7.0.3 install (password "admin"), docs/reference
		String salt = "fb6f51759a9c944e8268cb6000170010";
		String hashed = "5aee1b19ffa802bc5c3b03ee2515278f4cb990eb";
		assertEquals(hashed, RedminePassword.hash(salt, "admin"));
		assertTrue(RedminePassword.matches(salt, hashed, "admin"));
		assertFalse(RedminePassword.matches(salt, hashed, "Admin"));
		assertFalse(RedminePassword.matches(null, hashed, "admin"));
	}

	@Test
	void createUsesANewSaltEachTime() {
		RedminePassword.Stored a = RedminePassword.create("Password123!");
		RedminePassword.Stored b = RedminePassword.create("Password123!");
		assertEquals(32, a.salt().length());
		assertEquals(40, a.hashedPassword().length());
		assertNotEquals(a.salt(), b.salt());
		assertTrue(RedminePassword.matches(a.salt(), a.hashedPassword(), "Password123!"));
	}
}
