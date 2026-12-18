/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.user.UserNames;

/**
 * The repositories' changesets as Redmine 7.0.3 keeps them in the DB (T-607): the revisions of a
 * repository ({@code RepositoriesController#revisions}), a revision ({@code #revision}: parents,
 * children, previous and next, related issues and the changed files), the revisions of an issue.
 * Read only: browsing files, diffs and fetching changesets need the SCM commands and stay in Redmine.
 */
public final class RepositoryService {

	public static final String MODULE = "repository";

	/** A repository; {@code type} is Redmine's class name (Repository::Git ...). */
	public record Repo(long id, long projectId, String identifier, boolean isDefault, String type) {

		/** {@code Repository#identifier_param}. */
		public String identifierParam() {
			return identifier == null || identifier.isEmpty() ? String.valueOf(id) : identifier;
		}

		/** The SCM's name (Git, Mercurial, Subversion ...). */
		public String scm() {
			String t = type == null ? "" : type.replaceFirst("^Repository::", "");
			return switch (t) {
			case "Cvs" -> "CVS";
			default -> t;
			};
		}

		/** {@code Repository#name}: the identifier, else "main repository" (null here) for the default, else the SCM. */
		public String name() {
			if (identifier != null && !identifier.isEmpty()) {
				return identifier;
			}
			return isDefault ? null : scm();
		}

		boolean git() {
			return "Repository::Git".equals(type);
		}

		boolean mercurial() {
			return "Repository::Mercurial".equals(type);
		}
	}

	/** A changeset; {@code userName} is the Redmine user's name when the committer is mapped to one. */
	public record Changeset(long id, long repositoryId, String revision, String scmid, String committer, Instant committedOn, String comments,
			Long userId, String userName) {

		/** {@code Changeset#author} as text: the user, else the committer up to "&lt;". */
		public String author() {
			if (userName != null) {
				return userName;
			}
			String c = committer == null ? "" : committer;
			int i = c.indexOf('<');
			return i < 0 ? c : c.substring(0, i);
		}

		/** {@code Changeset#short_comments}: the first line. */
		public String shortComments() {
			String c = comments == null ? "" : comments;
			java.util.regex.Matcher m = Pattern.compile("\\A(.+?)\\r?\\n(.*)$", Pattern.DOTALL).matcher(c);
			return m.find() ? m.group(1) : c;
		}

		/** {@code Changeset#long_comments}: the rest, stripped. */
		public String longComments() {
			String c = comments == null ? "" : comments;
			java.util.regex.Matcher m = Pattern.compile("\\A(.+?)\\r?\\n(.*)$", Pattern.DOTALL).matcher(c);
			return m.find() ? m.group(2).strip() : "";
		}
	}

	/** A changed file ({@code changes}); {@code action} A, M, D, or C / R as the revision page shows it. */
	public record Change(String action, String path, String fromPath, String fromRevision, String revision) {
	}

	public record IssueRef(long id, String tracker, String subject, boolean closed, long projectId, String projectName) {
	}

	public record Page(List<Changeset> changesets, long count, int page, int perPage) {
	}

	/** The revision page. {@code changes} is null without {@code browse_repository}. */
	public record Detail(Repo repository, Changeset changeset, Changeset previous, Changeset next, List<Changeset> parents,
			List<Changeset> children, List<IssueRef> issues, List<Change> changes) {
	}

	/** A revision of an issue ({@code issue.changesets.visible}). */
	public record IssueChangeset(Changeset changeset, Repo repository, long projectId, String projectIdentifier, String projectName,
			boolean hasChanges, boolean browse) {
	}

	private static final String CS_COLUMNS = "c.id, c.repository_id, c.revision, c.scmid, c.committer, c.committed_on, c.comments, c.user_id,"
			+ " u.firstname u_first, u.lastname u_last, u.login u_login, u.type u_type";
	private static final String CS_FROM = " from changesets c left join users u on u.id = c.user_id";
	private static final String ORDER = " order by c.committed_on DESC, c.id DESC";

	private final Database db;

	public RepositoryService(Database db) {
		this.db = Objects.requireNonNull(db, "db");
	}

	// ---- repositories ---------------------------------------------------------------------------

