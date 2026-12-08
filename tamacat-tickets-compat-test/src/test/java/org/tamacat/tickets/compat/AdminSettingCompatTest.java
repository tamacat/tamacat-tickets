/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.tamacat.tickets.admin.SettingAdmin;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.store.schema.RedmineDatabase;

/**
 * T-301 administration against Redmine 7.0.3 (golden master), stage 4: saving the settings form
 * ({@code Setting.set_all_from_params}): validation, rows inserted or updated, serialized
 * settings, integer settings, unknown names, the commit keywords and turning off two-factor
 * authentication.
 */
class AdminSettingCompatTest {

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private void step(String name, Map<String, Object> settings) {
		Compat.Run byRedmine = compat.redmineWithOutput(pair, "User.current = User.find(1)\nh = " + IssueEditCompatTest.ruby(settings)
				+ "\nif h['default_issue_due_date_offset_enabled'] == '0' then h['default_issue_due_date_offset'] = '' end\n"
				+ "e = Setting.set_all_from_params(h)\nputs \"OUT:\" + (e.blank? ? \"ok\" : \"errors \" + e.map {|k, m| k.to_s}.uniq.sort.join(\",\"))\n");
		String redmineOut = byRedmine.out().isEmpty() ? "(nothing)" : byRedmine.out().get(byRedmine.out().size() - 1);
		String[] result = new String[1];
		List<String> byTickets = compat.tickets(pair, (RedmineDatabase db) -> {
			try {
				new SettingAdmin(db.database(), Clock.systemUTC()).save(settings);
				result[0] = "ok";
			} catch (ValidationException e) {
				result[0] = "errors " + String.join(",", new TreeSet<>(e.fieldErrors().keySet()));
			}
		});
		if (!redmineOut.equals(result[0])) {
			differences.add(name + " result\n    redmine: " + redmineOut + "\n    tickets: " + result[0]);
		}
		if (!byRedmine.diff().equals(byTickets)) {
			differences.add(name + " changes\n    redmine: " + String.join("\n             ", byRedmine.diff())
					+ "\n    tickets: " + String.join("\n             ", byTickets));
		}
	}

	private static Map<String, Object> m(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	@Test
	void sameSettingsAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("admin4");
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
		}
		compat.sqlOnBoth(pair, "update users set twofa_scheme = 'totp', twofa_totp_key = 'x' where id = 6",
				"insert into tokens (user_id, action, value, created_on, updated_on) values (6, 'twofa_backup_code', 'b1', now(), now())");
		step("invalid", m("mail_from", "not an address", "default_issue_due_date_offset", "-3", "mail_handler_enable_regex_delimiters", "1",
				"mail_handler_body_delimiters", "ok\n(bad", "app_title", "Not saved"));
		step("offset not a number", m("default_issue_due_date_offset", "x", "default_issue_due_date_offset_enabled", "1"));
		step("general", m("app_title", "Tickets", "welcome_text", "Hello\r\nworld", "per_page_options", "25,50", "mail_from",
				"Tickets <tickets@example.com>", "unknown_setting", "x", "login_required", "1"));
		step("same again", m("app_title", "Tickets", "login_required", "1"));
		step("integers", m("password_min_length", "10", "attachment_max_size", "abc", "activity_days_default", " 7"));
		step("serialized", m("password_required_char_classes", List.of("", "uppercase", "digits"), "default_projects_modules", List.of("",
				"issue_tracking", "wiki"), "issue_list_default_columns", List.of(""), "text_formatting", "common_mark"));
		step("offset disabled", m("default_issue_due_date_offset_enabled", "0", "default_issue_due_date_offset", "5"));
		step("offset", m("default_issue_due_date_offset_enabled", "1", "default_issue_due_date_offset", " 5 "));
		step("commit keywords", m("commit_update_keywords", m("keywords", List.of("fixes, closes", "", "refs"), "status_id", List.of("5", "3",
				""), "done_ratio", List.of("100", "", ""))));
		step("twofa off", m("twofa", "0"));
		assertEquals(List.of(), differences, differences.size() + " differences\n" + String.join("\n", differences));
	}
}
