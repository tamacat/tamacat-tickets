/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.mail;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;
import org.tamacat.tickets.yaml.RubySymbol;
import org.tamacat.tickets.yaml.RubyYaml;
import org.tamacat.tickets.yaml.UnsupportedYamlException;

/**
 * Who receives a notification (COMPATIBILITY.md C-10): Redmine 7.0.3's {@code notified_users},
 * {@code notified_watchers}, {@code notified_mentions} and {@code User#notify_about?}. One
 * instance per notification: the users' access is cached.
 */
final class Recipients {

	/** A principal: a user, or a group ({@code type} {@code Group} / {@code GroupBuiltin}). */
	record Person(long id, String type, String login, String firstname, String lastname, String mailNotification, String language,
			int status) {

		boolean user() {
			return "User".equals(type);
		}

		boolean active() {
			return status == UserAccount.STATUS_ACTIVE;
		}

		String name() {
			String n = ((firstname == null ? "" : firstname) + " " + (lastname == null ? "" : lastname)).strip();
			return n.isEmpty() ? (login == null ? "" : login) : n;
		}
	}

	/** The issue fields the rules need. */
	record IssueInfo(long id, long projectId, long authorId, Long assignedToId, Long priorityId) {
	}

	private static final String COLUMNS = "users.id, users.type, users.login, users.firstname, users.lastname, users.mail_notification,"
			+ " users.language, users.status";

	private final Database db;
	private final Map<Long, Optional<Person>> people = new HashMap<>();
	private final Map<Long, AccessControl> access = new HashMap<>();
	private final Map<Long, Optional<String>> mails = new HashMap<>();

	Recipients(Database db) {
		this.db = Objects.requireNonNull(db, "db");
	}

	// ---- principals -----------------------------------------------------------------------------

	private static Person person(org.tamacat.sql.Row r) throws java.sql.SQLException {
		return new Person(r.getLong("id"), r.getString("type"), r.getString("login"), r.getString("firstname"), r.getString("lastname"),
				r.getString("mail_notification"), r.getString("language"), r.getInt("status"));
	}

	Optional<Person> principal(Long id) {
		if (id == null) {
			return Optional.empty();
		}
		return people.computeIfAbsent(id, k -> db.queryOne(PreparedSql.of("select " + COLUMNS + " from users where users.id = ?", k),
				Recipients::person));
	}

	/** A group's users ({@code Group#users}), active only when asked. */
	private List<Person> groupUsers(long groupId, boolean activeOnly) {
		List<Person> l = db.queryList(PreparedSql.of("select " + COLUMNS + " from users join groups_users gu on gu.user_id = users.id"
				+ " where gu.group_id = ? and users.type = 'User' order by users.id", groupId), Recipients::person);
		l.forEach(p -> people.putIfAbsent(p.id(), Optional.of(p)));
		return activeOnly ? l.stream().filter(Person::active).toList() : l;
	}

	/** The user's default address ({@code User#mail}), or empty. */
	Optional<String> mail(long userId) {
		return mails.computeIfAbsent(userId, k -> db.queryOne(PreparedSql.of(
				"select address from email_addresses where user_id = ? and is_default = ? order by id", k, true), r -> r.getString(1))
				.filter(s -> !s.isBlank()));
	}

	/** {@code Mailer.email_addresses}: the default address and those with {@code notify}. */
	List<String> addresses(long userId) {
		return db.queryList(PreparedSql.of("select address from email_addresses where user_id = ? and (is_default = ? or notify = ?) order by id",
				userId, true, true), r -> r.getString(1));
	}

	AccessControl access(long userId) {
		return access.computeIfAbsent(userId, k -> {
			UserAccount u = new UserRepository(db).findById(k).orElse(null);
			return u == null ? AccessControl.anonymous(db) : AccessControl.forUser(db, u);
		});
	}

	/** {@code user.pref[name]} as a boolean ({@code true} or "1"); {@code def} without preferences. */
	boolean pref(long userId, String name, boolean def) {
		Optional<String> raw = db.queryOne(PreparedSql.of("select others from user_preferences where user_id = ? order by id limit 1", userId),
				r -> r.getString(1));
		if (raw.isEmpty()) {
			return def;
		}
		Object v = null;
		if (raw.get() != null && !raw.get().isBlank()) {
			try {
				if (RubyYaml.load(raw.get()) instanceof Map<?, ?> m) {
					v = m.get(RubySymbol.of(name));
				}
			} catch (UnsupportedYamlException e) {
				return false;
			}
		}
		return Boolean.TRUE.equals(v) || "1".equals(String.valueOf(v));
	}

