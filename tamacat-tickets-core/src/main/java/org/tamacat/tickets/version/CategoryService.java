/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.version;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.IssueCategory;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;

/**
 * Issue categories as Redmine 7.0.3's {@code IssueCategoriesController} and the
 * {@code IssueCategory} model (T-204): {@code manage_categories} in the project, the name
 * (required, unique in the project, 60 characters) and the assignee; deleting a category used by
 * issues asks whether to clear it from them or to give them another category of the project.
 */
public final class CategoryService {

	public record Category(long id, long projectId, String name, Long assignedToId, String assignedToName, int issueCount) {
	}

	public record Option(long id, String name) {
	}

	private final Database db;
	private final SettingsRepository settings;

	public CategoryService(Database db, SettingsRepository settings) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
	}

	private static AccessControl access(Database db, UserAccount user) {
		return user == null ? AccessControl.anonymous(db) : AccessControl.forUser(db, user);
	}

	private static void authorize(AccessControl access, long projectId) {
		if (!access.allowedTo("manage_categories", projectId)) {
			throw new ForbiddenException();
		}
	}

	/** {@code project.issue_categories} with the assignee and the number of issues. */
	public List<Category> list(long projectId) {
		return new MasterRepository(db).categories(projectId).stream().map(this::withDetails).toList();
	}

	private Category withDetails(IssueCategory c) {
		UserNames names = UserNames.of(db);
		String name = c.assignedToId() == null ? null
				: db.queryOne(PreparedSql.of("select type, firstname, lastname, login from users where id = ?", c.assignedToId()),
						r -> names.principal(r.getString(1), r.getString(2), r.getString(3), r.getString(4))).orElse(null);
		int count = db.queryOne(PreparedSql.of("select count(*) from issues where category_id = ?", c.id()), r -> r.getInt(1)).orElse(0);
		return new Category(c.id(), c.projectId(), c.name(), c.assignedToId(), name, count);
	}

	/** A category, or 404; {@code manage_categories} in its project, or 403. */
	public Category find(long id, UserAccount user) {
		Category c = db.queryOne(PreparedSql.of("select id, project_id, name, assigned_to_id from issue_categories where id = ?", id),
				r -> new IssueCategory(r.getLong(1), r.getLong(2), r.getString(3), r.getNullableLong(4))).map(this::withDetails)
				.orElseThrow(() -> new NotFoundException("category " + id));
		authorize(access(db, user), c.projectId());
		return c;
	}

	/**
	 * {@code project.assignable_users}: active users (and groups when {@code issue_group_assignment}
	 * is on) with an assignable role in the project, as {@code principals_options_for_select} sorts them.
	 */
	public List<Option> assignable(long projectId) {
		UserNames names = UserNames.of(db);
		boolean groups = settings.getInt("issue_group_assignment", 0) == 1;
		Set<Long> groupIds = new HashSet<>();
		return db.queryList(PreparedSql.of("select distinct u.id, u.type, u.firstname, u.lastname, u.login from users u"
				+ " join members m on m.user_id = u.id join member_roles mr on mr.member_id = m.id join roles r on r.id = mr.role_id"
				+ " where u.status = ? and m.project_id = ? and r.assignable = ? and u.type in (?, ?)",
				1, projectId, true, "User", groups ? "Group" : "User"), r -> {
					if ("Group".equals(r.getString(2))) {
						groupIds.add(r.getLong(1));
					}
					return new Option(r.getLong(1), names.principal(r.getString(2), r.getString(3), r.getString(4), r.getString(5)));
				}).stream().sorted(UserNames.byName((Option o) -> groupIds.contains(o.id()), Option::name).thenComparingLong(Option::id)).toList();
	}

	private static Long assignee(Object v) {
		String s = v == null ? "" : String.valueOf(v).strip();
		if (s.isEmpty()) {
			return null;
		}
		// Rails casts the foreign key with to_i
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\A[+-]?\\d+").matcher(s);
		return m.find() ? Long.parseLong(m.group().replace("+", "")) : 0L;
	}

	private void validate(long projectId, Long id, String name) {
		ValidationException.Collector c = new ValidationException.Collector();
		if (name == null || name.isBlank()) {
			c.add("name", "error.blank");
		} else if (db.queryList(PreparedSql.of("select id, name from issue_categories where project_id = ? and lower(name) = lower(?)",
				projectId, name), r -> new Object[] { r.getLong(1), r.getString(2) }).stream()
				.anyMatch(o -> name.equals(o[1]) && !Objects.equals(o[0], id))) {
			c.add("name", "error.taken");
		}
		if (name != null && name.codePointCount(0, name.length()) > 60) {
			c.add("name", "error.tooLong");
		}
		c.throwIfAny();
	}

	private static Object num(Long v) {
		return v == null ? BindValue.ofNull(java.sql.Types.INTEGER) : v;
	}

	/** {@code POST /projects/x/issue_categories} {@code issue_category[name, assigned_to_id]}. */
	public long create(long projectId, UserAccount user, Map<String, Object> params) {
		authorize(access(db, user), projectId);
		String name = params.get("name") == null ? "" : String.valueOf(params.get("name"));
		Long assignedTo = params.containsKey("assigned_to_id") ? assignee(params.get("assigned_to_id")) : null;
		validate(projectId, null, name);
		return db.inTransaction(tx -> tx.insertAndGetKey(PreparedSql.of("insert into issue_categories (project_id, name, assigned_to_id)"
				+ " values (?, ?, ?)", projectId, name, num(assignedTo))));
	}

	/** {@code PATCH /issue_categories/x}. */
	public void update(long id, UserAccount user, Map<String, Object> params) {
		Category c = find(id, user);
		String name = params.containsKey("name") ? (params.get("name") == null ? null : String.valueOf(params.get("name"))) : c.name();
		Long assignedTo = params.containsKey("assigned_to_id") ? assignee(params.get("assigned_to_id")) : c.assignedToId();
		validate(c.projectId(), id, name);
		if (!Objects.equals(name, c.name()) || !Objects.equals(assignedTo, c.assignedToId())) {
			db.inTransaction(tx -> tx.update(PreparedSql.of("update issue_categories set name = ?, assigned_to_id = ? where id = ?", name,
					num(assignedTo), id)));
		}
	}

	/**
	 * {@code DELETE /issue_categories/x}: a category used by issues needs {@code todo}
	 * ({@code nullify}, or {@code reassign} with {@code reassignToId}: a category of the same
	 * project), else {@code error.category.inUse} (409; Redmine shows the question).
	 */
	public void destroy(long id, UserAccount user, String todo, Long reassignToId) {
		Category c = find(id, user);
		if (c.issueCount() > 0 && (todo == null || todo.isBlank())) {
			throw new ConflictException("error.category.inUse");
		}
		Long target = null;
		if (reassignToId != null && ("reassign".equals(todo) || todo == null || todo.isBlank())) {
			target = db.queryOne(PreparedSql.of("select id from issue_categories where id = ? and project_id = ?", reassignToId,
					c.projectId()), r -> r.getLong(1)).orElse(null);
		}
		Long to = target;
		db.inTransaction(tx -> {
			// update_all and dependent: :nullify also increment the lock version (Rails optimistic locking)
			if (to != null && to != id) {
				tx.update(PreparedSql.of("update issues set category_id = ?, lock_version = lock_version + 1 where category_id = ?", to, id));
			}
			tx.update(PreparedSql.of("update issues set category_id = null, lock_version = lock_version + 1 where category_id = ?", id));
			tx.update(PreparedSql.of("delete from issue_categories where id = ?", id));
			return null;
		});
	}
}
