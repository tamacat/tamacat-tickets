/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserRepository;
import org.tamacat.tickets.common.NotFoundException;

/** The revisions of repositories on H2 (T-607). */
class RepositoryServiceTest {

	private static final Instant T = Instant.parse("2026-11-01T00:00:00Z");

	private PooledDatabase pdb;
	private Database db;
	private RepositoryService service;

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "repository");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		service = new RepositoryService(db);
		for (Object[] u : new Object[][] { { 10, "bob" }, { 12, "dave" } }) {
			sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type, mail_notification,"
					+ " must_change_passwd, twofa_required) values (?, ?, '', ?, 'X', ?, 1, '', 'User', 'all', ?, ?)", u[0], u[1], u[1], false,
					false, false);
		}
		// a public project where bob is a manager, a private one where bob is a manager too
		sql("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members) values (1, 'P', 'p', ?, 1, 1, 2, ?),"
				+ " (2, 'Q', 'q', ?, 1, 3, 4, ?)", true, false, false, false);
		for (int p = 1; p <= 2; p++) {
			sql("insert into enabled_modules (project_id, name) values (?, 'repository'), (?, 'issue_tracking')", p, p);
			sql("insert into members (id, user_id, project_id, created_on, mail_notification) values (?, 10, ?, ?, ?)", p, p, T, false);
			long manager = db.queryOne(PreparedSql.of("select id from roles where name = 'Manager'"), r -> r.getLong(1)).orElseThrow();
			sql("insert into member_roles (member_id, role_id) values (?, ?)", p, manager);
		}
		// non-members see the revisions, not the files
		sql("update roles set permissions = ? where builtin = 1", "---\n- :view_issues\n- :view_changesets\n");
		// p: the default Git repository "main" (id 2) and "sub" (id 1); q: a Subversion one
		sql("insert into repositories (id, project_id, url, identifier, is_default, type) values (1, 1, 'u', 'sub', ?, 'Repository::Git'),"
				+ " (2, 1, 'u', 'main', ?, 'Repository::Git'), (3, 2, 'u', '', ?, 'Repository::Subversion')", false, true, true);
		// main: 1 <- 2 <- 3 (merge of 2 and 4), 4 and 3 at the same time; 5 by bob
		Object[][] cs = { { 1, 2, "aaaa1111", 0, "First\nmore" }, { 2, 2, "bbbb2222", 1, "Second refs #1" },
				{ 3, 2, "cccc3333", 3, "Merge" }, { 4, 2, "dd%d4444", 3, "Topic" }, { 5, 2, "eeee5555", 4, "Fifth" },
				{ 6, 1, "ffff6666", 0, "Sub" }, { 7, 3, "12", 0, "Svn r12" } };
		for (Object[] c : cs) {
			sql("insert into changesets (id, repository_id, revision, scmid, committer, committed_on, comments, user_id) values"
					+ " (?, ?, ?, ?, ?, ?, ?, ?)", c[0], c[1], c[2], ((Integer) c[1]) == 3 ? BindValue.ofNull(Types.VARCHAR) : c[2] + "0123456789abcdef",
					"Someone <s@x>", T.plusSeconds(3600L * (Integer) c[3]), c[4], ((Integer) c[0]) == 5 ? 10 : BindValue.ofNull(Types.INTEGER));
		}
		sql("insert into changeset_parents (changeset_id, parent_id) values (2, 1), (3, 2), (3, 4)");
		// 2: a rename (a -> b), a copy (c -> d), a modification, a plain deletion
		sql("insert into changes (changeset_id, action, path, from_path, from_revision) values (2, 'A', '/b', '/a', 'aaaa1111'),"
				+ " (2, 'D', '/a', null, null), (2, 'A', '/x/d', '/c', 'aaaa1111'), (2, 'M', '/x/m', null, null), (2, 'D', '/z', null, null)");
		// issue 1 in p, issue 2 in q
		for (int i = 1; i <= 2; i++) {
			sql("insert into issues (id, tracker_id, project_id, subject, status_id, priority_id, author_id, created_on, updated_on,"
					+ " lock_version, done_ratio, root_id, lft, rgt, is_private) values (?, 1, ?, ?, 1, 2, 1, ?, ?, 0, 0, ?, 1, 2, ?)", i, i,
					"Issue " + i, T, T, i, false);
		}
		sql("insert into changesets_issues (changeset_id, issue_id) values (2, 1), (2, 2), (7, 1), (1, 1)");
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private AccessControl access(String login) {
		return AccessControl.forUser(db, new UserRepository(db).findByLogin(login).orElseThrow());
	}

	@Test
	void repositories() {
		// the default first, then by identifier; no identifier: the default (else the first)
		assertEquals(List.of("main", "sub"), service.repositories(1).stream().map(RepositoryService.Repo::identifier).toList());
		assertEquals(2, service.find(1, null).id());
		assertEquals(1, service.find(1, "sub").id());
		assertEquals(1, service.find(1, "1").id());
		assertThrows(NotFoundException.class, () -> service.find(1, "3"));
		assertThrows(NotFoundException.class, () -> service.find(1, "nosuch"));
		sql("update repositories set is_default = ? where id = 2", false);
		assertEquals(2, service.find(1, null).id());
		assertEquals("main", service.find(1, null).identifierParam());
		// a default without an identifier: its id, and no name
		RepositoryService.Repo svn = service.find(2, "");
		assertEquals("3", svn.identifierParam());
		assertNull(svn.name());
	}

	@Test
	void revisions() {
		RepositoryService.Repo main = service.find(1, "main");
		RepositoryService.Page page = service.revisions(main, 1, 2);
		assertEquals(5, page.count());
		// committed_on DESC, id DESC
		assertEquals(List.of(5L, 4L), page.changesets().stream().map(RepositoryService.Changeset::id).toList());
		assertEquals(List.of(3L, 2L), service.revisions(main, 2, 2).changesets().stream().map(RepositoryService.Changeset::id).toList());
		assertEquals(List.of(), service.revisions(main, 9, 2).changesets());
		assertEquals("bob X", service.revisions(main, 1, 1).changesets().get(0).author());
		assertEquals("Someone ", page.changesets().get(1).author());
	}

	@Test
	void byName() {
		RepositoryService.Repo main = service.find(1, "main");
		// Git: the revision, else a prefix of the scmid; LIKE wildcards are literal
		assertEquals(1, service.byName(main, "aaaa1111").id());
		assertEquals(1, service.byName(main, "aaaa").id());
		assertEquals(4, service.byName(main, "dd%d").id());
		assertNull(service.byName(main, "%"));
		assertNull(service.byName(main, "_"));
		assertNull(service.byName(main, "ffff"));
		// others: digits are the exact revision
		RepositoryService.Repo svn = service.find(2, null);
		assertEquals(7, service.byName(svn, "12").id());
		assertNull(service.byName(svn, "1"));
	}

	@Test
	void revision() {
		RepositoryService.Repo main = service.find(1, "main");
		// the same time as 3: ordered by id
		RepositoryService.Detail d = service.revision(main, "cccc", access("bob"));
		assertEquals(2, d.previous().id());
		assertEquals(4, d.next().id());
		assertEquals(3, service.revision(main, "dd%d", access("bob")).previous().id());
		assertEquals(List.of(2L, 4L), d.parents().stream().map(RepositoryService.Changeset::id).sorted().toList());
		assertEquals(List.of(), d.children());
		assertNull(service.revision(main, "aaaa", access("bob")).previous());
		assertNull(service.revision(main, "eeee", access("bob")).next());

		// changes: a rename and a copy; the deletion of the renamed path is left out
		d = service.revision(main, "bbbb", access("bob"));
		assertEquals(List.of("R /b /a", "C /x/d /c", "M /x/m", "D /z"),
				d.changes().stream().map(c -> c.action() + " " + c.path() + (c.fromPath() == null ? "" : " " + c.fromPath())).toList());
		assertEquals(List.of(3L), d.children().stream().map(RepositoryService.Changeset::id).toList());
		// the visible issues
		assertEquals(List.of(1L, 2L), d.issues().stream().map(RepositoryService.IssueRef::id).toList());
		d = service.revision(main, "bbbb", access("dave"));
		assertEquals(List.of(1L), d.issues().stream().map(RepositoryService.IssueRef::id).toList());
		// without browse_repository: no changes
		assertNull(d.changes());

		assertThrows(NotFoundException.class, () -> service.revision(main, "ffff", access("bob")));
	}

	@Test
	void issueChangesets() {
		// committed_on, id; dave cannot see q's revisions
		assertEquals(List.of(1L, 7L, 2L),
				service.issueChangesets(1, access("bob")).stream().map(c -> c.changeset().id()).toList());
		List<RepositoryService.IssueChangeset> list = service.issueChangesets(1, access("dave"));
		assertEquals(List.of(1L, 2L), list.stream().map(c -> c.changeset().id()).toList());
		assertEquals(List.of(false, true), list.stream().map(RepositoryService.IssueChangeset::hasChanges).toList());
		assertEquals(List.of(false, false), list.stream().map(RepositoryService.IssueChangeset::browse).toList());
		assertEquals(true, service.issueChangesets(1, access("bob")).get(2).browse());
	}

	@Test
	void identifiers() {
		RepositoryService.Repo git = new RepositoryService.Repo(1, 1, "main", true, "Repository::Git");
		RepositoryService.Repo hg = new RepositoryService.Repo(2, 1, "hg", false, "Repository::Mercurial");
		RepositoryService.Repo svn = new RepositoryService.Repo(3, 1, null, true, "Repository::Subversion");
		RepositoryService.Changeset c = new RepositoryService.Changeset(1, 1, "123", "0123456789abcdef0123", "c", T,
				"Short line\r\nLong text", null, null);
		assertEquals("0123456789abcdef0123", RepositoryService.identifier(git, c));
		assertEquals("123", RepositoryService.formatIdentifier(git, c));
		assertEquals("123:0123456789ab", RepositoryService.formatIdentifier(hg, c));
		assertEquals("123", RepositoryService.formatIdentifier(svn, c));
		assertEquals("Revision 123 (main): Short line", RepositoryService.title("Revision", git, c));
		assertEquals("Revision 123: Short line", RepositoryService.title("Revision", svn, c));
		assertEquals("Short line", c.shortComments());
		assertEquals("Long text", c.longComments());
		// only a text longer than 255 characters is cut, at the next line break
		assertEquals("Short line\nmore", RepositoryService.truncateAtLineBreak("Short line\nmore"));
		String longLine = "x".repeat(250) + " yyyyyyyy";
		assertEquals(longLine + "...", RepositoryService.truncateAtLineBreak(longLine + "\nmore\nlines"));
	}
}
