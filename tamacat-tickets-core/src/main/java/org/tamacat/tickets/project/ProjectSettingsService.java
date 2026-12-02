/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.project;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.PermissionCatalog;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;

/**
 * The project settings of Redmine 7.0.3 (T-208, DESIGN.md 5.15): the project's information
 * ({@code ProjectsController#update}: name, description, homepage, public, parent, member
 * inheritance, custom fields, modules), the issue tracking tab (trackers, issue custom fields,
 * default version, assignee and query) and the members ({@code MembersController}), with the
 * nested set of projects and the inherited memberships ({@code MemberRole} callbacks: the roles
 * of a group go to its users, the roles of a project to its subprojects that inherit members).
 */
public final class ProjectSettingsService {

	public record Option(long id, String name) {
	}

	/** A project the project may move under; {@code id} null: no parent (a root project). */
	public record ParentOption(Long id, String name, int depth) {
	}

	public record IssueCustomFieldOption(long id, String name, boolean forAll) {
	}

	public record FieldView(long id, String name, String format, boolean required, List<String> possibleValues, String value) {
	}

	/**
	 * A role of a member. {@code inheritedFrom}: the projects or groups the role comes from
	 * ({@code role_inheritance}); {@code editable}: {@code role_editable?}.
	 */
	public record MemberRoleView(long roleId, String name, boolean inherited, List<String> inheritedFrom, boolean editable) {
	}

	/** A membership; {@code type}: User, Group, GroupNonMember or GroupAnonymous. */
	public record MemberView(long id, long principalId, String name, String type, List<MemberRoleView> roles, boolean deletable) {
	}

	/** The settings page. */
	public record Settings(Project project, List<String> tabs, boolean publicEditable, boolean modulesEditable, boolean inheritEditable,
			List<ParentOption> parents, List<String> modules, List<String> enabledModules, List<Option> trackers, List<Long> trackerIds,
			List<IssueCustomFieldOption> issueCustomFields, List<Long> issueCustomFieldIds, Long defaultVersionId, List<Option> versions,
			Long defaultAssignedToId, List<Option> assignables, Long defaultIssueQueryId, List<Option> globalQueries, List<Option> projectQueries,
			List<FieldView> customFields, List<MemberView> members, List<Option> roles, List<Long> managedRoleIds, List<Option> principals) {
	}

	private final Database db;
	private final SettingsRepository settings;
	private final Clock clock;
	private final MasterRepository masters;

	public ProjectSettingsService(Database db, SettingsRepository settings, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = clock == null ? Clock.systemUTC() : clock;
		this.masters = new MasterRepository(db);
	}

	private static AccessControl access(Database db, UserAccount user) {
		return user == null ? AccessControl.anonymous(db) : AccessControl.forUser(db, user);
	}

	private Project project(long id) {
		return new ProjectRepository(db).findById(id).orElseThrow(() -> new NotFoundException("project " + id));
	}

	private Instant now() {
		return clock.instant().truncatedTo(ChronoUnit.SECONDS);
	}

	// =========================================================================================
	// the page
	// =========================================================================================

	/** {@code project_settings_tabs}: the tabs the user may see, in Redmine's order. */
	public List<String> tabs(Project p, AccessControl access) {
		List<String> tabs = new ArrayList<>();
		if (access.allowedTo("edit_project", p.id())) {
			tabs.add("info");
		}
		if (access.allowedTo("manage_members", p.id())) {
			tabs.add("members");
		}
		if (access.allowedTo("edit_project", p.id()) && moduleEnabled(p.id(), "issue_tracking")) {
			tabs.add("issues");
		}
		if (access.allowedTo("manage_versions", p.id())) {
			tabs.add("versions");
		}
		if (access.allowedTo("manage_categories", p.id())) {
			tabs.add("categories");
		}
		return tabs;
	}

	private boolean moduleEnabled(long projectId, String module) {
		return db.queryOne(PreparedSql.of("select count(*) from enabled_modules where project_id = ? and name = ?", projectId, module),
				r -> r.getLong(1)).orElse(0L) > 0;
	}

