/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.edit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/** Watchers and relations on H2 (compared with Redmine in RelationWatcherCompatTest). */
class RelationWatcherTest {

	private PooledDatabase pdb;
	private Database db;
	private IssueEditService issues;
	private WatcherService watchers;

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "relations");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		db.update(PreparedSql.of("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type,"
				+ " mail_notification, must_change_passwd, twofa_required) values (10, 'bob', '', 'Bob', 'B', ?, 1, '', 'User', '', ?, ?)",
				false, false, false));
		db.update(PreparedSql.of("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members)"
				+ " values (1, 'P', 'p', ?, 1, 1, 2, ?)", true, false));
		db.update(PreparedSql.of("insert into enabled_modules (project_id, name) values (1, 'issue_tracking')"));
		db.update(PreparedSql.of("insert into projects_trackers (project_id, tracker_id) values (1, 1)"));
		issues = new IssueEditService(db, new SettingsRepository(db), Clock.systemUTC());
		watchers = new WatcherService(db);
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private UserAccount user(String login) {
		return new UserRepository(db).findByLogin(login).orElseThrow();
	}

	private long issue(String subject) {
		return issues.create(user("admin"), Map.of("project_id", "p", "tracker_id", "1", "subject", subject)).issueId();
	}

	private long count(String sql, Object... args) {
		return db.queryOne(PreparedSql.of(sql, args), r -> r.getLong(1)).orElse(0L);
	}

	@Test
	void watchers() {
		long a = issue("a");
		UserAccount bob = user("bob");
		watchers.watch(a, bob);
		watchers.watch(a, bob); // no duplicate
		assertEquals(1, count("select count(*) from watchers where watchable_id = ? and user_id = 10", a));
		watchers.unwatch(a, bob);
		assertEquals(0, count("select count(*) from watchers where watchable_id = ? and user_id = 10", a));
		// a non member may not add or remove others
		assertThrows(ForbiddenException.class, () -> watchers.add(a, bob, List.of(1L)));
		watchers.add(a, user("admin"), List.of(10L, 99999L));
		assertEquals(1, count("select count(*) from watchers where watchable_id = ? and user_id = 10", a));
	}

	@Test
	void relations() {
		long a = issue("a");
		long b = issue("b");
		long c = issue("c");
		UserAccount admin = user("admin");
		// relates: stored with the smaller id first; blocked: stored reversed as blocks
		assertEquals(1, issues.addRelations(b, admin, null, String.valueOf(a), null).size());
		assertEquals(1, count("select count(*) from issue_relations where issue_from_id = ? and issue_to_id = ? and relation_type = 'relates'",
				a, b));
		issues.addRelations(a, admin, "blocked", "#" + c, null);
		assertEquals(1, count("select count(*) from issue_relations where issue_from_id = ? and issue_to_id = ? and relation_type = 'blocks'",
				c, a));
		// both issues get a journal
		assertEquals(2, count("select count(*) from journal_details where property = 'relation' and prop_key in ('blocks', 'blocked')"));
		var errors = issues.addRelations(c, admin, "blocks", String.valueOf(a), null).get(0);
		assertNull(errors.relationId());
		assertEquals("error.taken", errors.errors().values().iterator().next());
		assertEquals("error.invalid", issues.addRelations(a, admin, "relates", String.valueOf(a), null).get(0).errors().get("issue_to_id"));
		long rel = db.queryOne(PreparedSql.of("select id from issue_relations where relation_type = 'blocks'"), r -> r.getLong(1)).orElseThrow();
		assertThrows(ForbiddenException.class, () -> issues.deleteRelation(rel, user("bob")));
		issues.deleteRelation(rel, admin);
		assertEquals(0, count("select count(*) from issue_relations where id = ?", rel));
	}
}