	// ---- visibility -----------------------------------------------------------------------------

	boolean issueVisible(long issueId, long userId) {
		SqlFragment c = access(userId).issueVisibleCondition();
		return db.queryOne(c.toSql("select count(*) from issues join projects on projects.id = issues.project_id where")
				.append("and issues.id = ?", issueId), r -> r.getLong(1)).orElse(0L) > 0;
	}

	boolean allowedTo(long userId, String permission, long projectId) {
		return access(userId).allowedTo(permission, projectId);
	}

	// ---- issues ---------------------------------------------------------------------------------

	/** {@code User#is_or_belongs_to?} */
	private boolean isOrBelongsTo(Person user, Long principalId) {
		Optional<Person> p = principal(principalId);
		if (p.isEmpty()) {
			return false;
		}
		if (p.get().user()) {
			return p.get().id() == user.id();
		}
		return groupUsers(p.get().id(), false).stream().anyMatch(u -> u.id() == user.id());
	}

	/** {@code watched_by?}: the user or one of the user's groups watches the issue. */
	private boolean watchedBy(IssueInfo issue, Person user) {
		return db.queryOne(PreparedSql.of("select count(*) from watchers where watchable_type = 'Issue' and watchable_id = ? and (user_id = ?"
				+ " or user_id in (select group_id from groups_users where user_id = ?))", issue.id(), user.id(), user.id()),
				r -> r.getLong(1)).orElse(0L) > 0;
	}

	/** {@code User#notify_about?(issue)} */
	boolean notifyAbout(Person user, IssueInfo issue, Long previousAssigneeId) {
		String mn = user.mailNotification() == null ? "" : user.mailNotification();
		return switch (mn) {
		case "all" -> true;
		case "", "none" -> false;
		case "selected", "only_my_events" -> issue.authorId() == user.id() || isOrBelongsTo(user, issue.assignedToId())
				|| isOrBelongsTo(user, previousAssigneeId);
		case "only_assigned" -> isOrBelongsTo(user, issue.assignedToId()) || isOrBelongsTo(user, previousAssigneeId);
		case "only_owner" -> issue.authorId() == user.id();
		case "only_my_watches" -> watchedBy(issue, user);
		default -> false;
		};
	}

	/** {@code Project#notified_users}: members (active users) with the project selected, or notified of all. */
	List<Person> projectNotified(long projectId) {
		return db.queryList(PreparedSql.of("select " + COLUMNS + " from members join users on users.id = members.user_id"
				+ " where members.project_id = ? and users.type = 'User' and users.status = ?"
				+ " and (members.mail_notification = ? or users.mail_notification = 'all') order by members.id", projectId,
				UserAccount.STATUS_ACTIVE, true), Recipients::person);
	}

	/** {@code Project#users}: the active users who are members. */
	private List<Person> projectUsers(long projectId) {
		return db.queryList(PreparedSql.of("select " + COLUMNS + " from members join users on users.id = members.user_id"
				+ " where members.project_id = ? and users.type = 'User' and users.status = ? order by members.id", projectId,
				UserAccount.STATUS_ACTIVE), Recipients::person);
	}

	/** {@code IssuePriority#high?}: above the default priority (or the middle active one). */
	boolean highPriority(Long priorityId) {
		if (priorityId == null) {
			return false;
		}
		Optional<Integer> position = db.queryOne(PreparedSql.of("select position from enumerations where id = ?", priorityId),
				r -> r.getNullableInt(1));
		Optional<Integer> baseline = db.queryOne(PreparedSql.of("select position from enumerations where type = 'IssuePriority'"
				+ " and is_default = ? order by id", true), r -> r.getNullableInt(1)).or(() -> {
					List<Integer> active = db.queryList(PreparedSql.of("select position from enumerations where type = 'IssuePriority'"
							+ " and active = ? order by position, id", true), r -> r.getNullableInt(1));
					return active.isEmpty() ? Optional.empty() : Optional.ofNullable(active.get((active.size() - 1) / 2));
				});
		return position.isPresent() && baseline.isPresent() && position.get() != null && baseline.get() != null
				&& position.get() > baseline.get();
	}