	/** {@code project.repositories.sort}: the default first, then by identifier. */
	public List<Repo> repositories(long projectId) {
		List<Repo> list = new ArrayList<>(db.queryList(PreparedSql.of("select id, project_id, identifier, is_default, type from repositories"
				+ " where project_id = ? order by id", projectId), RepositoryService::repo));
		list.sort((a, b) -> a.isDefault() ? -1 : b.isDefault() ? 1 : rubyCompare(nz(a.identifier()), nz(b.identifier())));
		return list;
	}

	/**
	 * {@code find_project_repository}: by {@code identifier_param} (digits: the id), else the
	 * project's default repository or its first one.
	 *
	 * @throws NotFoundException no such repository in the project
	 */
	public Repo find(long projectId, String param) {
		if (param != null && !param.isEmpty()) {
			PreparedSql sql = param.matches("\\d+")
					? PreparedSql.of("select id, project_id, identifier, is_default, type from repositories where project_id = ? and id = ?", projectId,
							Long.parseLong(param.length() > 18 ? "0" : param))
					: PreparedSql.of("select id, project_id, identifier, is_default, type from repositories where project_id = ? and identifier = ?"
							+ " order by id", projectId, param);
			return db.queryList(sql, RepositoryService::repo).stream().findFirst().orElseThrow(() -> new NotFoundException("repository " + param));
		}
		// project.repository (the default one), else repositories.first in their order
		List<Repo> all = repositories(projectId);
		return all.stream().filter(Repo::isDefault).findFirst()
				.orElseGet(() -> all.stream().findFirst().orElseThrow(() -> new NotFoundException("repository")));
	}

	/** Whether the project has a repository ({@code project_menu :repository}). */
	public boolean hasRepository(long projectId) {
		return db.queryOne(PreparedSql.of("select count(*) from repositories where project_id = ?", projectId), r -> r.getLong(1)).orElse(0L) > 0;
	}

	// ---- revisions ------------------------------------------------------------------------------

	/** {@code repository.changesets} by {@code committed_on DESC, id DESC}, one page. */
	public Page revisions(Repo repo, int page, int perPage) {
		UserNames names = UserNames.of(db);
		long count = db.queryOne(PreparedSql.of("select count(*) from changesets where repository_id = ?", repo.id()), r -> r.getLong(1)).orElse(0L);
		int p = Math.max(page, 1);
		List<Changeset> list = db.queryList(PreparedSql.of("select " + CS_COLUMNS + CS_FROM + " where c.repository_id = ?" + ORDER
				+ " limit ? offset ?", repo.id(), perPage, (long) (p - 1) * perPage), r -> changeset(r, names));
		return new Page(list, count, p, perPage);
	}

	/**
	 * {@code find_changeset_by_name}: Git by the revision, else the scmid's beginning; Mercurial by
	 * the scmid (a non-digit or longer than 8), else the revision number, else the scmid's beginning;
	 * the others by the revision number (digits), else the revision's beginning. Null when none.
	 */
	public Changeset byName(Repo repo, String name) {
		if (name == null || name.isEmpty()) {
			return null;
		}
		if (repo.git()) {
			Changeset c = first(SqlFragment.of("c.revision = ?", name), repo);
			return c != null ? c : first(SqlFragment.of("c.scmid LIKE ? ESCAPE '!'", like(name) + "%"), repo);
		}
		if (repo.mercurial()) {
			Changeset c = !digits(name) || name.length() > 8 ? first(SqlFragment.of("c.scmid = ?", name), repo)
					: first(SqlFragment.of("c.revision = ?", name), repo);
			return c != null ? c : first(SqlFragment.of("c.scmid LIKE ? ESCAPE '!'", like(name) + "%"), repo);
		}
		if (digits(name)) {
			return first(SqlFragment.of("c.revision = ?", name), repo);
		}
		return first(SqlFragment.of("c.revision LIKE ? ESCAPE '!'", like(name) + "%"), repo);
	}

	private Changeset first(SqlFragment cond, Repo repo) {
		UserNames names = UserNames.of(db);
		return db.queryOne(SqlFragment.join("AND", List.of(SqlFragment.of("c.repository_id = ?", repo.id()), cond))
				.toSql("select " + CS_COLUMNS + CS_FROM + " where").append(ORDER.strip() + " limit 1"), r -> changeset(r, names)).orElse(null);
	}

