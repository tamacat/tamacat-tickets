/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.admin;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.project.Memberships;

/**
 * Groups (T-301, Redmine's {@code GroupsController} and {@code Group}): name (required, unique
 * ignoring case, 255), two-factor authentication required, users. A user added to a group gets
 * the group's project roles (inherited); a user removed loses them. The built-in groups
 * (Anonymous, Non member) are listed but not edited.
 */
public final class GroupAdmin {

	/** A group with its users. */
	public record Group(long id, String name, String type, boolean twofaRequired, List<Long> userIds) {

		public boolean builtin() {
			return !"Group".equals(type);
		}
	}

	private final Database db;
	private final Clock clock;

	public GroupAdmin(Database db, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	private Instant now() {
		return clock.instant().truncatedTo(ChronoUnit.SECONDS);
	}

	/** Group.sorted: by type, then name. */
	public List<Group> list() {
		return db.queryList(PreparedSql.of("select id, lastname, type, twofa_required from users where type in ('Group', 'GroupAnonymous',"
				+ " 'GroupNonMember') order by type, lastname"), r -> map(db, r));
	}

	public Group find(long id) {
		return find(db, id).orElseThrow(() -> new NotFoundException("group " + id));
	}

	private static Optional<Group> find(SqlOperations q, long id) {
		return q.queryOne(PreparedSql.of("select id, lastname, type, twofa_required from users where id = ? and type in ('Group',"
				+ " 'GroupAnonymous', 'GroupNonMember')", id), r -> map(q, r));
	}

	private static Group map(SqlOperations q, org.tamacat.sql.Row r) throws java.sql.SQLException {
		long id = r.getLong(1);
		return new Group(id, r.getString(2), r.getString(3), r.getBoolean(4), q.queryList(PreparedSql.of("select user_id from groups_users"
				+ " where group_id = ? order by user_id", id), x -> x.getLong(1)));
	}

	private Group editable(long id) {
		Group g = find(id);
		if (g.builtin()) {
			throw new NotFoundException("group " + id); // safe_attributes refuse a builtin group
		}
		return g;
	}

	/** {@code POST /groups}: name, twofa_required, user_ids. */
	public long create(Map<String, ?> params) {
		Attrs p = new Attrs(params);
		return db.inTransaction(tx -> {
			String name = p.has("name") ? p.string("name") : "";
			Boolean twofa = p.has("twofa_required") ? Attrs.asBool(p.raw("twofa_required")) : Boolean.FALSE;
			List<Long> users = p.has("user_ids") ? users(tx, p.ids("user_ids")) : List.of();
			validate(tx, name, null);
			Instant now = now();
			long id = tx.insertAndGetKey(PreparedSql.of("insert into users (login, hashed_password, firstname, lastname, admin, status, language,"
					+ " created_on, updated_on, type, mail_notification, must_change_passwd, twofa_required) values ('', '', '', ?, 0, 1, '', ?, ?,"
					+ " 'Group', '', 0, ?)", name, now, now, Boolean.TRUE.equals(twofa)));
			for (Long u : users) {
				tx.update(PreparedSql.of("insert into groups_users (group_id, user_id) values (?, ?)", id, u));
			}
			return id;
		});
	}

	/** {@code PUT /groups/{id}}: the users are changed at once (with their memberships), even when the name is invalid. */
	public void update(long id, Map<String, ?> params) {
		Group g = find(id);
		if (g.builtin()) {
			return; // no safe attribute for a builtin group: nothing changes
		}
		Attrs p = new Attrs(params);
		if (p.has("user_ids")) {
			db.inTransaction(tx -> {
				setUsers(tx, id, users(tx, p.ids("user_ids")));
				return null;
			});
		}
		db.inTransaction(tx -> {
			String name = p.has("name") ? p.string("name") : g.name();
			Boolean twofa = p.has("twofa_required") ? Attrs.asBool(p.raw("twofa_required")) : g.twofaRequired();
			validate(tx, name, id);
			boolean t = Boolean.TRUE.equals(twofa);
			if (!Objects.equals(name, g.name()) || t != g.twofaRequired()) {
				tx.update(PreparedSql.of("update users set lastname = ?, twofa_required = ?, updated_on = ? where id = ?", name, t, now(), id));
			}
			return null;
		});
	}

	private static void validate(SqlOperations tx, String name, Long id) {
		Checks c = new Checks();
		c.presence("lastname", name).maxLength("lastname", name, 255);
		if (name != null && tx.queryOne(PreparedSql.of("select count(*) from users where type in ('Group', 'GroupAnonymous', 'GroupNonMember')"
				+ " and lower(lastname) = lower(?)" + (id == null ? "" : " and id <> " + id.longValue()), name), r -> r.getLong(1)).orElse(0L) > 0) {
			c.add("lastname", "error.taken");
		}
		c.throwIfAny();
	}

	/** The users (User and AnonymousUser rows) of the ids; an unknown id is not found. */
	private static List<Long> users(SqlOperations tx, List<Long> ids) {
		List<Long> out = new ArrayList<>();
		for (Long i : ids) {
			if (tx.queryOne(PreparedSql.of("select id from users where id = ? and type in ('User', 'AnonymousUser')", i), r -> r.getLong(1))
					.isEmpty()) {
				throw new NotFoundException("user " + i);
			}
			out.add(i);
		}
		return out;
	}

	private void setUsers(SqlOperations tx, long groupId, List<Long> userIds) {
		List<Long> current = tx.queryList(PreparedSql.of("select user_id from groups_users where group_id = ?", groupId), r -> r.getLong(1));
		for (Long u : current) {
			if (!userIds.contains(u)) {
				tx.update(PreparedSql.of("delete from groups_users where group_id = ? and user_id = ?", groupId, u));
				userRemoved(tx, groupId, u);
			}
		}
		for (Long u : userIds) {
			if (!current.contains(u)) {
				tx.update(PreparedSql.of("insert into groups_users (group_id, user_id) values (?, ?)", groupId, u));
				userAdded(tx, groupId, u, now());
			}
		}
	}

	/** {@code POST /groups/{id}/users}: the users not yet in the group are added. */
	public List<Long> addUsers(long groupId, List<String> userIds) {
		editable(groupId);
		return db.inTransaction(tx -> {
			List<Long> added = new ArrayList<>();
			for (Long u : new Attrs(Map.of("ids", userIds)).ids("ids")) {
				boolean user = tx.queryOne(PreparedSql.of("select id from users where id = ? and type in ('User', 'AnonymousUser')", u),
						r -> r.getLong(1)).isPresent();
				boolean in = tx.queryOne(PreparedSql.of("select user_id from groups_users where group_id = ? and user_id = ?", groupId, u),
						r -> r.getLong(1)).isPresent();
				if (user && !in) {
					tx.update(PreparedSql.of("insert into groups_users (group_id, user_id) values (?, ?)", groupId, u));
					userAdded(tx, groupId, u, now());
					added.add(u);
				}
			}
			return added;
		});
	}

	/** {@code DELETE /groups/{id}/users}: the users of the group are removed (not found when none is in it). */
	public void removeUsers(long groupId, List<String> userIds) {
		editable(groupId);
		db.inTransaction(tx -> {
			List<Long> in = new ArrayList<>();
			for (Long u : new Attrs(Map.of("ids", userIds)).ids("ids")) {
				if (tx.queryOne(PreparedSql.of("select user_id from groups_users where group_id = ? and user_id = ?", groupId, u), r -> r.getLong(1))
						.isPresent()) {
					in.add(u);
				}
			}
			if (in.isEmpty()) {
				throw new NotFoundException("users of group " + groupId);
			}
			for (Long u : in) {
				tx.update(PreparedSql.of("delete from groups_users where group_id = ? and user_id = ?", groupId, u));
				userRemoved(tx, groupId, u);
			}
			return null;
		});
	}

	/** Group#user_added: the user inherits the roles of the group's memberships. */
	static void userAdded(SqlOperations tx, long groupId, long userId, Instant now) {
		for (long[] m : tx.queryList(PreparedSql.of("select id, project_id from members where user_id = ? and project_id is not null order by id",
				groupId), r -> new long[] { r.getLong(1), r.getLong(2) })) {
			List<long[]> roles = tx.queryList(PreparedSql.of("select id, role_id from member_roles where member_id = ? order by id", m[0]),
					r -> new long[] { r.getLong(1), r.getLong(2) });
			for (long[] role : roles) {
				Memberships.addInheritedRole(tx, m[1], userId, role[1], role[0], now);
			}
		}
	}

	/** Group#user_removed: the user's roles inherited from the group's memberships go (and members left without roles). */
	static void userRemoved(SqlOperations tx, long groupId, long userId) {
		for (long id : tx.queryList(PreparedSql.of("select mr.id from member_roles mr join members m on m.id = mr.member_id where m.user_id = ?"
				+ " and mr.inherited_from in (select x.id from member_roles x join members gm on gm.id = x.member_id where gm.user_id = ?)"
				+ " order by mr.id", userId, groupId), r -> r.getLong(1))) {
			Memberships.destroyMemberRole(tx, id, true);
		}
	}

	/** {@code DELETE /groups/{id}}: issues assigned to it are unassigned, its watchers and memberships go. */
	public void delete(long id) {
		editable(id);
		db.inTransaction(tx -> {
			tx.update(PreparedSql.of("update issues set assigned_to_id = NULL where assigned_to_id = ?", id));
			tx.update(PreparedSql.of("delete from watchers where user_id = ?", id));
			tx.update(PreparedSql.of("update projects set default_assigned_to_id = NULL where default_assigned_to_id = ?", id));
			UserAdmin.destroyPrincipal(tx, id);
			tx.update(PreparedSql.of("delete from groups_users where group_id = ?", id));
			tx.update(PreparedSql.of("delete from users where id = ?", id));
			return null;
		});
	}
}