	/** {@code ProjectsController#settings}: 403 without a tab. */
	public Settings settings(long projectId, UserAccount user) {
		AccessControl access = access(db, user);
		Project p = project(projectId);
		List<String> tabs = tabs(p, access);
		if (tabs.isEmpty()) {
			throw new ForbiddenException();
		}
		boolean publicEditable = access.allowedTo("select_project_publicity", p.id());
		boolean modulesEditable = access.allowedTo("select_project_modules", p.id());
		boolean inheritEditable = inheritEditable(p, access);
		List<ParentOption> parents = null;
		List<Long> allowed = allowedParents(p, access);
		if (!allowed.stream().filter(Objects::nonNull).toList().isEmpty()) {
			parents = new ArrayList<>();
			if (allowed.contains(null)) {
				parents.add(new ParentOption(null, "", 0));
			}
			// project_tree_options_for_select: in tree order, indented
			List<Project> all = db.queryList(PreparedSql.of("select " + ProjectRepository.COLUMNS + " from projects order by lft"),
					ProjectRepository::map);
			List<Project> open = new ArrayList<>();
			for (Project x : all) {
				open.removeIf(a -> !a.contains(x));
				if (allowed.contains(x.id())) {
					parents.add(new ParentOption(x.id(), x.name(), (int) open.stream().filter(a -> allowed.contains(a.id())).count()));
				}
				open.add(x);
			}
		}
		List<String> enabled = db.queryList(PreparedSql.of("select name from enabled_modules where project_id = ? order by id", p.id()),
				r -> r.getString(1));
		List<Option> trackers = masters.trackers().stream().map(t -> new Option(t.id(), t.name())).toList();
		List<Long> trackerIds = masters.trackers(p.id()).stream().map(t -> t.id()).toList();
		List<IssueCustomFieldOption> cfs = masters.customFields("IssueCustomField").stream()
				.map(cf -> new IssueCustomFieldOption(cf.id(), cf.name(), cf.isForAll())).toList();
		List<Long> cfIds = masters.issueCustomFields(p.id()).stream().map(CustomField::id).toList();
		Long[] defaults = db.queryOne(PreparedSql.of("select default_version_id, default_assigned_to_id, default_issue_query_id from projects"
				+ " where id = ?", p.id()), r -> new Long[] { r.getNullableLong(1), r.getNullableLong(2), r.getNullableLong(3) }).orElseThrow();
		// project_default_version_options: open shared versions (and the default)
		List<Option> versions = new ArrayList<>();
		masters.sharedVersions(p.id()).stream().filter(v -> "open".equals(v.status()) || Objects.equals(v.id(), defaults[0]))
				.forEach(v -> versions.add(new Option(v.id(), v.name())));
		List<Option> assignables = assignables(p.id(), defaults[1]);
		List<Option> globalQueries = db.queryList(PreparedSql.of("select id, name from queries where type = 'IssueQuery' and visibility = 2"
				+ " and project_id is null order by id"), r -> new Option(r.getLong(1), r.getString(2)));
		List<Option> projectQueries = db.queryList(PreparedSql.of("select id, name from queries where type = 'IssueQuery' and visibility = 2"
				+ " and project_id = ? order by id", p.id()), r -> new Option(r.getLong(1), r.getString(2)));
		Map<Long, String> stored = storedValues(p.id());
		List<FieldView> fields = new ArrayList<>();
		for (CustomField cf : editableFields(p.id(), access)) {
			fields.add(new FieldView(cf.id(), cf.name(), cf.fieldFormat(), cf.isRequired(), cf.possibleValues(), stored.get(cf.id())));
		}
		List<Long> managed = managedRoleIds(p.id(), user, access);
		List<Option> roles = givableRoles();
		List<MemberView> members = tabs.contains("members") ? members(p, managed) : List.of();
		List<Option> principals = tabs.contains("members") ? candidates(p, user, access) : List.of();
		return new Settings(p, tabs, publicEditable, modulesEditable, inheritEditable, parents, PermissionCatalog.get().modules(), enabled,
				trackers, trackerIds, cfs, cfIds, defaults[0], versions, defaults[1], assignables, defaults[2], globalQueries, projectQueries,
				fields, members, roles, managed, principals);
	}

	/** {@code project_default_assigned_to_options}: the assignable users (and the default assignee). */
	private List<Option> assignables(long projectId, Long current) {
		boolean groups = "1".equals(settings.raw("issue_group_assignment").orElse("0").strip());
		List<Option> list = new ArrayList<>(db.queryList(PreparedSql.of("select distinct u.id, u.type, u.firstname, u.lastname, u.login from users u"
				+ " join members m on m.user_id = u.id join member_roles mr on mr.member_id = m.id join roles r on r.id = mr.role_id"
				+ " where u.status = 1 and m.project_id = ? and r.assignable = ? and u.type in ('User'" + (groups ? ", 'Group'" : "") + ")",
				projectId, true), r -> new Option(r.getLong(1), principalName(r.getString(2), r.getString(3), r.getString(4), r.getString(5)))));
		if (current != null && list.stream().noneMatch(o -> o.id() == current)) {
			db.queryOne(PreparedSql.of("select id, type, firstname, lastname, login from users where id = ?", current),
					r -> new Option(r.getLong(1), principalName(r.getString(2), r.getString(3), r.getString(4), r.getString(5))))
					.ifPresent(list::add);
		}
		list.sort(Comparator.comparing((Option o) -> o.name().toLowerCase(Locale.ROOT)).thenComparingLong(Option::id));
		return list;
	}

	static String principalName(String type, String first, String last, String login) {
		if (!"User".equals(type)) {
			return last == null ? "" : last;
		}
		String n = ((first == null ? "" : first) + " " + (last == null ? "" : last)).strip();
		return n.isEmpty() ? (login == null ? "" : login) : n;
	}

	/** {@code Role.givable}: roles given to members, by position. */
	private List<Option> givableRoles() {
		return db.queryList(PreparedSql.of("select id, name from roles where builtin = 0 order by position, id"),
				r -> new Option(r.getLong(1), r.getString(2)));
	}