	/**
	 * {@code RepositoriesController#revision}.
	 *
	 * @throws NotFoundException no such revision ({@code error_scm_not_found})
	 */
	public Detail revision(Repo repo, String name, AccessControl access) {
		UserNames names = UserNames.of(db);
		Changeset c = byName(repo, name);
		if (c == null) {
			throw new NotFoundException("revision " + name);
		}
		Changeset previous = db.queryOne(PreparedSql.of("select " + CS_COLUMNS + CS_FROM + " where c.repository_id = ? and (c.committed_on < ?"
				+ " or (c.committed_on = ? and c.id < ?))" + ORDER + " limit 1", repo.id(), c.committedOn(), c.committedOn(), c.id()),
				r -> changeset(r, names)).orElse(null);
		Changeset next = db.queryOne(PreparedSql.of("select " + CS_COLUMNS + CS_FROM + " where c.repository_id = ? and (c.committed_on > ?"
				+ " or (c.committed_on = ? and c.id > ?)) order by c.committed_on ASC, c.id ASC limit 1", repo.id(), c.committedOn(),
				c.committedOn(), c.id()), r -> changeset(r, names)).orElse(null);
		List<Changeset> parents = db.queryList(PreparedSql.of("select " + CS_COLUMNS + CS_FROM
				+ " join changeset_parents cp on cp.parent_id = c.id where cp.changeset_id = ?", c.id()), r -> changeset(r, names));
		List<Changeset> children = db.queryList(PreparedSql.of("select " + CS_COLUMNS + CS_FROM
				+ " join changeset_parents cp on cp.changeset_id = c.id where cp.parent_id = ?", c.id()), r -> changeset(r, names));
		List<IssueRef> issues = db.queryList(access.issueVisibleCondition().toSql("select issues.id, t.name, issues.subject, s.is_closed,"
				+ " projects.id, projects.name from issues join changesets_issues ci on ci.issue_id = issues.id join projects on projects.id ="
				+ " issues.project_id join trackers t on t.id = issues.tracker_id join issue_statuses s on s.id = issues.status_id where")
				.append("and ci.changeset_id = ? order by issues.id", c.id()),
				r -> new IssueRef(r.getLong(1), r.getString(2), r.getString(3), r.getBoolean(4), r.getLong(5), r.getString(6)));
		List<Change> changes = access.allowedTo("browse_repository", repo.projectId()) ? changes(c.id()) : null;
		return new Detail(repo, c, previous, next, parents, children, issues, changes);
	}

