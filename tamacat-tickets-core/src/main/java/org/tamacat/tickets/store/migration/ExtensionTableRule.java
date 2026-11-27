/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.store.migration;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Migrations may change only the tamacat-tickets extension tables ({@code ttkt_*}); the Redmine
 * tables are never altered (DESIGN.md 4.1, ISSUES.md D-01). Each statement must be one of the
 * forms below and name a {@code ttkt_} table; anything else is rejected before it runs.
 */
final class ExtensionTableRule {

	static final String PREFIX = "ttkt_";

	private static final String NAME = "`?([A-Za-z0-9_]+)`?";
	private static final List<Pattern> FORMS = List.of(
			Pattern.compile("^create\\s+table\\s+(?:if\\s+not\\s+exists\\s+)?" + NAME),
			Pattern.compile("^alter\\s+table\\s+" + NAME),
			Pattern.compile("^drop\\s+table\\s+(?:if\\s+exists\\s+)?" + NAME),
			Pattern.compile("^create\\s+(?:unique\\s+)?index\\s+" + NAME + "\\s+on\\s+" + NAME),
			Pattern.compile("^drop\\s+index\\s+" + NAME + "\\s+on\\s+" + NAME),
			Pattern.compile("^insert\\s+into\\s+" + NAME),
			Pattern.compile("^update\\s+" + NAME),
			Pattern.compile("^delete\\s+from\\s+" + NAME));

	private ExtensionTableRule() {
	}

	/** @throws IllegalStateException if the statement may touch a table other than {@code ttkt_*} */
	static void check(String migration, String statement) {
		String s = statement.strip().toLowerCase(Locale.ROOT);
		for (Pattern form : FORMS) {
			Matcher m = form.matcher(s);
			if (m.find()) {
				// the table is the last name of the form (for indexes: the one after "on")
				String table = m.group(m.groupCount());
				if (!table.startsWith(PREFIX)) {
					throw new IllegalStateException(migration + " touches table '" + table
							+ "'; migrations may change " + PREFIX + "* tables only");
				}
				if (s.contains(" references ") && !referencesOnlyExtensionTables(s)) {
					throw new IllegalStateException(migration + " adds a foreign key to a Redmine table;"
							+ " Redmine deletes rows without knowing about it");
				}
				return;
			}
		}
		throw new IllegalStateException(migration + " has a statement that is not allowed in a migration: "
				+ s.substring(0, Math.min(60, s.length())));
	}

	private static boolean referencesOnlyExtensionTables(String s) {
		Matcher m = Pattern.compile("\\breferences\\s+" + NAME).matcher(s);
		while (m.find()) {
			if (!m.group(1).startsWith(PREFIX)) {
				return false;
			}
		}
		return true;
	}
}