	/** {@code User#managed_roles(project)}: givable roles for an administrator, else those of the user's own membership. */
	List<Long> managedRoleIds(long projectId, UserAccount user, AccessControl access) {
		List<Long> givable = givableRoles().stream().map(Option::id).toList();
		if (access.admin()) {
			return givable;
		}
		if (user == null) {
			return List.of();
		}
		List<Object[]> roles = db.queryList(PreparedSql.of("select distinct r.id, r.permissions, r.all_roles_managed from members m"
				+ " join member_roles mr on mr.member_id = m.id join roles r on r.id = mr.role_id where m.project_id = ? and m.user_id = ?",
				projectId, user.id()), r -> new Object[] { r.getLong(1), r.getString(2), r.getBoolean(3) });
		List<Object[]> managing = roles.stream().filter(r -> r[1] != null && ((String) r[1]).contains(":manage_members")).toList();
		if (managing.isEmpty()) {
			return List.of();
		}
		if (managing.stream().anyMatch(r -> (Boolean) r[2])) {
			return givable;
		}
		Set<Long> ids = new LinkedHashSet<>();
		for (Object[] r : managing) {
			ids.addAll(db.queryList(PreparedSql.of("select managed_role_id from roles_managed_roles where role_id = ? order by managed_role_id",
					r[0]), x -> x.getLong(1)));
		}
		return List.copyOf(ids);
	}

	/** The project's memberships ({@code memberships.sorted}: by the first role's position, then the principal). */
	List<MemberView> members(Project p, List<Long> managed) {
		List<Object[]> rows = db.queryList(PreparedSql.of("select m.id, m.user_id, u.type, u.firstname, u.lastname, u.login from members m"
				+ " join users u on u.id = m.user_id where m.project_id = ? order by m.id", p.id()), r -> new Object[] { r.getLong(1), r.getLong(2),
						r.getString(3), r.getString(4), r.getString(5), r.getString(6) });
		List<MemberView> out = new ArrayList<>();
		Map<MemberView, Integer> firstPosition = new LinkedHashMap<>();
		for (Object[] row : rows) {
			long memberId = (Long) row[0];
			List<Object[]> mrs = db.queryList(PreparedSql.of("select mr.id, mr.role_id, mr.inherited_from, r.name, r.position from member_roles mr"
					+ " join roles r on r.id = mr.role_id where mr.member_id = ? order by r.position, mr.id", memberId), r -> new Object[] {
							r.getLong(1), r.getLong(2), r.getNullableLong(3), r.getString(4), r.getInt(5) });
			Map<Long, MemberRoleView> byRole = new LinkedHashMap<>();
			boolean anyInherited = false;
			for (Object[] mr : mrs) {
				long roleId = (Long) mr[1];
				Long from = (Long) mr[2];
				anyInherited |= from != null;
				MemberRoleView v = byRole.get(roleId);
				List<String> inheritedFrom = new ArrayList<>(v == null ? List.of() : v.inheritedFrom());
				if (from != null) {
					// role_inheritance: the project of the member the role comes from, or its group in the same project
					db.queryOne(PreparedSql.of("select m.project_id, p.name, u.type, u.firstname, u.lastname, u.login from member_roles mr"
							+ " join members m on m.id = mr.member_id join projects p on p.id = m.project_id join users u on u.id = m.user_id"
							+ " where mr.id = ?", from), r -> r.getLong(1) == p.id() ? principalName(r.getString(3), r.getString(4), r.getString(5),
									r.getString(6)) : r.getString(2)).ifPresent(inheritedFrom::add);
				}
				boolean inherited = (v != null && v.inherited()) || from != null;
				byRole.put(roleId, new MemberRoleView(roleId, (String) mr[3], inherited, inheritedFrom, !inherited && managed.contains(roleId)));
			}
			List<Long> roleIds = new ArrayList<>(byRole.keySet());
			boolean deletable = !anyInherited && managed.containsAll(roleIds);
			MemberView mv = new MemberView(memberId, (Long) row[1], principalName((String) row[2], (String) row[3], (String) row[4],
					(String) row[5]), (String) row[2], List.copyOf(byRole.values()), deletable);
			out.add(mv);
			firstPosition.put(mv, mrs.isEmpty() ? Integer.MAX_VALUE : (Integer) mrs.get(0)[4]);
		}
		out.sort(Comparator.comparing((MemberView m) -> firstPosition.get(m)).thenComparing(m -> m.name().toLowerCase(Locale.ROOT))
				.thenComparingLong(MemberView::id));
		return out;
	}

	/** Principals that may become members: active users and groups that are not members yet. */
	List<Option> candidates(Project p, UserAccount user, AccessControl access) {
		return db.queryList(PreparedSql.of("select id, type, firstname, lastname, login from users where status = 1"
				+ " and type in ('User', 'Group', 'GroupNonMember', 'GroupAnonymous')"
				+ " and id not in (select user_id from members where project_id = ?)", p.id()),
				r -> new Option(r.getLong(1), principalName(r.getString(2), r.getString(3), r.getString(4), r.getString(5)))).stream()
				.sorted(Comparator.comparing((Option o) -> o.name().toLowerCase(Locale.ROOT)).thenComparingLong(Option::id)).toList();
	}

	// =========================================================================================
	// the project (info and issue tracking tabs)
	// =========================================================================================

	private boolean inheritEditable(Project p, AccessControl access) {
		if (p.parentId() != null && !access.allowedTo("view_project", p.parentId())) {
			return false;
		}
		return access.allowedTo("manage_members", p.id());
	}

	/**
	 * {@code Project#allowed_parents}: projects with add_subprojects outside the project's subtree,
	 * nil when the user may add projects or the project is a root project, and the current parent.
	 */
	List<Long> allowedParents(Project p, AccessControl access) {
		List<Long> list = new ArrayList<>(db.queryList(access.projectCondition("add_subprojects").toSql("select projects.id from projects where")
				.append("order by projects.id"), r -> r.getLong(1)));
		List<Long> subtree = db.queryList(PreparedSql.of("select id from projects where lft >= ? and rgt <= ?", p.lft(), p.rgt()),
				r -> r.getLong(1));
		list.removeAll(subtree);
		if (access.allowedToGlobally("add_project") || p.parentId() == null) {
			list.add(null);
		}
		if (p.parentId() != null && !list.isEmpty() && !list.contains(p.parentId())) {
			list.add(p.parentId());
		}
		return list;
	}

