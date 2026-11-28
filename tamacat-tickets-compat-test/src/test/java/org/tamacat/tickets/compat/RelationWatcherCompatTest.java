/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.issue.edit.WatcherService;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-110 watchers and related issues against Redmine 7.0.3 (golden master): watching oneself,
 * adding and removing watchers, adding relations (stored order, delay, rescheduling, journals on
 * both issues, the validations) and deleting them, with their permissions.
 */
class RelationWatcherCompatTest {

	static final String HELPERS = """
			require "active_support/testing/time_helpers"
			include ActiveSupport::Testing::TimeHelpers
			def tt_watch(login, id, on)
			  u = User.find_by_login(login); User.current = u
			  i = Issue.find_by(id: id)
			  return "notfound" unless i
			  return "forbidden" unless i.visible?(u)
			  i.set_watcher(u, on)
			  "ok"
			end
			def tt_add_watchers(login, id, ids)
			  u = User.find_by_login(login); User.current = u
			  i = Issue.find(id)
			  return "forbidden" unless i.visible?(u) && u.allowed_to?(:add_issue_watchers, i.project)
			  Principal.assignable_watchers.where(id: ids).to_a.each { |w| Watcher.create(watchable: i, user: w) if i.valid_watcher?(w) }
			  "ok"
			end
			def tt_remove_watcher(login, id, uid)
			  u = User.find_by_login(login); User.current = u
			  i = Issue.find(id)
			  return "forbidden" unless i.visible?(u) && u.allowed_to?(:delete_issue_watchers, i.project)
			  w = Principal.find_by(id: uid)
			  return "notfound" unless w
			  i.set_watcher(w, false)
			  "ok"
			end
			def tt_relate(login, id, attrs)
			  u = User.find_by_login(login); User.current = u
			  i = Issue.find(id)
			  return "forbidden" unless i.visible?(u) && u.allowed_to?(:manage_issue_relations, i.project)
			  ids = attrs["issue_to_id"].to_s.split(",").reject(&:blank?)
			  ids = [""] if ids.empty?
			  ids.map do |tid|
			    r = IssueRelation.new
			    r.issue_from = i
			    r.safe_attributes = attrs.merge("issue_to_id" => tid)
			    r.init_journals(u)
			    saved = begin
			      r.save
			    rescue ActiveRecord::RecordNotUnique
			      r.errors.add :base, :taken
			      false
			    end
			    saved ? "saved" : "errors " + r.errors.attribute_names.map(&:to_s).sort.join(",")
			  end.join(";")
			end
			def tt_unrelate(login, rid)
			  u = User.find_by_login(login); User.current = u
			  r = IssueRelation.find_by(id: rid)
			  return "notfound" unless r
			  return "forbidden" unless r.deletable?(u)
			  r.init_journals(u)
			  r.destroy
			  "ok"
			end
			""";

