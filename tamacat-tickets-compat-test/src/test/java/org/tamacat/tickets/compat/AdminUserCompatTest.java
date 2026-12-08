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
import org.tamacat.tickets.admin.GroupAdmin;
import org.tamacat.tickets.admin.UserAdmin;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;

/**
 * T-301 administration against Redmine 7.0.3 (golden master), stage 3: users (create with
 * preferences, update with password, e-mail, status, groups and notified projects, lock,
 * delete with the references given to Anonymous) and groups (create, rename, users and the
 * memberships they inherit, delete).
 */
class AdminUserCompatTest {

	static final String HELPERS = """
			User.current = User.find(1)
			def tt_res(o)
			  o.save ? "saved #{o.id}" : "errors " + o.errors.attribute_names.map(&:to_s).sort.join(",")
			end
			def tt_user_create(attrs, pref)
			  u = User.new(:language => Setting.default_language, :mail_notification => Setting.default_notification_option, :admin => false)
			  u.safe_attributes = attrs
			  unless u.auth_source_id
			    u.password = attrs["password"]
			    u.password_confirmation = attrs["password_confirmation"]
			  end
			  u.pref.safe_attributes = pref
			  tt_res(u)
			end
			def tt_user_update(id, attrs, pref)
			  u = User.find(id)
			  if attrs["password"].present? && (u.auth_source_id.nil? || attrs["auth_source_id"].blank?)
			    u.password, u.password_confirmation = attrs["password"], attrs["password_confirmation"]
			  end
			  u.safe_attributes = attrs
			  u.pref.safe_attributes = pref
			  r = tt_res(u)
			  u.pref.save if r.start_with?("saved")
			  r
			rescue ActiveRecord::RecordNotFound
			  "notfound"
			end
			def tt_user_status(id, status)
			  User.find(id).update_attribute(:status, status)
			  "ok"
			end
			def tt_user_delete(id)
			  User.find(id).destroy
			  "deleted"
			end
			def tt_group(id, attrs)
			  g = id ? Group.find(id) : Group.new
			  g.safe_attributes = attrs
			  tt_res(g)
			rescue ActiveRecord::RecordNotFound
			  "notfound"
			end
			def tt_group_add(id, ids)
			  g = Group.find(id)
			  users = User.not_in_group(g).where(:id => ids).to_a
			  g.users << users
			  users.map(&:id).sort.join(",")
			end
			def tt_group_remove(id, ids)
			  g = Group.find(id)
			  users = g.users.where(:id => ids).to_a
			  return "notfound" if users.empty?
			  g.users.delete(users)
			  "ok"
			end
			def tt_group_delete(id)
			  Group.find(id).destroy
			  "deleted"
			end
			""";

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private interface Op {
		String run(UserAdmin users, GroupAdmin groups) throws Exception;
	}

	private String step(String name, String rubyCall, Op ours) {
		Compat.Run byRedmine = compat.redmineWithOutput(pair, HELPERS + "puts \"OUT:\" + " + rubyCall + "\n");
		String redmineOut = byRedmine.out().isEmpty() ? "(nothing)" : byRedmine.out().get(byRedmine.out().size() - 1);
		String[] result = new String[1];
		List<String> byTickets = compat.tickets(pair, (RedmineDatabase db) -> {
			try {
				result[0] = ours.run(new UserAdmin(db.database(), new SettingsRepository(db.database()), Clock.systemUTC()),
						new GroupAdmin(db.database(), Clock.systemUTC()));
			} catch (ValidationException e) {
				result[0] = "errors " + String.join(",", new TreeSet<>(e.fieldErrors().keySet()));
			} catch (NotFoundException e) {
				result[0] = "notfound";
			} catch (RuntimeException e) {
				throw e;
			} catch (Exception e) {
				throw new IllegalStateException(e);
			}
		});
		if (!redmineOut.equals(result[0])) {
			differences.add(name + " result\n    redmine: " + redmineOut + "\n    tickets: " + result[0]);
		}
		if (!byRedmine.diff().equals(byTickets)) {
			differences.add(name + " changes\n    redmine: " + String.join("\n             ", byRedmine.diff())
					+ "\n    tickets: " + String.join("\n             ", byTickets));
		}
		return redmineOut;
	}

	private static String r(Object v) {
		return v == null ? "nil" : IssueEditCompatTest.ruby(v);
	}