	/** The attributes of {@code projects} the forms change. */
	private static final class Rec {
		String name;
		String description;
		String homepage;
		boolean isPublic;
		Long parentId;
		boolean inheritMembers;
		Long defaultVersionId;
		Long defaultAssignedToId;
		Long defaultIssueQueryId;

		Rec copy() {
			Rec c = new Rec();
			c.name = name;
			c.description = description;
			c.homepage = homepage;
			c.isPublic = isPublic;
			c.parentId = parentId;
			c.inheritMembers = inheritMembers;
			c.defaultVersionId = defaultVersionId;
			c.defaultAssignedToId = defaultAssignedToId;
			c.defaultIssueQueryId = defaultIssueQueryId;
			return c;
		}

		boolean changed(Rec b) {
			return !Objects.equals(name, b.name) || !Objects.equals(description, b.description) || !Objects.equals(homepage, b.homepage)
					|| isPublic != b.isPublic || !Objects.equals(parentId, b.parentId) || inheritMembers != b.inheritMembers
					|| !Objects.equals(defaultVersionId, b.defaultVersionId) || !Objects.equals(defaultAssignedToId, b.defaultAssignedToId)
					|| !Objects.equals(defaultIssueQueryId, b.defaultIssueQueryId);
		}
	}

	private Rec load(long projectId) {
		return db.queryOne(PreparedSql.of("select name, description, homepage, is_public, parent_id, inherit_members, default_version_id,"
				+ " default_assigned_to_id, default_issue_query_id from projects where id = ?", projectId), r -> {
					Rec x = new Rec();
					x.name = r.getString(1);
					x.description = r.getString(2);
					x.homepage = r.getString(3);
					x.isPublic = r.getBoolean(4);
					x.parentId = r.getNullableLong(5);
					x.inheritMembers = r.getBoolean(6);
					x.defaultVersionId = r.getNullableLong(7);
					x.defaultAssignedToId = r.getNullableLong(8);
					x.defaultIssueQueryId = r.getNullableLong(9);
					return x;
				}).orElseThrow(() -> new NotFoundException("project " + projectId));
	}

	private List<CustomField> editableFields(long projectId, AccessControl access) {
		return masters.customFields("ProjectCustomField").stream().filter(cf -> masters.visibleBy(cf, projectId, access)).toList();
	}

	private Map<Long, String> storedValues(long projectId) {
		Map<Long, String> values = new LinkedHashMap<>();
		db.queryList(PreparedSql.of("select custom_field_id, `value` from custom_values where customized_type = ? and customized_id = ?"
				+ " order by id", "Project", projectId), r -> new Object[] { r.getLong(1), r.getString(2) })
				.forEach(o -> values.putIfAbsent((Long) o[0], (String) o[1]));
		return values;
	}

	private static String str(Object v) {
		return v == null ? null : String.valueOf(v);
	}

	private static boolean bool(Object v) {
		String s = str(v);
		return Boolean.TRUE.equals(v) || "1".equals(s) || "true".equals(s);
	}

	/** Rails' integer cast: a number, else nil. */
	private static Long id(Object v) {
		String s = str(v);
		if (s == null || !s.strip().matches("[+-]?\\d{1,18}")) {
			return null;
		}
		return Long.parseLong(s.strip());
	}

	private static List<String> list(Object v) {
		List<String> out = new ArrayList<>();
		if (v instanceof Collection<?> c) {
			c.forEach(x -> out.add(x == null ? "" : String.valueOf(x)));
		} else if (v != null) {
			out.add(String.valueOf(v));
		}
		return out;
	}

	private static Object s(String v) {
		return v == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : v;
	}

	private static Object l(Long v) {
		return v == null ? BindValue.ofNull(java.sql.Types.INTEGER) : v;
	}

	private static int chars(String s) {
		return s == null ? 0 : s.codePointCount(0, s.length());
	}

