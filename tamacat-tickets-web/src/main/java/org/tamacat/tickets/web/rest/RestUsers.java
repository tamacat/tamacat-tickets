/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;

import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.user.AccountService;

/**
 * {@code GET /users/current.json} and {@code /users/:id.json} ({@code UsersController#show},
 * {@code users/show.api.rsb}): another user only when visible ({@code Principal.visible}).
 */
final class RestUsers {

	private RestUsers() {
	}

	private record U(long id, String type, String login, boolean admin, String firstname, String lastname, int status,
			Instant createdOn, Instant updatedOn, Instant lastLoginOn, Instant passwdChangedOn, String twofaScheme, Long authSourceId) {
	}

	static void show(Rest r, String key) throws IOException {
		long id = key == null ? r.user.id() : RestIssues.id(key);
		U u = r.db().queryOne(PreparedSql.of("select id, type, login, admin, firstname, lastname, status, created_on, updated_on,"
				+ " last_login_on, passwd_changed_on, twofa_scheme, auth_source_id from users where id = ? and type in (?, ?)", id, "User",
				"AnonymousUser"), x -> new U(x.getLong("id"), x.getString("type"), x.getString("login"), x.getBoolean("admin"),
						x.getString("firstname"), x.getString("lastname"), x.getInt("status"), x.getInstant("created_on"),
						x.getInstant("updated_on"), x.getInstant("last_login_on"), x.getInstant("passwd_changed_on"),
						x.getString("twofa_scheme"), x.getNullableLong("auth_source_id"))).orElseThrow(RestStatus::notFound);
		if (!visible(r, u)) {
			throw RestStatus.notFound();
		}
		boolean admin = r.access.admin();
		boolean self = u.id() == r.user.id();
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", u.id()).add("login", u.login());
		if (admin || self) {
			o.add("admin", u.admin());
		}
		o.add("firstname", u.firstname()).add("lastname", u.lastname());
		String mail = r.db().queryOne(PreparedSql.of("select address from email_addresses where user_id = ? and is_default = ?", u.id(),
				true), x -> x.getString(1)).orElse(null);
		if (admin || !hideMail(r, u.id())) {
			Rest.text(o, "mail", mail);
		}
		Rest.time(o, "created_on", u.createdOn());
		Rest.time(o, "updated_on", u.updatedOn());
		Rest.time(o, "last_login_on", u.lastLoginOn());
		Rest.time(o, "passwd_changed_on", u.passwdChangedOn());
		if (admin || self) {
			Rest.text(o, "twofa_scheme", u.twofaScheme());
		}
		if (admin || self) {
			// User#api_key creates the key of a user who has none
			o.add("api_key", new AccountService(r.db(), r.app.settings(), r.app.clock()).apiKey(u.id()));
		}
		if (admin) {
			o.add("status", u.status());
		}
		List<CustomField> fields = new MasterRepository(r.db()).customFields("UserCustomField");
		r.customFields(o, "Principal", u.id(), fields, cf -> cf.visible() || admin);
		if (admin && r.include("auth_source") && u.authSourceId() != null) {
			r.db().queryOne(PreparedSql.of("select id, name from auth_sources where id = ?", u.authSourceId()),
					x -> Rest.idName(x.getLong(1), x.getString(2))).ifPresent(a -> o.add("auth_source", a));
		}
		if (admin && r.include("groups")) {
			JsonArrayBuilder groups = Json.createArrayBuilder();
			r.db().queryList(PreparedSql.of("select g.id, g.lastname from groups_users gu join users g on g.id = gu.group_id"
					+ " where gu.user_id = ? order by g.id", u.id()), x -> groups.add(Rest.idName(x.getLong(1), x.getString(2))));
			o.add("groups", groups);
		}
		if (r.include("memberships")) {
			o.add("memberships", memberships(r, u.id()));
		}
		r.ok(Json.createObjectBuilder().add("user", o).build());
	}