	private interface Op {
		String run(IssueEditService issues, WatcherService watchers, UserAccount user);
	}

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private void step(String name, String login, String rubyCall, Op ours) {
		Compat.Run byRedmine = compat.redmineWithOutput(pair, HELPERS + "travel_to(Time.now.change(usec: 0)) { puts \"OUT:\" + "
				+ rubyCall + " }\n");
		String redmineOut = byRedmine.out().isEmpty() ? "(nothing)" : byRedmine.out().get(byRedmine.out().size() - 1);
		String[] result = new String[1];
		List<String> byTickets = compat.tickets(pair, db -> {
			SettingsRepository settings = new SettingsRepository(db.database());
			IssueEditService issues = new IssueEditService(db.database(), settings, Clock.systemUTC());
			UserAccount user = new UserRepository(db.database()).findByLogin(login).orElseThrow();
			try {
				result[0] = ours.run(issues, new WatcherService(db.database()), user);
			} catch (ForbiddenException e) {
				result[0] = "forbidden";
			} catch (NotFoundException e) {
				result[0] = "notfound";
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

	private void relate(String name, String login, long issue, String type, String to, String delay) {
		StringBuilder attrs = new StringBuilder("{\"issue_to_id\" => " + IssueEditCompatTest.ruby(to));
		if (type != null) {
			attrs.append(", \"relation_type\" => \"").append(type).append('"');
		}
		if (delay != null) {
			attrs.append(", \"delay\" => ").append(IssueEditCompatTest.ruby(delay));
		}
		attrs.append('}');
		step(name, login, "tt_relate(\"" + login + "\", " + issue + ", " + attrs + ")", (i, w, u) -> String.join(";",
				i.addRelations(issue, u, type, to, delay).stream().map(r -> r.relationId() != null ? "saved"
						: "errors " + String.join(",", new TreeSet<>(r.errors().keySet()))).toList()));
	}

	private long relationId(long from, long to) {
		try (RedmineDatabase db = RedmineDatabase.open(compat.config(pair.redmineDb(), false))) {
			return db.database().queryOne(PreparedSql.of("select id from issue_relations where issue_from_id = ? and issue_to_id = ?",
					from, to), r -> r.getLong(1)).orElse(-1L);
		}
	}

	@Test
	void sameChangesAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("relation");
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			assertTrue(compat.runner.run(db, IssueQueryCompatTest.ATTRIBUTES).get(0).startsWith("ok"));
			compat.runner.run(db, "Setting.notified_events = []\nputs 'OUT:ok'");
		}
		long[] pub;
		long priv, closed, group, alice, dave, admin;
		try (RedmineDatabase db = RedmineDatabase.open(compat.config(pair.redmineDb(), false))) {
			var d = db.database();
			pub = d.queryList(PreparedSql.of("select i.id from issues i join projects p on p.id = i.project_id where p.identifier = 'pub'"
					+ " order by i.id"), r -> r.getLong(1)).stream().mapToLong(Long::longValue).toArray();
			priv = d.queryOne(PreparedSql.of("select min(i.id) from issues i join projects p on p.id = i.project_id where p.identifier = 'priv'"),
					r -> r.getLong(1)).orElseThrow();
			closed = d.queryOne(PreparedSql.of("select min(i.id) from issues i join projects p on p.id = i.project_id where p.identifier = 'closed'"),
					r -> r.getLong(1)).orElseThrow();
			group = d.queryOne(PreparedSql.of("select id from users where type = 'Group' and lastname = 'G1'"), r -> r.getLong(1)).orElseThrow();
			alice = d.queryOne(PreparedSql.of("select id from users where login = 'alice'"), r -> r.getLong(1)).orElseThrow();
			dave = d.queryOne(PreparedSql.of("select id from users where login = 'dave'"), r -> r.getLong(1)).orElseThrow();
			admin = 1;
		}
		long a = pub[0], b = pub[1], c = pub[2], e = pub[3], f = pub[4];

		step("watch", "carol", "tt_watch(\"carol\", " + a + ", true)", (i, w, u) -> {
			w.watch(a, u);
			return "ok";
		});
		step("watch again", "carol", "tt_watch(\"carol\", " + a + ", true)", (i, w, u) -> {
			w.watch(a, u);
			return "ok";
		});
		step("unwatch", "carol", "tt_watch(\"carol\", " + a + ", false)", (i, w, u) -> {
			w.unwatch(a, u);
			return "ok";
		});
		step("watch as non member", "bob", "tt_watch(\"bob\", " + a + ", true)", (i, w, u) -> {
			w.watch(a, u);
			return "ok";
		});
		step("watch a private issue", "bob", "tt_watch(\"bob\", " + priv + ", true)", (i, w, u) -> {
			w.watch(priv, u);
			return "ok";
		});
		String ids = "[" + alice + ", " + dave + ", " + group + ", " + admin + ", 99999]";
		step("add watchers", "carol", "tt_add_watchers(\"carol\", " + b + ", " + ids + ")", (i, w, u) -> {
			w.add(b, u, List.of(alice, dave, group, admin, 99999L));
			return "ok";
		});
		step("add watchers without permission", "dave", "tt_add_watchers(\"dave\", " + b + ", [" + alice + "])", (i, w, u) -> {
			w.add(b, u, List.of(alice));
			return "ok";
		});
		step("remove a watcher", "carol", "tt_remove_watcher(\"carol\", " + b + ", " + alice + ")", (i, w, u) -> {
			w.remove(b, u, alice);
			return "ok";
		});
		step("remove an unknown watcher", "carol", "tt_remove_watcher(\"carol\", " + b + ", 99999)", (i, w, u) -> {
			w.remove(b, u, 99999);
			return "ok";
		});

		relate("relates (stored in id order)", "carol", b, null, String.valueOf(a), null);
		relate("blocked by (stored reversed)", "carol", a, "blocked", "#" + c, null);
		relate("the same pair again", "carol", c, "blocks", String.valueOf(a), null);
		relate("itself", "carol", a, "relates", String.valueOf(a), null);
		relate("a hidden issue", "carol", a, "relates", String.valueOf(priv), null);
		relate("another project", "carol", a, "relates", String.valueOf(closed), null);
		relate("precedes with a delay", "carol", e, "precedes", String.valueOf(f), "2");
		relate("circular", "carol", f, "precedes", String.valueOf(e), null);
		relate("bad delay", "carol", e, "follows", String.valueOf(c), "abc");
		relate("several", "carol", c, "copied_to", e + ", " + f, null);
		relate("unknown type", "carol", c, "likes", String.valueOf(b), null);
		relate("without permission", "bob", a, "relates", String.valueOf(e), null);
		long rel = relationId(c, a);
		step("delete without permission", "bob", "tt_unrelate(\"bob\", " + rel + ")", (i, w, u) -> {
			i.deleteRelation(rel, u);
			return "ok";
		});
		step("delete", "carol", "tt_unrelate(\"carol\", " + rel + ")", (i, w, u) -> {
			i.deleteRelation(rel, u);
			return "ok";
		});
		assertEquals(List.of(), differences, differences.size() + " differences");
	}
}