	/**
	 * {@code PATCH /projects/x} ({@code edit_project}): {@code project.safe_attributes = params; save}.
	 * As in Redmine, the modules, trackers and issue custom fields are written when assigned, even
	 * when the project then does not validate.
	 *
	 * @throws ValidationException the project does not validate
	 */
	public void update(long projectId, UserAccount user, Map<String, Object> params) {
		AccessControl access = access(db, user);
		Project p = project(projectId);
		if (!access.allowedTo("edit_project", p.id())) {
			throw new ForbiddenException();
		}
		Rec before = load(projectId);
		Rec r = before.copy();
		Map<Long, String> customBefore = storedValues(projectId);
		Map<Long, String> custom = new LinkedHashMap<>(customBefore);
		boolean unallowedParent = false;
		// the parent first (Project#safe_attributes=), then the attributes
		if (params.containsKey("parent_id")) {
			String param = str(params.get("parent_id")) == null ? "" : str(params.get("parent_id"));
			String current = before.parentId == null ? "" : String.valueOf(before.parentId);
			if (!param.equals(current)) {
				Long wanted = null;
				boolean exists = true;
				if (!param.isBlank()) {
					wanted = id(param);
					exists = wanted != null && db.queryOne(PreparedSql.of("select id from projects where id = ?", wanted), x -> x.getLong(1))
							.isPresent();
				}
				List<Long> allowed = allowedParents(p, access);
				if (exists && allowed.contains(wanted)) {
					r.parentId = wanted;
				} else {
					unallowedParent = true;
				}
			}
		}
		List<CustomField> editable = editableFields(projectId, access);
		for (Map.Entry<String, Object> e : params.entrySet()) {
			Object v = e.getValue();
			switch (e.getKey()) {
				case "name" -> r.name = str(v);
				case "description" -> r.description = str(v);
				case "homepage" -> r.homepage = str(v);
				case "is_public" -> {
					if (access.allowedTo("select_project_publicity", p.id())) {
						r.isPublic = bool(v);
					}
				}
				case "inherit_members" -> {
					if (inheritEditable(p, access)) {
						r.inheritMembers = bool(v);
					}
				}
				case "default_version_id" -> r.defaultVersionId = id(v);
				case "default_assigned_to_id" -> r.defaultAssignedToId = id(v);
				case "default_issue_query_id" -> r.defaultIssueQueryId = id(v);
				case "custom_field_values" -> {
					if (v instanceof Map<?, ?> m) {
						for (CustomField cf : editable) {
							if (m.containsKey(String.valueOf(cf.id()))) {
								Object x = m.get(String.valueOf(cf.id()));
								custom.put(cf.id(), x == null ? "" : x instanceof List<?> lst ? (lst.isEmpty() ? "" : String.valueOf(lst.get(0)))
										: String.valueOf(x));
							}
						}
					}
				}
				case "enabled_module_names" -> {
					if (access.allowedTo("select_project_modules", p.id())) {
						setModules(projectId, list(v));
					}
				}
				case "tracker_ids" -> setTrackers(projectId, list(v));
				case "issue_custom_field_ids" -> setIssueCustomFields(projectId, list(v));
				default -> {
					// not a safe attribute
				}
			}
		}
		// validations
		ValidationException.Collector c = new ValidationException.Collector();
		if (r.name == null || r.name.isBlank()) {
			c.add("name", "error.blank");
		}
		if (chars(r.name) > 255) {
			c.add("name", "error.tooLong");
		}
		if (chars(r.homepage) > 255) {
			c.add("homepage", "error.tooLong");
		}
		if (unallowedParent) {
			c.add("parent_id", "error.invalid");
		} else if (!Objects.equals(r.parentId, before.parentId) && r.parentId != null) {
			Project parent = project(r.parentId);
			if (!parent.active() || p.contains(parent)) {
				c.add("parent_id", "error.invalid");
			}
		}
		if (!custom.equals(customBefore)) {
			for (CustomField cf : editable) {
				String v = custom.get(cf.id());
				boolean blank = v == null || v.isBlank();
				if (blank && cf.isRequired()) {
					c.add("custom_field_values." + cf.id(), "error.blank");
				} else if (!blank && "list".equals(cf.fieldFormat()) && !cf.possibleValues().contains(v)) {
					c.add("custom_field_values." + cf.id(), "error.inclusion");
				}
			}
		}
		c.throwIfAny();

		Instant now = now();
		boolean parentChanged = !Objects.equals(r.parentId, before.parentId);
		boolean inheritChanged = r.inheritMembers != before.inheritMembers;
		db.inTransaction(tx -> {
			if (r.changed(before)) {
				if (parentChanged || !Objects.equals(r.name, before.name)) {
					moveInNestedSet(tx, projectId, r.parentId, r.name);
				}
				tx.update(PreparedSql.of("update projects set name = ?, description = ?, homepage = ?, is_public = ?, parent_id = ?,"
						+ " inherit_members = ?, default_version_id = ?, default_assigned_to_id = ?, default_issue_query_id = ?, updated_on = ?"
						+ " where id = ?", r.name, s(r.description), s(r.homepage), r.isPublic, l(r.parentId), r.inheritMembers,
						l(r.defaultVersionId), l(r.defaultAssignedToId), l(r.defaultIssueQueryId), now, projectId));
			}
			return null;
		});
		if (parentChanged) {
			// after_update :update_versions_from_hierarchy_change
			Project moved = project(projectId);
			List<Long> ids = db.queryList(PreparedSql.of("select id from projects where lft >= ? and rgt <= ?", moved.lft(), moved.rgt()),
					x -> x.getLong(1));
			new IssueEditService(db, settings, clock).updateVersions(user,
					SqlFragment.join("OR", List.of(SqlFragment.in("v.project_id", ids), SqlFragment.in("i.project_id", ids))));
		}
		db.inTransaction(tx -> {
			// acts_as_customizable: save_custom_field_values (a row for every project custom field)
			boolean customSaved = false;
			for (CustomField cf : masters.customFields("ProjectCustomField")) {
				if (!customBefore.containsKey(cf.id())) {
					tx.insertAndGetKey(PreparedSql.of("insert into custom_values (customized_type, customized_id, custom_field_id, `value`)"
							+ " values (?, ?, ?, ?)", "Project", projectId, cf.id(), s(custom.get(cf.id()))));
					customSaved = true;
				} else if (!Objects.equals(customBefore.get(cf.id()), custom.get(cf.id()))) {
					tx.update(PreparedSql.of("update custom_values set `value` = ? where customized_type = ? and customized_id = ?"
							+ " and custom_field_id = ?", s(custom.get(cf.id())), "Project", projectId, cf.id()));
					customSaved = true;
				}
			}
			if (customSaved && !r.changed(before)) {
				// as Redmine: the project's updated_on changes with its custom values
				tx.update(PreparedSql.of("update projects set updated_on = ? where id = ?", now, projectId));
			}
			// after_save :update_inherited_members, then :remove_inherited_member_roles, :add_inherited_member_roles
			if (inheritChanged && r.parentId != null) {
				removeInheritedMemberRoles(tx, projectId);
				if (r.inheritMembers) {
					addInheritedMemberRoles(tx, projectId, now);
				}
			}
			if (parentChanged) {
				removeInheritedMemberRoles(tx, projectId);
				addInheritedMemberRoles(tx, projectId, now);
			}
			return null;
		});
	}