	private static Map<String, Object> m(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	private static long id(String saved) {
		return Long.parseLong(saved.substring("saved ".length()));
	}

	private String create(String name, Map<String, Object> user, Map<String, Object> pref) {
		return step(name, "tt_user_create(" + r(user) + ", " + r(pref) + ")", (u, g) -> "saved " + u.create(user, pref));
	}

	private String update(String name, long id, Map<String, Object> user, Map<String, Object> pref) {
		return step(name, "tt_user_update(" + id + ", " + r(user) + ", " + r(pref) + ")", (u, g) -> {
			u.update(id, user, pref);
			return "saved " + id;
		});
	}

	private String group(String name, Long id, Map<String, Object> attrs) {
		return step(name, "tt_group(" + (id == null ? "nil" : id) + ", " + r(attrs) + ")", (u, g) -> {
			if (id == null) {
				return "saved " + g.create(attrs);
			}
			g.update(id, attrs);
			return "saved " + id;
		});
	}

	@Test
	void sameUsersAndGroupsAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("admin3");
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
		}
		compat.sqlOnBoth(pair, "insert into tokens (user_id, action, value, created_on, updated_on) values (6, 'session', 'tok1', now(), now()),"
				+ " (6, 'api', 'tok2', now(), now()), (7, 'autologin', 'tok3', now(), now())");
		create("blank", m("login", "", "firstname", "", "lastname", "", "mail", "", "password", "x", "password_confirmation", "y",
				"mail_notification", "bogus", "status", "9"), m());
		create("taken and invalid", m("login", "Alice", "firstname", "a", "lastname", "b", "mail", "bad", "password", "Alice"), m());
		create("bad login", m("login", "a b", "firstname", "x".repeat(31), "lastname", "b", "mail", "ab@example.com", "password",
				"secret123"), m());
		long ann = id(create("create", m("login", "ann", "firstname", "Ann", "lastname", "Lee", "mail", " Ann@Example.com ", "password",
				"secret123", "password_confirmation", "secret123", "admin", "1", "must_change_passwd", "1", "status", "3", "language", "ja",
				"mail_notification", ""), m("hide_mail", "0", "time_zone", "Tokyo", "comments_sorting", "desc")));
		create("mail taken", m("login", "ann2", "firstname", "A", "lastname", "B", "mail", "ann@example.com", "generate_password", "1"), m());
		long gen = id(create("generated password", m("login", "gen", "firstname", "Gen", "lastname", "Erated", "mail", "gen@example.net",
				"generate_password", "1", "mail_notification", "none"), m()));

		update("update names", ann, m("firstname", "Annie", "lastname", "Lee", "login", "annie"), m("comments_sorting", "asc"));
		update("update invalid keeps groups", 6, m("firstname", "", "group_ids", List.of("", "10")), m());
		update("update mail", 6, m("mail", "alice.new@example.com", "mail_notification", "selected", "notified_project_ids", List.of("", "1",
				"2")), m());
		update("update password mismatch", 7, m("password", "newsecret1", "password_confirmation", "other"), m());
		update("update password", 7, m("password", "newsecret1", "password_confirmation", "newsecret1", "status", "1"), m("hide_mail", "1"));
		update("update bad status", ann, m("status", "9"), m());
		update("update groups", 8, m("group_ids", List.of("10")), m());
		update("update groups removed", 6, m("group_ids", List.of("")), m());
		update("unknown user", 999, m("firstname", "x"), m());
		step("lock", "tt_user_status(7, 3)", (u, g) -> {
			u.setStatus(7, UserAdmin.STATUS_LOCKED);
			return "ok";
		});
		step("unlock", "tt_user_status(7, 1)", (u, g) -> {
			u.setStatus(7, UserAdmin.STATUS_ACTIVE);
			return "ok";
		});

		group("group blank", null, m("name", ""));
		group("group taken", null, m("name", "anonymous users"));
		long team = id(group("group create", null, m("name", "Team", "twofa_required", "1", "user_ids", List.of("", "9"))));
		group("group rename with users", team, m("name", "Team A", "user_ids", List.of("9", "6")));
		group("group builtin", 2L, m("name", "x"));
		step("group add users", "tt_group_add(10, [6, 9, 999])", (u, g) -> String.join(",", g.addUsers(10, List.of("6", "9", "999")).stream()
				.map(String::valueOf).sorted().toList()));
		step("group remove users", "tt_group_remove(10, [6, 7])", (u, g) -> {
			g.removeUsers(10, List.of("6", "7"));
			return "ok";
		});
		step("group remove none", "tt_group_remove(10, [7])", (u, g) -> {
			g.removeUsers(10, List.of("7"));
			return "ok";
		});
		step("group delete", "tt_group_delete(10)", (u, g) -> {
			g.delete(10);
			return "deleted";
		});
		step("user delete", "tt_user_delete(7)", (u, g) -> {
			u.delete(7);
			return "deleted";
		});
		step("user delete member", "tt_user_delete(8)", (u, g) -> {
			u.delete(8);
			return "deleted";
		});
		step("user delete new", "tt_user_delete(" + gen + ")", (u, g) -> {
			u.delete(gen);
			return "deleted";
		});
		assertEquals(List.of(), differences, differences.size() + " differences\n" + String.join("\n", differences));
	}
}
