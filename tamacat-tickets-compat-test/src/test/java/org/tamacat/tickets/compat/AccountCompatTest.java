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
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.AccountService;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-111 my account against Redmine 7.0.3 (golden master): names, mail address (tokens deleted),
 * language, notifications, the preferences ({@code others} written back with the keys the form
 * does not know), the validations, and the API key.
 */
class AccountCompatTest {

	static final String HELPERS = """
			def tt_account(login, user_attrs, pref_attrs)
			  u = User.find_by_login(login); User.current = u
			  u.safe_attributes = user_attrs
			  u.pref.safe_attributes = pref_attrs
			  if u.save
			    u.pref.save
			    "saved"
			  else
			    "errors " + u.errors.attribute_names.map(&:to_s).sort.join(",")
			  end
			end
			""";

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private void step(String name, String ruby, Function<AccountService, String> ours) {
		Compat.Run byRedmine = compat.redmineWithOutput(pair, HELPERS + "puts \"OUT:\" + " + ruby + "\n");
		String redmineOut = byRedmine.out().isEmpty() ? "(nothing)" : byRedmine.out().get(byRedmine.out().size() - 1);
		String[] result = new String[1];
		List<String> byTickets = compat.tickets(pair, db -> {
			try {
				result[0] = ours.apply(new AccountService(db.database(), new SettingsRepository(db.database()), Clock.systemUTC()));
			} catch (ValidationException e) {
				// Redmine names the mail error after the association (email_address.address)
				result[0] = "errors " + String.join(",", new TreeSet<>(e.fieldErrors().keySet().stream()
						.map(k -> k.equals("mail") ? "email_address.address" : k).toList()));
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

	private void account(String name, String login, Map<String, Object> user, Map<String, Object> pref) {
		step(name, "tt_account(\"" + login + "\", " + IssueEditCompatTest.ruby(user) + ", " + IssueEditCompatTest.ruby(pref) + ")", s -> {
			long id = 0;
			try (var db = org.tamacat.tickets.store.schema.RedmineDatabase.open(compat.config(pair.ticketsDb(), false))) {
				id = new UserRepository(db.database()).findByLogin(login).orElseThrow().id();
			}
			s.update(id, user, pref);
			return "saved";
		});
	}

	private static Map<String, Object> m(Object... kv) {
		Map<String, Object> map = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			map.put((String) kv[i], kv[i + 1]);
		}
		return map;
	}

	private long id(String login) {
		try (var db = org.tamacat.tickets.store.schema.RedmineDatabase.open(compat.config(pair.ticketsDb(), false))) {
			return new UserRepository(db.database()).findByLogin(login).orElseThrow().id();
		}
	}

	@Test
	void sameChangesAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("account");
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			assertTrue(compat.runner.run(db, IssueQueryCompatTest.ATTRIBUTES).get(0).startsWith("ok"));
			compat.runner.run(db, """
					bob = User.find_by_login("bob")
					Token.create!(user: bob, action: "session")
					Token.create!(user: bob, action: "autologin")
					Token.create!(user: bob, action: "feeds")
					pr = User.find_by_login("alice").pref
					pr[:custom_key] = "kept"
					pr.save!
					puts "OUT:ok"
					""");
		}
		account("names, language, preferences (new row)", "carol", m("firstname", "Caroline", "lastname", "Test2", "language", "ja",
				"mail_notification", "only_my_events"), m("time_zone", "Tokyo", "comments_sorting", "desc", "no_self_notified", "0",
						"auto_watch_on", List.of("issue_created"), "hide_mail", "0"));
		account("time zone only, other keys kept", "alice", m(), m("time_zone", "Hawaii"));
		account("mail change deletes login tokens", "bob", m("mail", "  bob.new@Example.com "), m());
		account("invalid mail", "bob", m("mail", "not a mail"), m());
		account("mail of another user", "bob", m("mail", "alice@example.com"), m());
		account("blank first name", "dave", m("firstname", ""), m());
		account("long first name", "dave", m("firstname", "x".repeat(31)), m());
		account("bad notification", "dave", m("mail_notification", "sometimes"), m());
		account("nothing changed", "alice", m("firstname", "alice"), m());

		long dave = id("dave");
		step("api key created on first show", "User.find_by_login(\"dave\").api_key.size.to_s", s -> String.valueOf(s.apiKey(dave).length()));
		step("api key shown again", "User.find_by_login(\"dave\").api_key.size.to_s", s -> String.valueOf(s.apiKey(dave).length()));
		step("api key reset", "(u = User.find_by_login(\"dave\"); u.api_token.destroy; u.reload; u.api_key.size.to_s)",
				s -> String.valueOf(s.resetApiKey(dave).length()));
		assertEquals(List.of(), differences, differences.size() + " differences");
	}
}