	/**
	 * {@code render_changeset_changes}: the first 1000 changes by path; an addition from a path is
	 * a rename when that path is deleted in the changeset, else a copy; a deletion of a path copied
	 * or renamed from is left out.
	 */
	public List<Change> changes(long changesetId) {
		List<Change> all = db.queryList(PreparedSql.of("select action, path, from_path, from_revision, revision from changes where changeset_id = ?"
				+ " order by path limit 1000", changesetId), r -> new Change(r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5)));
		// filechanges.detect: over all the changes, not only the first 1000
		List<Change> every = db.queryList(PreparedSql.of("select action, path, from_path, from_revision, revision from changes where changeset_id = ?"
				+ " order by id", changesetId), r -> new Change(r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5)));
		List<Change> out = new ArrayList<>();
		for (Change c : all) {
			switch (nz(c.action())) {
			case "A" -> {
				if (c.fromPath() != null && !c.fromPath().isEmpty()) {
					boolean deleted = every.stream().anyMatch(x -> "D".equals(x.action()) && Objects.equals(x.path(), c.fromPath()));
					out.add(new Change(deleted ? "R" : "C", c.path(), c.fromPath(), c.fromRevision(), c.revision()));
				} else {
					out.add(c);
				}
			}
			case "D" -> {
				if (every.stream().noneMatch(x -> Objects.equals(x.fromPath(), c.path()))) {
					out.add(c);
				}
			}
			default -> out.add(c);
			}
		}
		return out;
	}

	/**
	 * {@code @issue.changesets.visible} ({@code committed_on, id}): {@code view_changesets} in the
	 * repository's project.
	 */
	public List<IssueChangeset> issueChangesets(long issueId, AccessControl access) {
		UserNames names = UserNames.of(db);
		Map<Long, Repo> repos = new HashMap<>();
		record Row(Changeset c, long projectId, String identifier, String name) {
		}
		List<Row> rows = db.queryList(access.projectCondition("view_changesets").toSql("select " + CS_COLUMNS
				+ ", projects.id project_id, projects.identifier, projects.name project_name" + CS_FROM
				+ " join changesets_issues ci on ci.changeset_id = c.id join repositories rp on rp.id = c.repository_id"
				+ " join projects on projects.id = rp.project_id where").append("and ci.issue_id = ? order by c.committed_on, c.id", issueId),
				r -> new Row(changeset(r, names), r.getLong("project_id"), r.getString("identifier"), r.getString("project_name")));
		List<IssueChangeset> out = new ArrayList<>();
		for (Row r : rows) {
			Repo repo = repos.computeIfAbsent(r.c().repositoryId(), id -> db.queryOne(PreparedSql.of("select id, project_id, identifier, is_default,"
					+ " type from repositories where id = ?", id), RepositoryService::repo).orElseThrow());
			boolean hasChanges = db.queryOne(PreparedSql.of("select count(*) from changes where changeset_id = ?", r.c().id()),
					x -> x.getLong(1)).orElse(0L) > 0;
			out.add(new IssueChangeset(r.c(), repo, r.projectId(), r.identifier(), r.name(), hasChanges,
					access.allowedTo("browse_repository", r.projectId())));
		}
		return out;
	}

	// ---- identifiers ----------------------------------------------------------------------------

	/** {@code Changeset#identifier}: the scmid for Git and Mercurial, else the revision. */
	public static String identifier(Repo repo, Changeset c) {
		return repo.git() || repo.mercurial() ? c.scmid() : c.revision();
	}

	/** {@code Changeset#format_identifier}: Git's first 8 characters, Mercurial's "rev:scmid[0,12]", else the identifier. */
	public static String formatIdentifier(Repo repo, Changeset c) {
		if (repo.git()) {
			return prefix(c.revision(), 8);
		}
		if (repo.mercurial()) {
			return c.revision() + ":" + prefix(nz(c.scmid()), 12);
		}
		return identifier(repo, c);
	}

	/** {@code Changeset#title}: "Revision {format_identifier} ({identifier}): {short_comments}". */
	public static String title(String revisionLabel, Repo repo, Changeset c) {
		String r = repo.identifier() != null && !repo.identifier().isEmpty() ? " (" + repo.identifier() + ")" : "";
		String s = c.shortComments();
		return revisionLabel + " " + formatIdentifier(repo, c) + r + (s.isBlank() ? "" : ": " + s);
	}

	/** {@code truncate_at_line_break(text, 255)}: a text longer than 255 characters on its first lines is cut at the next line break. */
	public static String truncateAtLineBreak(String text) {
		if (text == null) {
			return null;
		}
		return Pattern.compile("^(.{255}[^\\n]*)\\n.+$", Pattern.DOTALL | Pattern.MULTILINE).matcher(text).replaceFirst("$1...");
	}

	// ---- helpers --------------------------------------------------------------------------------

	private static Repo repo(org.tamacat.sql.Row r) throws java.sql.SQLException {
		return new Repo(r.getLong(1), r.getLong(2), r.getString(3), r.getBoolean(4), r.getString(5));
	}

	static Changeset changeset(org.tamacat.sql.Row r, UserNames names) throws java.sql.SQLException {
		String name = r.getString("u_type") == null ? null
				: names.name(r.getString("u_first"), r.getString("u_last"), r.getString("u_login"));
		return new Changeset(r.getLong(1), r.getLong(2), r.getString(3), r.getString(4), r.getString(5), r.getInstant("committed_on"),
				r.getString(7), r.getNullableLong("user_id"), name);
	}

	/** Only ASCII digits ({@code /\A\d*\z/}), without a regular expression. */
	private static boolean digits(String s) {
		return s.chars().allMatch(ch -> ch >= '0' && ch <= '9');
	}

	private static String like(String s) {
		return s.replace("!", "!!").replace("%", "!%").replace("_", "!_");
	}

	private static String prefix(String s, int n) {
		if (s == null) {
			return "";
		}
		return s.codePointCount(0, s.length()) <= n ? s : s.substring(0, s.offsetByCodePoints(0, n));
	}

	/** Ruby's String#&lt;=&gt; (code points). */
	static int rubyCompare(String a, String b) {
		return java.util.Arrays.compare(a.codePoints().toArray(), b.codePoints().toArray());
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}
}