	/**
	 * {@code @user.memberships.visible}: in projects not archived where the current user may view
	 * the members. Redmine does not sort them (the database's plan decides: by project id here).
	 */
	private static JsonArrayBuilder memberships(Rest r, long userId) {
		SqlFragment allowed = r.access.projectCondition("view_members");
		List<Object> args = new ArrayList<>(List.of(userId, 9));
		args.addAll(allowed.args());
		record M(long id, long projectId, String projectName) {
		}
		List<M> members = r.db().queryList(PreparedSql.of("select m.id, projects.id project_id, projects.name from members m"
				+ " join projects on projects.id = m.project_id where m.user_id = ? and projects.status <> ? and " + allowed.sql()
				+ " order by projects.id, m.id", args.toArray()), x -> new M(x.getLong("id"), x.getLong("project_id"), x.getString("name")));
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (M m : members) {
			a.add(Json.createObjectBuilder().add("id", m.id()).add("project", Rest.idName(m.projectId(), m.projectName()))
					.add("roles", memberRoles(r, m.id())));
		}
		return a;
	}

	/** The roles of a membership ({@code member_roles}), {@code inherited: true} when from a group or parent project. */
	static JsonArrayBuilder memberRoles(Rest r, long memberId) {
		JsonArrayBuilder roles = Json.createArrayBuilder();
		r.db().queryList(PreparedSql.of("select x.id, x.name, mr.inherited_from from member_roles mr join roles x on x.id = mr.role_id"
				+ " where mr.member_id = ? order by mr.id", memberId), x -> {
					JsonObjectBuilder role = Rest.idName(x.getLong(1), x.getString(2));
					if (x.getNullableLong("inherited_from") != null) {
						role.add("inherited", true);
					}
					return roles.add(role);
				});
		return roles;
	}

	/** {@code hide_mail} of the preferences, or {@code default_users_hide_mail} for a user who has none. */
	private static boolean hideMail(Rest r, long userId) {
		return r.db().queryOne(PreparedSql.of("select hide_mail from user_preferences where user_id = ? order by id limit 1", userId),
				x -> x.getBoolean(1)).orElseGet(() -> r.app.settings().getInt("default_users_hide_mail", 1) == 1);
	}

	/**
	 * {@code Principal.visible}: all for an administrator; all active ones when a role of the user
	 * has {@code users_visibility = all}; else the user and the members of the visible projects.
	 */
	private static boolean visible(Rest r, U u) {
		if (r.access.admin()) {
			return true;
		}
		if (u.status() != 1) {
			return false;
		}
		if (u.id() == r.user.id()) {
			return true;
		}
		boolean member = r.db().queryOne(PreparedSql.of("select count(*) from members where user_id = ?", r.user.id()),
				x -> x.getLong(1)).orElse(0L) > 0;
		boolean all;
		if (member) {
			all = r.db().queryOne(PreparedSql.of("select count(*) from members m join member_roles mr on mr.member_id = m.id"
					+ " join roles x on x.id = mr.role_id where m.user_id = ? and x.users_visibility = ?", r.user.id(), "all"),
					x -> x.getLong(1)).orElse(0L) > 0;
		} else {
			all = r.db().queryOne(PreparedSql.of("select users_visibility from roles where builtin = ?", 1), x -> x.getString(1))
					.map("all"::equals).orElse(false);
		}
		if (all) {
			return true;
		}
		SqlFragment visibleProjects = r.access.projectCondition("view_project");
		List<Object> args = new ArrayList<>(List.of(u.id()));
		args.addAll(visibleProjects.args());
		return r.db().queryOne(PreparedSql.of("select count(*) from members m join projects on projects.id = m.project_id"
				+ " where m.user_id = ? and " + visibleProjects.sql(), args.toArray()), x -> x.getLong(1)).orElse(0L) > 0;
	}
}
