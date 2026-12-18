/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The formats of Redmine 7.0.3's {@code User::USER_FORMATS}. */
class UserNamesTest {

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
			"firstname_lastname       | John Smith  | 太郎 山田  | firstname,lastname,id",
			"firstname_lastinitial    | John S.     | 太郎 山.   | firstname,lastname,id",
			"firstinitial_lastname    | J. Smith    | 太. 山田   | firstname,lastname,id",
			"firstname                | John        | 太郎       | firstname,id",
			"lastname_firstname       | Smith John  | 山田 太郎  | lastname,firstname,id",
			"lastnamefirstname        | SmithJohn   | 山田太郎   | lastname,firstname,id",
			"lastname_comma_firstname | Smith, John | 山田, 太郎 | lastname,firstname,id",
			"lastname                 | Smith       | 山田       | lastname,id",
			"username                 | jsmith      | taro       | login,id" })
	void formats(String format, String john, String taro, String order) {
		UserNames names = UserNames.ofFormat(format);
		assertEquals(john, names.name("John", "Smith", "jsmith"));
		assertEquals(taro, names.name("太郎", "山田", "taro"));
		assertEquals(List.of(order.split(",")).stream().map(c -> "u." + c).toList(), names.order("u"));
	}

	@Test
	void firstInitials() {
		UserNames names = UserNames.ofFormat("firstinitial_lastname");
		assertEquals("J.-P. Lang", names.name("Jean-Philippe", "Lang", "jplang"));
		assertEquals("J. P. Lang", names.name("Jean Ph.", "Lang", "jplang"));
		assertEquals("É. Zola", names.name("Émile", "Zola", "zola"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "firstname_lastname", "firstname_lastinitial", "firstinitial_lastname", "firstname", "lastname_firstname",
			"lastnamefirstname", "lastname_comma_firstname", "lastname", "username" })
	void withoutNames(String format) {
		UserNames names = UserNames.ofFormat(format);
		assertEquals("jsmith", names.name("", "", "jsmith"));
		assertEquals("jsmith", names.name(null, null, "jsmith"));
		assertEquals("", names.name(null, null, null));
		assertEquals("Anonymous", names.name("", "Anonymous", ""), "the anonymous user has no login");
		assertEquals("Anonymous", names.principal("AnonymousUser", "", "Anonymous", ""));
		assertEquals("Developers", names.principal("Group", "", "Developers", ""));
	}

	@Test
	void loginWhenTheFormatGivesNothing() {
		assertEquals("jsmith", UserNames.ofFormat("firstname").name("", "Smith", "jsmith"));
		assertEquals("jsmith", UserNames.ofFormat("lastname").name("John", "", "jsmith"));
	}

	@Test
	void unknownFormatIsTheDefault() {
		assertEquals("John Smith", UserNames.ofFormat(null).name("John", "Smith", "jsmith"));
		assertEquals("John Smith", UserNames.ofFormat("").name("John", "Smith", "jsmith"));
		assertEquals("John Smith", UserNames.ofFormat("nosuch").name("John", "Smith", "jsmith"));
	}

	@Test
	void principalOrder() {
		assertEquals("u.type DESC, u.lastname, u.firstname, u.id", UserNames.ofFormat("lastname_firstname").principalOrder("u"));
		assertEquals("u.type DESC, u.login, u.lastname, u.id", UserNames.ofFormat("username").principalOrder("u"));
		assertEquals("u.type DESC, lower(u.firstname), lower(u.lastname), u.id",
				UserNames.ofFormat("firstname").principalOrderIgnoreCase("u"));
	}
}