	/** {@code enabled_module_names=}: the modules removed are deleted, the new ones created (a wiki with its module). */
	private void setModules(long projectId, List<String> names) {
		List<String> wanted = names.stream().filter(n -> !n.isBlank()).distinct().toList();
		db.inTransaction(tx -> {
			List<Object[]> current = tx.queryList(PreparedSql.of("select id, name from enabled_modules where project_id = ? order by id", projectId),
					r -> new Object[] { r.getLong(1), r.getString(2) });
			for (Object[] m : current) {
				if (!wanted.contains((String) m[1])) {
					tx.update(PreparedSql.of("delete from enabled_modules where id = ?", m[0]));
				}
			}
			for (String n : wanted) {
				if (current.stream().noneMatch(m -> m[1].equals(n))) {
					tx.insertAndGetKey(PreparedSql.of("insert into enabled_modules (project_id, name) values (?, ?)", projectId, n));
					if (n.equals("wiki") && tx.queryOne(PreparedSql.of("select id from wikis where project_id = ?", projectId),
							r -> r.getLong(1)).isEmpty()) {
						// EnabledModule#module_enabled: Wiki.create_default
						tx.insertAndGetKey(PreparedSql.of("insert into wikis (project_id, start_page, status) values (?, ?, ?)", projectId, "Wiki", 1));
					}
				}
			}
			return null;
		});
	}

	/** {@code tracker_ids=} (habtm): 404 for an unknown tracker. */
	private void setTrackers(long projectId, List<String> ids) {
		List<Long> wanted = existingIds(ids, "select id from trackers where id = ?");
		replaceJoin("projects_trackers", "tracker_id", projectId, wanted);
	}

	/** {@code issue_custom_field_ids=} (habtm on custom_fields_projects). */
	private void setIssueCustomFields(long projectId, List<String> ids) {
		List<Long> wanted = existingIds(ids, "select id from custom_fields where id = ? and type = 'IssueCustomField'");
		replaceJoin("custom_fields_projects", "custom_field_id", projectId, wanted);
	}

	private List<Long> existingIds(List<String> ids, String sql) {
		List<Long> out = new ArrayList<>();
		for (String s : ids) {
			if (s.isBlank()) {
				continue;
			}
			Long id = id(s);
			if (id == null || db.queryOne(PreparedSql.of(sql, id), r -> r.getLong(1)).isEmpty()) {
				throw new NotFoundException("record " + s);
			}
			if (!out.contains(id)) {
				out.add(id);
			}
		}
		return out;
	}

	private void replaceJoin(String table, String column, long projectId, List<Long> wanted) {
		db.inTransaction(tx -> {
			List<Long> current = tx.queryList(PreparedSql.of("select " + column + " from " + table + " where project_id = ?", projectId),
					r -> r.getLong(1));
			List<Long> removed = current.stream().filter(x -> !wanted.contains(x)).toList();
			if (!removed.isEmpty()) {
				tx.update(SqlFragment.in(column, removed).toSql("delete from " + table + " where project_id = " + projectId + " and"));
			}
			for (Long id : wanted) {
				if (!current.contains(id)) {
					tx.update(PreparedSql.of("insert into " + table + " (project_id, " + column + ") values (?, ?)", projectId, id));
				}
			}
			return null;
		});
	}

	/** {@code ProjectNestedSet#move_in_nested_set}: after its new siblings (by name), under its new parent. */
	private void moveInNestedSet(SqlOperations tx, long projectId, Long parentId, String name) {
		int[] ar = tx.queryOne(PreparedSql.of("select lft, rgt from projects where id = ?", projectId), r -> new int[] { r.getInt(1), r.getInt(2) })
				.orElseThrow();
		int a = ar[0];
		int b = ar[1];
		// target_lft: after the siblings whose name sorts first, else first under the parent (or the first root)
		Integer siblingsRgt = (parentId == null
				? tx.queryOne(PreparedSql.of("select max(rgt) from projects where parent_id is null and name < ?", name), r -> r.getNullableInt(1))
				: tx.queryOne(PreparedSql.of("select max(rgt) from projects where parent_id = ? and name < ?", parentId, name),
						r -> r.getNullableInt(1))).orElse(null);
		int c;
		if (siblingsRgt != null) {
			c = siblingsRgt + 1;
		} else if (parentId != null) {
			c = tx.queryOne(PreparedSql.of("select lft from projects where id = ?", parentId), r -> r.getInt(1)).orElseThrow() + 1;
		} else {
			c = 1;
		}
		if (c > a) {
			int d = c - (b - a + 1);
			tx.update(PreparedSql.of("update projects set lft = case when lft between ? and ? then lft + (? - ?)"
					+ " when lft between ? + 1 and ? - 1 then lft - (? - ? + 1) else lft end,"
					+ " rgt = case when rgt between ? and ? then rgt + (? - ?) when rgt between ? + 1 and ? - 1 then rgt - (? - ? + 1) else rgt end"
					+ " where lft between ? and ? - 1 or rgt between ? and ? - 1", a, b, d, a, b, c, b, a, a, b, d, a, b, c, b, a, a, c, a, c));
		} else if (c < a) {
			tx.update(PreparedSql.of("update projects set lft = case when lft between ? and ? then lft - (? - ?)"
					+ " when lft between ? and ? - 1 then lft + (? - ? + 1) else lft end,"
					+ " rgt = case when rgt between ? and ? then rgt - (? - ?) when rgt between ? and ? - 1 then rgt + (? - ? + 1) else rgt end"
					+ " where lft between ? and ? or rgt between ? and ?", a, b, a, c, c, a, b, a, a, b, a, c, c, a, b, a, c, b, c, b));
		}
	}