	/** {@code Issue#notified_users} */
	List<Person> issueNotifiedUsers(IssueInfo issue, Long previousAssigneeId) {
		Map<Long, Person> base = new LinkedHashMap<>();
		for (Long id : new Long[] { issue.authorId(), issue.assignedToId(), previousAssigneeId }) {
			principal(id).ifPresent(p -> {
				if (p.user()) {
					base.putIfAbsent(p.id(), p);
				} else {
					groupUsers(p.id(), false).forEach(u -> base.putIfAbsent(u.id(), u));
				}
			});
		}
		Map<Long, Person> notified = new LinkedHashMap<>();
		base.values().stream().filter(u -> u.active() && notifyAbout(u, issue, previousAssigneeId)).forEach(u -> notified.put(u.id(), u));
		projectNotified(issue.projectId()).forEach(u -> notified.putIfAbsent(u.id(), u));
		if (highPriority(issue.priorityId())) {
			projectUsers(issue.projectId()).stream().filter(u -> pref(u.id(), "notify_about_high_priority_issues", false))
					.forEach(u -> notified.putIfAbsent(u.id(), u));
		}
		return notified.values().stream().filter(u -> issueVisible(issue.id(), u.id())).toList();
	}

	/** {@code notified_watchers} of a watchable ({@code Issue}, {@code WikiPage}, {@code Wiki}) */
	List<Person> notifiedWatchers(String watchableType, long watchableId, Predicate<Person> visible) {
		List<Person> watchers = db.queryList(PreparedSql.of("select " + COLUMNS + " from watchers join users on users.id = watchers.user_id"
				+ " where watchers.watchable_type = ? and watchers.watchable_id = ? and users.status = ? order by watchers.id", watchableType,
				watchableId, UserAccount.STATUS_ACTIVE), Recipients::person);
		Map<Long, Person> notified = new LinkedHashMap<>();
		for (Person w : watchers) {
			if (w.user()) {
				notified.putIfAbsent(w.id(), w);
			} else {
				groupUsers(w.id(), true).forEach(u -> notified.putIfAbsent(u.id(), u));
			}
		}
		return notified.values().stream().filter(u -> mail(u.id()).isPresent() && !"none".equals(u.mailNotification()))
				.filter(visible).toList();
	}

	/**
	 * {@code notified_mentions}: the active users with the logins whom {@code actor} can see
	 * ({@code User.visible}), with an address and notifications on, who can see the object.
	 */
	List<Person> mentioned(List<String> logins, long actorId, Predicate<Person> visible) {
		if (logins.isEmpty()) {
			return List.of();
		}
		Set<String> lower = new java.util.LinkedHashSet<>();
		logins.forEach(l -> lower.add(l.toLowerCase(Locale.ROOT)));
		List<Object> args = new ArrayList<>();
		args.add(UserAccount.STATUS_ACTIVE);
		args.addAll(lower);
		String marks = String.join(", ", java.util.Collections.nCopies(lower.size(), "?"));
		List<Person> found = new ArrayList<>();
		for (Person p : db.queryList(PreparedSql.of("select " + COLUMNS + " from users where users.type = 'User' and users.status = ?"
				+ " and lower(users.login) in (" + marks + ") order by users.id", args.toArray()), Recipients::person)) {
			if (userVisibleTo(p.id(), actorId)) {
				found.add(p);
			}
		}
		return found.stream().filter(u -> mail(u.id()).isPresent() && !"none".equals(u.mailNotification())).filter(visible).toList();
	}

	/** {@code User.visible(actor)}: all active users, or the actor and the members of the projects the actor can see. */
	private boolean userVisibleTo(long userId, long actorId) {
		AccessControl a = access(actorId);
		if (a.admin() || userId == actorId) {
			return true;
		}
		boolean all;
		if (!a.memberProjectIds().isEmpty()) {
			all = db.queryOne(PreparedSql.of("select count(*) from members m join projects p on p.id = m.project_id join member_roles mr"
					+ " on mr.member_id = m.id join roles r on r.id = mr.role_id where m.user_id = ? and p.status <> ? and r.users_visibility = 'all'",
					actorId, AccessControl.PROJECT_ARCHIVED), r -> r.getLong(1)).orElse(0L) > 0;
		} else {
			all = db.queryOne(PreparedSql.of("select users_visibility from roles where builtin = ?", 1), r -> r.getString(1))
					.map("all"::equals).orElse(false);
		}
		if (all) {
			return true;
		}
		return db.queryOne(a.projectCondition("view_project").toSql(
				"select count(*) from members m join projects on projects.id = m.project_id where").append("and m.user_id = ?", userId),
				r -> r.getLong(1)).orElse(0L) > 0;
	}
}
