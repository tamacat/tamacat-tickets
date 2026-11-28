/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.edit;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * Watchers of an issue (T-110), as Redmine's {@code WatchersController}: watching and unwatching
 * oneself (signed in, the issue visible), adding others ({@code add_issue_watchers}: active,
 * visible users and groups who can see the issue) and removing them
 * ({@code delete_issue_watchers}). A watcher that would be a duplicate or is not valid is skipped
 * as Redmine's {@code Watcher.create} does.
 */
public final class WatcherService {

	private final Database db;

	public WatcherService(Database db) {
		this.db = Objects.requireNonNull(db, "db");
	}

	/** {@code POST /watchers/watch}: the user watches the issue. */
	public void watch(long issueId, UserAccount user) {
		AccessControl access = AccessControl.forUser(db, user);
		long projectId = visibleIssue(issueId, access);
		Objects.requireNonNull(projectId);
		create(issueId, user.id());
	}

	/** {@code DELETE /watchers/watch}: the user stops watching. */
	public void unwatch(long issueId, UserAccount user) {
		AccessControl access = AccessControl.forUser(db, user);
		visibleIssue(issueId, access);
		db.update(PreparedSql.of("delete from watchers where watchable_type = ? and watchable_id = ? and user_id = ?", "Issue", issueId,
				user.id()));
	}

	/** {@code POST /watchers}: adds users and groups (Principal.assignable_watchers among the ids). */
	public void add(long issueId, UserAccount user, List<Long> principalIds) {
		AccessControl access = AccessControl.forUser(db, user);
		long projectId = visibleIssue(issueId, access);
		if (!access.allowedTo("add_issue_watchers", projectId)) {
			throw new ForbiddenException();
		}
		for (long id : principalIds.stream().distinct().sorted().toList()) {
			Optional<String> type = db.queryOne(PreparedSql.of("select type from users where id = ? and status = 1 and type in ('User', 'Group')",
					id), r -> r.getString(1));
			if (type.isEmpty() || !principalVisible(access, user, id)) {
				continue;
			}
			if (type.get().equals("User")) {
				// valid_watcher?: the user can see the issue
				UserAccount w = new UserRepository(db).findById(id).orElse(null);
				if (w == null || !issueVisibleTo(AccessControl.forUser(db, w), issueId)) {
					continue;
				}
			}
			create(issueId, id);
		}
	}

	/** {@code DELETE /watchers}: removes a user or group. */
	public void remove(long issueId, UserAccount user, long principalId) {
		AccessControl access = AccessControl.forUser(db, user);
		long projectId = visibleIssue(issueId, access);
		if (!access.allowedTo("delete_issue_watchers", projectId)) {
			throw new ForbiddenException();
		}
		if (db.queryOne(PreparedSql.of("select id from users where id = ?", principalId), r -> r.getLong(1)).isEmpty()) {
			throw new NotFoundException("principal " + principalId);
		}
		db.update(PreparedSql.of("delete from watchers where watchable_type = ? and watchable_id = ? and user_id = ?", "Issue", issueId,
				principalId));
	}

	/** Watcher.create with its validation: an active user or a group, not watching yet. */
	private void create(long issueId, long principalId) {
		Optional<Object[]> p = db.queryOne(PreparedSql.of("select type, status from users where id = ?", principalId),
				r -> new Object[] { r.getString(1), r.getInt(2) });
		if (p.isEmpty()) {
			return;
		}
		String type = (String) p.get()[0];
		int status = (Integer) p.get()[1];
		boolean valid = ("User".equals(type) && status == 1) || "Group".equals(type);
		boolean exists = db.queryOne(PreparedSql.of("select count(*) from watchers where watchable_type = ? and watchable_id = ?"
				+ " and user_id = ?", "Issue", issueId, principalId), r -> r.getLong(1)).orElse(0L) > 0;
		if (valid && !exists) {
			db.insertAndGetKey(PreparedSql.of("insert into watchers (watchable_type, watchable_id, user_id) values (?, ?, ?)", "Issue", issueId,
					principalId));
		}
	}

	/** The project of an issue the user sees: 404 when missing, 403 when not visible. */
	private long visibleIssue(long issueId, AccessControl access) {
		Long projectId = db.queryOne(PreparedSql.of("select project_id from issues where id = ?", issueId), r -> r.getLong(1))
				.orElseThrow(() -> new NotFoundException("issue " + issueId));
		if (!issueVisibleTo(access, issueId)) {
			throw new ForbiddenException();
		}
		return projectId;
	}

	private boolean issueVisibleTo(AccessControl access, long issueId) {
		return db.queryOne(SqlFragment.join("AND", List.of(access.issueVisibleCondition(), SqlFragment.of("issues.id = ?", issueId)))
				.toSql("select issues.id from issues join projects on projects.id = issues.project_id where"), r -> r.getLong(1)).isPresent();
	}

	/** Principal.visible: everyone for an administrator or a role with users_visibility "all"; else members of visible projects. */
	private boolean principalVisible(AccessControl access, UserAccount user, long principalId) {
		if (access.admin() || principalId == user.id()) {
			return true;
		}
		boolean all;
		if (!access.memberProjectIds().isEmpty()) {
			all = db.queryOne(PreparedSql.of("select count(*) from members m join member_roles mr on mr.member_id = m.id join roles r"
					+ " on r.id = mr.role_id where m.user_id = ? and r.users_visibility = 'all'", user.id()), r -> r.getLong(1)).orElse(0L) > 0;
		} else {
			all = db.queryOne(PreparedSql.of("select users_visibility from roles where builtin = 1"), r -> r.getString(1)).map("all"::equals)
					.orElse(false);
		}
		if (all) {
			return true;
		}
		List<Object> args = new ArrayList<>();
		SqlFragment visible = access.projectCondition("view_project");
		args.addAll(visible.args());
		return db.queryOne(visible.toSql("select count(*) from members m join projects on projects.id = m.project_id where")
				.append("and m.user_id = ?", principalId), r -> r.getLong(1)).orElse(0L) > 0;
	}
}
