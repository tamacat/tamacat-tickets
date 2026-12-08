/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.project;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.SqlOperations;

/**
 * Memberships with Redmine's {@code Member} and {@code MemberRole} callbacks: roles given to a
 * group are inherited by its users, roles of a project by its subprojects that inherit members,
 * and removing a role removes what was inherited from it (and the member without roles).
 */
public final class Memberships {

	private Memberships() {
	}

	/** A row of {@code members}. */
	public record MemberRow(long id, long projectId, long userId) {
	}

	public static Optional<MemberRow> member(SqlOperations q, long memberId) {
		return q.queryOne(PreparedSql.of("select id, project_id, user_id from members where id = ?", memberId),
				r -> new MemberRow(r.getLong(1), r.getLong(2), r.getLong(3)));
	}

	public static long insertMember(SqlOperations tx, long projectId, long userId, Instant now) {
		return tx.insertAndGetKey(PreparedSql.of("insert into members (user_id, project_id, created_on, mail_notification) values (?, ?, ?, ?)",
				userId, projectId, now, false));
	}

	/** Creates a member role and runs its {@code after_create} callbacks. */
	public static void createMemberRole(SqlOperations tx, long memberId, long roleId, Long inheritedFrom, Instant now) {
		long id = tx.insertAndGetKey(PreparedSql.of("insert into member_roles (member_id, role_id, inherited_from) values (?, ?, ?)", memberId,
				roleId, inheritedFrom == null ? BindValue.ofNull(java.sql.Types.INTEGER) : inheritedFrom));
		MemberRow m = member(tx, memberId).orElseThrow();
		// add_role_to_group_users
		String type = tx.queryOne(PreparedSql.of("select type from users where id = ?", m.userId()), r -> r.getString(1)).orElse("");
		if (inheritedFrom == null && Set.of("Group", "GroupNonMember", "GroupAnonymous").contains(type)) {
			for (long userId : tx.queryList(PreparedSql.of("select user_id from groups_users where group_id = ? order by user_id", m.userId()),
					r -> r.getLong(1))) {
				addInheritedRole(tx, m.projectId(), userId, roleId, id, now);
			}
		}
		// add_role_to_subprojects
		int[] lr = tx.queryOne(PreparedSql.of("select lft, rgt from projects where id = ?", m.projectId()), r -> new int[] { r.getInt(1),
				r.getInt(2) }).orElseThrow();
		if (lr[1] - lr[0] > 1) {
			for (long child : tx.queryList(PreparedSql.of("select id from projects where parent_id = ? and inherit_members = ? order by lft",
					m.projectId(), true), r -> r.getLong(1))) {
				addInheritedRole(tx, child, m.userId(), roleId, id, now);
			}
		}
	}

	/** {@code Member.find_or_initialize_by(project, user).member_roles << MemberRole.new(role, inherited_from)}; save!. */
	public static void addInheritedRole(SqlOperations tx, long projectId, long userId, long roleId, long inheritedFrom, Instant now) {
		Long memberId = tx.queryOne(PreparedSql.of("select id from members where project_id = ? and user_id = ?", projectId, userId),
				r -> r.getLong(1)).orElse(null);
		if (memberId == null) {
			memberId = insertMember(tx, projectId, userId, now);
		}
		createMemberRole(tx, memberId, roleId, inheritedFrom, now);
	}

	/** Destroys a member role ({@code after_destroy}: the member when it has no role left, the roles inherited from it). */
	public static void destroyMemberRole(SqlOperations tx, long memberRoleId, boolean memberRemoval) {
		Long memberId = tx.queryOne(PreparedSql.of("select member_id from member_roles where id = ?", memberRoleId), r -> r.getLong(1))
				.orElse(null);
		if (memberId == null) {
			return;
		}
		tx.update(PreparedSql.of("delete from member_roles where id = ?", memberRoleId));
		if (memberRemoval && tx.queryOne(PreparedSql.of("select count(*) from member_roles where member_id = ?", memberId), r -> r.getLong(1))
				.orElse(0L) == 0) {
			destroyMember(tx, memberId);
		}
		for (long id : tx.queryList(PreparedSql.of("select id from member_roles where inherited_from = ? order by id", memberRoleId),
				r -> r.getLong(1))) {
			destroyMemberRole(tx, id, true);
		}
	}

	/** {@code Member#destroy}: its roles (keeping the member), the category and default assignments, the member. */
	public static void destroyMember(SqlOperations tx, long memberId) {
		MemberRow m = member(tx, memberId).orElse(null);
		if (m == null) {
			return;
		}
		for (long id : tx.queryList(PreparedSql.of("select id from member_roles where member_id = ? order by id", memberId), r -> r.getLong(1))) {
			destroyMemberRole(tx, id, false);
		}
		tx.update(PreparedSql.of("update issue_categories set assigned_to_id = NULL where project_id = ? and assigned_to_id = ?", m.projectId(),
				m.userId()));
		tx.update(PreparedSql.of("update projects set default_assigned_to_id = NULL where id = ? and default_assigned_to_id = ?", m.projectId(),
				m.userId()));
		tx.update(PreparedSql.of("delete from members where id = ?", memberId));
	}
}