	// =========================================================================================
	// memberships (Member / MemberRole callbacks)
	// =========================================================================================

	private record MemberRow(long id, long projectId, long userId) {
	}

	private static java.util.Optional<MemberRow> member(SqlOperations q, long memberId) {
		return q.queryOne(PreparedSql.of("select id, project_id, user_id from members where id = ?", memberId),
				r -> new MemberRow(r.getLong(1), r.getLong(2), r.getLong(3)));
	}

	private static long insertMember(SqlOperations tx, long projectId, long userId, Instant now) {
		return tx.insertAndGetKey(PreparedSql.of("insert into members (user_id, project_id, created_on, mail_notification) values (?, ?, ?, ?)",
				userId, projectId, now, false));
	}

	/** Creates a member role and runs its {@code after_create} callbacks. */
	private void createMemberRole(SqlOperations tx, long memberId, long roleId, Long inheritedFrom, Instant now) {
		long id = tx.insertAndGetKey(PreparedSql.of("insert into member_roles (member_id, role_id, inherited_from) values (?, ?, ?)", memberId,
				roleId, l(inheritedFrom)));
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
	private void addInheritedRole(SqlOperations tx, long projectId, long userId, long roleId, long inheritedFrom, Instant now) {
		Long memberId = tx.queryOne(PreparedSql.of("select id from members where project_id = ? and user_id = ?", projectId, userId),
				r -> r.getLong(1)).orElse(null);
		if (memberId == null) {
			memberId = insertMember(tx, projectId, userId, now);
		}
		createMemberRole(tx, memberId, roleId, inheritedFrom, now);
	}

	/** Destroys a member role ({@code after_destroy}: the member when it has no role left, the roles inherited from it). */
	private void destroyMemberRole(SqlOperations tx, long memberRoleId, boolean memberRemoval) {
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
	private void destroyMember(SqlOperations tx, long memberId) {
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

	/** {@code Project#remove_inherited_member_roles}: the roles inherited from outside the project. */
	private void removeInheritedMemberRoles(SqlOperations tx, long projectId) {
		List<long[]> mrs = tx.queryList(PreparedSql.of("select mr.id, mr.inherited_from from member_roles mr join members m on m.id = mr.member_id"
				+ " where m.project_id = ? order by mr.id", projectId), r -> new long[] { r.getLong(1), r.getNullableLong(2) == null ? 0
						: r.getLong(2), r.getNullableLong(2) == null ? 0 : 1 });
		Set<Long> ids = new LinkedHashSet<>();
		mrs.forEach(x -> ids.add(x[0]));
		for (long[] mr : mrs) {
			if (mr[2] == 1 && !ids.contains(mr[1])) {
				destroyMemberRole(tx, mr[0], true);
			}
		}
	}

	/** {@code Project#add_inherited_member_roles}: the parent's member roles, inherited. */
	private void addInheritedMemberRoles(SqlOperations tx, long projectId, Instant now) {
		Object[] pr = tx.queryOne(PreparedSql.of("select parent_id, inherit_members from projects where id = ?", projectId),
				r -> new Object[] { r.getNullableLong(1), r.getBoolean(2) }).orElseThrow();
		if (pr[0] == null || !(Boolean) pr[1]) {
			return;
		}
		List<long[]> parentMembers = tx.queryList(PreparedSql.of("select id, user_id from members where project_id = ? order by id", pr[0]),
				r -> new long[] { r.getLong(1), r.getLong(2) });
		for (long[] pm : parentMembers) {
			List<long[]> roles = tx.queryList(PreparedSql.of("select id, role_id from member_roles where member_id = ? order by id", pm[0]),
					r -> new long[] { r.getLong(1), r.getLong(2) });
			Long memberId = tx.queryOne(PreparedSql.of("select id from members where project_id = ? and user_id = ?", projectId, pm[1]),
					r -> r.getLong(1)).orElse(null);
			if (memberId == null) {
				if (roles.isEmpty()) {
					continue; // save! would fail: a member needs a role
				}
				memberId = insertMember(tx, projectId, pm[1], now);
			}
			for (long[] role : roles) {
				createMemberRole(tx, memberId, role[1], role[0], now);
			}
		}
	}

	private void requireManageMembers(AccessControl access, long projectId) {
		if (!access.allowedTo("manage_members", projectId)) {
			throw new ForbiddenException();
		}
	}

	/** {@code set_editable_role_ids}: the roles the user may not manage stay as they are. */
	private static List<Long> editableRoleIds(List<Long> current, List<String> params, List<Long> managed) {
		List<Long> ids = new ArrayList<>();
		for (String s : params) {
			Long id = id(s);
			if (id != null && id != 0) {
				ids.add(id);
			}
		}
		List<Long> out = new ArrayList<>(current.stream().filter(x -> !managed.contains(x)).toList());
		ids.stream().filter(managed::contains).forEach(out::add);
		return out;
	}

	/**
	 * {@code MembersController#create}: a membership for each principal with the roles the user may
	 * give; a principal that is already a member, or no role, is skipped (Redmine's invalid member).
	 *
	 * @return for each principal, the id of the member created, or null
	 */
	public List<Long> addMembers(long projectId, UserAccount user, List<String> userIds, List<String> roleIds) {
		AccessControl access = access(db, user);
		project(projectId);
		requireManageMembers(access, projectId);
		List<Long> managed = managedRoleIds(projectId, user, access);
		List<String> principals = new ArrayList<>(userIds == null ? List.of() : userIds);
		if (principals.isEmpty()) {
			principals.add(null);
		}
		List<Long> created = new ArrayList<>();
		Instant now = now();
		for (String p : principals) {
			Long principalId = id(p);
			List<Long> roles = new ArrayList<>(new LinkedHashSet<>(editableRoleIds(List.of(), roleIds == null ? List.of() : roleIds, managed)));
			// Member validations: the principal, unique in the project, a role (givable)
			if (principalId == null || db.queryOne(PreparedSql.of("select id from users where id = ?", principalId), r -> r.getLong(1)).isEmpty()
					|| db.queryOne(PreparedSql.of("select id from members where project_id = ? and user_id = ?", projectId, principalId),
							r -> r.getLong(1)).isPresent()
					|| roles.isEmpty()) {
				created.add(null);
				continue;
			}
			created.add(db.inTransaction(tx -> {
				long memberId = insertMember(tx, projectId, principalId, now);
				for (long roleId : roles) {
					createMemberRole(tx, memberId, roleId, null, now);
				}
				return memberId;
			}));
		}
		return created;
	}

	private MemberRow memberToManage(long memberId, AccessControl access) {
		MemberRow m = member(db, memberId).orElseThrow(() -> new NotFoundException("member " + memberId));
		requireManageMembers(access, m.projectId());
		return m;
	}

	/**
	 * {@code MembersController#update}: {@code set_editable_role_ids}; the inherited roles stay.
	 * As in Redmine, a member left without a role is deleted.
	 */
	public void updateMember(long memberId, UserAccount user, List<String> roleIds) {
		AccessControl access = access(db, user);
		MemberRow m = memberToManage(memberId, access);
		List<Long> managed = managedRoleIds(m.projectId(), user, access);
		Instant now = now();
		db.inTransaction(tx -> {
			List<long[]> mrs = tx.queryList(PreparedSql.of("select id, role_id, inherited_from from member_roles where member_id = ? order by id",
					memberId), r -> new long[] { r.getLong(1), r.getLong(2), r.getNullableLong(3) == null ? 0 : 1 });
			List<Long> current = mrs.stream().map(x -> x[1]).distinct().toList();
			List<Long> ids = new ArrayList<>(new LinkedHashSet<>(editableRoleIds(current, roleIds == null ? List.of() : roleIds, managed)));
			// role_ids=: keep inherited roles
			mrs.stream().filter(x -> x[2] == 1).map(x -> x[1]).filter(x -> !ids.contains(x)).forEach(ids::add);
			for (long id : ids) {
				if (!current.contains(id)) {
					createMemberRole(tx, memberId, id, null, now);
				}
			}
			List<Long> obsolete = current.stream().filter(x -> !ids.contains(x)).toList();
			if (!obsolete.isEmpty()) {
				for (long id : tx.queryList(SqlFragment.in("role_id", obsolete).toSql("select id from member_roles where member_id = " + memberId
						+ " and").append("order by id"), r -> r.getLong(1))) {
					destroyMemberRole(tx, id, true);
				}
			}
			return null;
		});
	}

	/**
	 * {@code MembersController#destroy}: when {@code deletable?} (no inherited role, roles the user
	 * manages); else nothing happens (403 here).
	 */
	public void removeMember(long memberId, UserAccount user) {
		AccessControl access = access(db, user);
		MemberRow m = memberToManage(memberId, access);
		List<Long> managed = managedRoleIds(m.projectId(), user, access);
		List<long[]> mrs = db.queryList(PreparedSql.of("select role_id, inherited_from from member_roles where member_id = ?", memberId),
				r -> new long[] { r.getLong(1), r.getNullableLong(2) == null ? 0 : 1 });
		boolean deletable = mrs.stream().noneMatch(x -> x[1] == 1) && mrs.stream().allMatch(x -> managed.contains(x[0]));
		if (!deletable) {
			throw new ForbiddenException();
		}
		db.inTransaction(tx -> {
			destroyMember(tx, memberId);
			return null;
		});
	}

	/** The project of a member (for the API). */
	public long projectOfMember(long memberId) {
		return member(db, memberId).orElseThrow(() -> new NotFoundException("member " + memberId)).projectId();
	}
}
