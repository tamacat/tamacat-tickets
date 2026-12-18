/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.LockoutStore;
import org.tamacat.tickets.user.LoginPolicy;
import org.tamacat.tickets.user.LoginService;
import org.tamacat.tickets.user.TwofaService;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-112 two-factor authentication against Redmine 7.0.3: a TOTP code (accepted once, then
 * refused as a replay), backup codes (used once, only the user's own), wrong codes, the password
 * step, whether the setting makes users set it up, and a key Redmine ciphered.
 */
class TwofaCompatTest {

	static final String KEY = "JBSWY3DPEHPK3PXP";

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private void step(String name, String ruby, Function<RedmineDatabase, String> ours) {
		Compat.Run byRedmine = compat.redmineWithOutput(pair, "puts \"OUT:\" + (" + ruby + ").to_s\n");
		String redmineOut = byRedmine.out().isEmpty() ? "(nothing)" : byRedmine.out().get(byRedmine.out().size() - 1);
		String[] result = new String[1];
		List<String> byTickets = compat.tickets(pair, db -> result[0] = ours.apply(db));
		if (!redmineOut.equals(result[0])) {
			differences.add(name + " result\n    redmine: " + redmineOut + "\n    tickets: " + result[0]);
		}
		if (!byRedmine.diff().equals(byTickets)) {
			differences.add(name + " changes\n    redmine: " + String.join("\n             ", byRedmine.diff())
					+ "\n    tickets: " + String.join("\n             ", byTickets));
		}
	}

	private static TwofaService service(RedmineDatabase db, String cipherKey) {
		return new TwofaService(db.database(), new SettingsRepository(db.database()), Clock.systemUTC(), cipherKey);
	}

	private static long id(RedmineDatabase db, String login) {
		return new UserRepository(db.database()).findByLogin(login).orElseThrow().id();
	}

	@Test
	void sameAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("twofa");
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			compat.runner.run(db, """
					alice, bob = User.find_by_login("alice"), User.find_by_login("bob")
					alice.update_columns(twofa_scheme: "totp", twofa_totp_key: "%s")
					t = Token.create!(user_id: alice.id, action: "twofa_backup_code"); t.update_columns(value: "a1b2c3d4e5f6")
					t = Token.create!(user_id: alice.id, action: "twofa_backup_code"); t.update_columns(value: "0f0f0f0f0f0f")
					t = Token.create!(user_id: bob.id, action: "twofa_backup_code"); t.update_columns(value: "bbbbbbbbbbbb")
					puts "OUT:ok"
					""".formatted(KEY));
		}
		String code = TwofaService.totp(KEY, System.currentTimeMillis() / 1000);
		String verify = "Redmine::Twofa.for_user(User.find_by_login(\"alice\")).verify!(\"%s\")";
		step("totp code", verify.formatted(code.substring(0, 3) + " " + code.substring(3)),
				db -> String.valueOf(service(db, null).verify(id(db, "alice"), code.substring(0, 3) + " " + code.substring(3))));
		step("the same code again", verify.formatted(code), db -> String.valueOf(service(db, null).verify(id(db, "alice"), code)));
		step("backup code", verify.formatted("A1B2 C3D4 E5F6"),
				db -> String.valueOf(service(db, null).verify(id(db, "alice"), "A1B2 C3D4 E5F6")));
		step("backup code used again", verify.formatted("a1b2c3d4e5f6"),
				db -> String.valueOf(service(db, null).verify(id(db, "alice"), "a1b2c3d4e5f6")));
		// Token.find_active_user touches a token not used for a minute: set the time, or it depends on how fast the test runs
		compat.sqlOnBoth(pair, "update tokens set updated_on = utc_timestamp() - interval 10 minute where `value` = 'bbbbbbbbbbbb'");
		step("another user's backup code", verify.formatted("bbbbbbbbbbbb"),
				db -> String.valueOf(service(db, null).verify(id(db, "alice"), "bbbbbbbbbbbb")));
		compat.sqlOnBoth(pair, "update tokens set updated_on = utc_timestamp() + interval 1 hour where `value` = 'bbbbbbbbbbbb'");
		step("another user's backup code, used lately", verify.formatted("bbbbbbbbbbbb"),
				db -> String.valueOf(service(db, null).verify(id(db, "alice"), "bbbbbbbbbbbb")));
		step("wrong code", verify.formatted("000000"), db -> String.valueOf(service(db, null).verify(id(db, "alice"), "000000")));
		step("password step", "User.try_to_login!(\"alice\", \"Password123!\").twofa_active?", db -> {
			var users = new UserRepository(db.database());
			var r = new LoginService(users, new LockoutStore.Memory(), LoginPolicy.DEFAULT, Clock.systemUTC(), true, service(db, null))
					.authenticate("alice", "Password123!", "192.0.2.1");
			return String.valueOf(r instanceof LoginService.Result.TwofaRequired);
		});
		compat.sqlOnBoth(pair, "delete from settings where name = 'twofa'", "insert into settings (name, value, updated_on) values ('twofa', '2', now())");
		step("required by the setting", "User.find_by_login(\"bob\").must_activate_twofa?",
				db -> String.valueOf(service(db, null).mustActivate(new UserRepository(db.database()).findByLogin("bob").orElseThrow())));
		step("not for a user who has it", "User.find_by_login(\"alice\").must_activate_twofa?",
				db -> String.valueOf(service(db, null).mustActivate(new UserRepository(db.database()).findByLogin("alice").orElseThrow())));

		// a key ciphered as Redmine does with database_cipher_key (Redmine::Ciphering.encrypt_text)
		List<String> ciphered = compat.runner.run(pair.ticketsDb(), """
				c = OpenSSL::Cipher.new("aes-256-cbc"); iv = c.random_iv; c.encrypt
				c.key = Digest::SHA256.hexdigest("compat-cipher")[0..31]; c.iv = iv
				e = c.update("%s"); e << c.final
				v = "aes-256-cbc:" + [e, iv].map { |x| Base64.strict_encode64(x) }.join("--")
				User.find_by_login("dave").update_columns(twofa_scheme: "totp", twofa_totp_key: v)
				puts "OUT:ok"
				""".formatted(KEY));
		assertEquals(List.of("ok"), ciphered);
		try (RedmineDatabase db = RedmineDatabase.open(compat.config(pair.ticketsDb(), true))) {
			String now = TwofaService.totp(KEY, System.currentTimeMillis() / 1000);
			assertTrue(service(db, "compat-cipher").verify(id(db, "dave"), now), "deciphered key");
			assertInstanceOf(Boolean.class, service(db, null).verify(id(db, "dave"), now)); // no key: refused, no failure
		}
		assertEquals(List.of(), differences, differences.size() + " differences");
	}
}
