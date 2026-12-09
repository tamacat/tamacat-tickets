/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.project;

import static org.tamacat.tickets.project.ProjectSettingsService.bool;
import static org.tamacat.tickets.project.ProjectSettingsService.chars;
import static org.tamacat.tickets.project.ProjectSettingsService.id;
import static org.tamacat.tickets.project.ProjectSettingsService.list;
import static org.tamacat.tickets.project.ProjectSettingsService.s;
import static org.tamacat.tickets.project.ProjectSettingsService.str;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.PermissionCatalog;
import org.tamacat.tickets.permission.Role;
import org.tamacat.tickets.permission.RoleRepository;
import org.tamacat.tickets.project.ProjectSettingsService.FieldView;
import org.tamacat.tickets.project.ProjectSettingsService.IssueCustomFieldOption;
import org.tamacat.tickets.project.ProjectSettingsService.Option;
import org.tamacat.tickets.project.ProjectSettingsService.ParentOption;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;

/**
 * Creating a project as Redmine 7.0.3 (T-302, DESIGN.md 5.20): {@code ProjectsController#new / #create}.
 * {@code Project#initialize} gives the defaults (sequential identifier, public, modules, trackers),
 * {@code safe_attributes=} the attributes the user may set, then the validations, the nested set
 * ({@code add_to_nested_set}: after the siblings sorting first by name), the modules (a wiki with
 * the wiki module), trackers, issue custom fields, custom values, the members inherited from the
 * parent, and the creator as a member with the default role when not an administrator.
 */
public final class ProjectCreateService {

	/** The new project form ({@code projects/new}). */
	public record Form(String identifier, boolean identifierEditable, boolean isPublic, boolean publicEditable, boolean modulesEditable,
			boolean inheritEditable, Long parentId, List<ParentOption> parents, List<String> modules, List<String> enabledModules,
			List<Option> trackers, List<Long> trackerIds, List<IssueCustomFieldOption> issueCustomFields, List<Long> issueCustomFieldIds,
			List<FieldView> customFields) {
	}

	static final Pattern IDENTIFIER = Pattern.compile("(?!\\d+$)[a-z0-9\\-_]*");
	static final List<String> RESERVED = List.of("new", "autocomplete", "bulk_destroy");
	static final int IDENTIFIER_MAX_LENGTH = 100;

	private final Database db;
	private final SettingsRepository settings;
	private final Clock clock;
	private final MasterRepository masters;
	private final ProjectSettingsService projectSettings;

	public ProjectCreateService(Database db, SettingsRepository settings, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = clock == null ? Clock.systemUTC() : clock;
		this.masters = new MasterRepository(db);
		this.projectSettings = new ProjectSettingsService(db, settings, this.clock);
	}

	/** {@code authorize_global} on new / create: add_project, or add_subprojects in a project. */
	public static boolean creatable(AccessControl access) {
		return access.allowedToGlobally("add_project") || access.allowedToGlobally("add_subprojects");
	}

	private AccessControl access(UserAccount user) {
		AccessControl access = user == null ? AccessControl.anonymous(db) : AccessControl.forUser(db, user);
		if (user == null || !creatable(access)) {
			throw new ForbiddenException();
		}
		return access;
	}

	/** {@code Project.default_member_role}: the role of the setting among the givable roles, else the first one. */
	Optional<Role> defaultMemberRole() {
		List<Option> givable = projectSettings.givableRoles();
		Long wanted = id(settings.raw("new_project_user_role_id").orElse(""));
		Long roleId = givable.stream().map(Option::id).filter(i -> i.equals(wanted)).findFirst()
				.orElse(givable.isEmpty() ? null : givable.get(0).id());
		return roleId == null ? Optional.empty() : Optional.ofNullable(new RoleRepository(db).findAll().get(roleId));
	}

	/** A safe attribute of a new project for a non-administrator: when the default member role has the permission. */
	private boolean byDefaultRole(AccessControl access, String permission) {
		return access.admin() || defaultMemberRole().map(r -> r.allowedTo(permission)).orElse(false);
	}

	/** {@code Project#allowed_parents} of a new project: add_subprojects projects, and none when add_project. */
	List<Long> allowedParents(AccessControl access) {
		List<Long> list = new ArrayList<>(db.queryList(access.projectCondition("add_subprojects").toSql("select projects.id from projects where")
				.append("order by projects.id"), r -> r.getLong(1)));
		if (access.allowedToGlobally("add_project")) {
			list.add(null);
		}
		return list;
	}

	/** {@code Project.next_identifier}: the identifier of the last project, {@code succ}. */
	String nextIdentifier() {
		return db.queryOne(PreparedSql.of("select identifier from projects order by id desc limit 1"), r -> r.getString(1))
				.map(i -> succ(i == null ? "" : i)).orElse(null);
	}

	private boolean sequential() {
		return "1".equals(settings.raw("sequential_project_identifiers").orElse("0").strip());
	}

	private boolean defaultPublic() {
		return "1".equals(settings.raw("default_projects_public").orElse("1").strip());
	}

	private List<String> defaultModules() {
		return settings.getStringList("default_projects_modules", List.of("issue_tracking", "time_tracking", "news", "documents", "files",
				"wiki", "repository", "boards", "calendar", "gantt"));
	}

	/** {@code default_projects_tracker_ids}: a list, else all trackers. Sorted. */
	private List<Long> defaultTrackers() {
		List<String> ids = settings.getStringList("default_projects_tracker_ids", null);
		return masters.trackers().stream().map(t -> t.id()).filter(t -> ids == null || ids.contains(String.valueOf(t))).toList();
	}

	public Form form(UserAccount user, Long parentId) {
		AccessControl access = access(user);
		List<Long> allowed = allowedParents(access);
		List<FieldView> fields = new ArrayList<>();
		for (CustomField cf : projectSettings.editableFields(0, access)) {
			fields.add(new FieldView(cf.id(), cf.name(), cf.fieldFormat(), cf.isRequired(), cf.possibleValues(), cf.defaultValue()));
		}
		Long parent = parentId != null && allowed.contains(parentId) ? parentId : null;
		return new Form(sequential() ? nextIdentifier() : null, true, defaultPublic(), byDefaultRole(access, "select_project_publicity"),
				byDefaultRole(access, "select_project_modules"), byDefaultRole(access, "manage_members"), parent,
				projectSettings.parentOptions(allowed), PermissionCatalog.get().modules(), defaultModules(),
				masters.trackers().stream().map(t -> new Option(t.id(), t.name())).toList(), defaultTrackers(),
				masters.customFields("IssueCustomField").stream().map(cf -> new IssueCustomFieldOption(cf.id(), cf.name(), cf.isForAll()))
						.toList(), List.of(), fields);
	}

	/**
	 * {@code POST /projects}: creates the project.
	 *
	 * @return the new project's id
	 * @throws ValidationException the project does not validate
	 */
	public long create(UserAccount user, Map<String, Object> params) {
		AccessControl access = access(user);
		// Project#initialize
		String name = null;
		String description = null;
		String homepage = "";
		String identifier = sequential() ? nextIdentifier() : null;
		boolean isPublic = defaultPublic();
		boolean inheritMembers = false;
		List<String> modules = defaultModules();
		List<Long> trackers = defaultTrackers();
		List<Long> issueCustomFields = List.of();
		List<CustomField> projectFields = masters.customFields("ProjectCustomField");
		Map<Long, String> custom = new LinkedHashMap<>();
		projectFields.forEach(cf -> custom.put(cf.id(), cf.defaultValue()));
		// safe_attributes=: the parent first, always checked for a new project
		Long parentId = null;
		boolean unallowedParent = false;
		String parentParam = str(params.get("parent_id")) == null ? "" : str(params.get("parent_id"));
		Long wanted = null;
		boolean exists = true;
		if (!parentParam.isBlank()) {
			wanted = id(parentParam);
			exists = wanted != null && db.queryOne(PreparedSql.of("select id from projects where id = ?", wanted), r -> r.getLong(1)).isPresent();
		}
		if (exists && allowedParents(access).contains(wanted)) {
			parentId = wanted;
		} else {
			unallowedParent = true;
		}
		List<CustomField> editable = projectSettings.editableFields(0, access);
		for (Map.Entry<String, Object> e : params.entrySet()) {
			Object v = e.getValue();
			switch (e.getKey()) {
				case "name" -> name = str(v);
				case "description" -> description = str(v);
				case "homepage" -> homepage = str(v);
				case "identifier" -> identifier = str(v);
				case "is_public" -> {
					if (byDefaultRole(access, "select_project_publicity")) {
						isPublic = bool(v);
					}
				}
				case "inherit_members" -> {
					if (byDefaultRole(access, "manage_members")) {
						inheritMembers = bool(v);
					}
				}
				case "enabled_module_names" -> {
					if (byDefaultRole(access, "select_project_modules")) {
						// enabled_module_names=: an array, else no module
						// (replace: the modules kept in their order, then the new ones)
						List<String> names = v instanceof Collection<?> ? list(v).stream().filter(x -> !x.isBlank()).toList() : List.of();
						List<String> current = modules;
						List<String> kept = new ArrayList<>(current.stream().filter(names::contains).toList());
						names.stream().filter(x -> !current.contains(x)).forEach(kept::add);
						modules = kept;
					}
				}
				case "tracker_ids" -> trackers = sortedTrackers(projectSettings.existingIds(list(v), "select id from trackers where id = ?"));
				case "issue_custom_field_ids" -> issueCustomFields = projectSettings.existingIds(list(v),
						"select id from custom_fields where id = ? and type = 'IssueCustomField'");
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
				default -> {
					// not a safe attribute (or not on create)
				}
			}
		}
		// validations
		ValidationException.Collector c = new ValidationException.Collector();
		for (CustomField cf : projectFields) {
			String v = custom.get(cf.id());
			boolean blank = v == null || v.isBlank();
			if (blank && cf.isRequired()) {
				c.add("custom_field_values." + cf.id(), "error.blank");
			} else if (!blank && "list".equals(cf.fieldFormat()) && !cf.possibleValues().contains(v)) {
				c.add("custom_field_values." + cf.id(), "error.inclusion");
			}
		}
		if (name == null || name.isBlank()) {
			c.add("name", "error.blank");
		}
		if (identifier == null || identifier.isBlank()) {
			c.add("identifier", "error.blank");
		} else if (db.queryOne(PreparedSql.of("select id from projects where binary identifier = binary ?", identifier), r -> r.getLong(1))
				.isPresent()) {
			c.add("identifier", "error.taken");
		}
		if (chars(name) > 255) {
			c.add("name", "error.tooLong");
		}
		if (chars(homepage) > 255) {
			c.add("homepage", "error.tooLong");
		}
		if (chars(identifier) > IDENTIFIER_MAX_LENGTH) {
			c.add("identifier", "error.tooLong");
		}
		if (identifier != null && !IDENTIFIER.matcher(identifier).matches()) {
			c.add("identifier", "error.invalid");
		}
		if (RESERVED.contains(identifier)) {
			c.add("identifier", "error.exclusion");
		}
		if (unallowedParent) {
			c.add("parent_id", "error.invalid");
		} else if (parentId != null && !new ProjectRepository(db).findById(parentId).map(Project::active).orElse(false)) {
			c.add("parent_id", "error.invalid");
		}
		c.throwIfAny();

		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		Long parent = parentId;
		String n = name;
		String d = description;
		String h = homepage;
		String ident = identifier;
		boolean pub = isPublic;
		boolean inherit = inheritMembers;
		List<String> mods = modules;
		List<Long> trk = trackers;
		List<Long> icf = issueCustomFields;
		boolean admin = access.admin();
		Optional<Role> defaultRole = admin ? Optional.empty() : defaultMemberRole();
		return db.inTransaction(tx -> {
			int lft = targetLft(tx, parent, n);
			tx.update(PreparedSql.of("update projects set lft = case when lft >= ? then lft + 2 else lft end,"
					+ " rgt = case when rgt >= ? then rgt + 2 else rgt end where lft >= ? or rgt >= ?", lft, lft, lft, lft));
			long id = tx.insertAndGetKey(PreparedSql.of("insert into projects (name, description, homepage, is_public, parent_id, created_on,"
					+ " updated_on, identifier, status, lft, rgt, inherit_members) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", n, s(d), s(h), pub,
					ProjectSettingsService.l(parent), now, now, ident, AccessControl.PROJECT_ACTIVE, lft, lft + 1, inherit));
			for (String m : mods) {
				tx.insertAndGetKey(PreparedSql.of("insert into enabled_modules (project_id, name) values (?, ?)", id, m));
				if (m.equals("wiki")) {
					// EnabledModule#module_enabled: Wiki.create_default
					tx.insertAndGetKey(PreparedSql.of("insert into wikis (project_id, start_page, status) values (?, ?, ?)", id, "Wiki", 1));
				}
			}
			for (long t : trk) {
				tx.update(PreparedSql.of("insert into projects_trackers (project_id, tracker_id) values (?, ?)", id, t));
			}
			for (long f : icf) {
				tx.update(PreparedSql.of("insert into custom_fields_projects (custom_field_id, project_id) values (?, ?)", f, id));
			}
			for (CustomField cf : projectFields) {
				tx.insertAndGetKey(PreparedSql.of("insert into custom_values (customized_type, customized_id, custom_field_id, `value`)"
						+ " values (?, ?, ?, ?)", "Project", id, cf.id(), s(custom.get(cf.id()))));
			}
			if (parent != null && inherit) {
				// after_save :update_inherited_members (inherit_members changed), then :remove_inherited_member_roles,
				// :add_inherited_member_roles (the parent changed): the members are created, removed, created again
				projectSettings.addInheritedMemberRoles(tx, id, now);
				projectSettings.removeInheritedMemberRoles(tx, id);
				projectSettings.addInheritedMemberRoles(tx, id, now);
			}
			if (defaultRole.isPresent() && tx.queryOne(PreparedSql.of("select id from members where project_id = ? and user_id = ?", id,
					user.id()), r -> r.getLong(1)).isEmpty()) {
				// add_default_member
				long memberId = Memberships.insertMember(tx, id, user.id(), now);
				Memberships.createMemberRole(tx, memberId, defaultRole.get().id(), null, now);
			}
			return id;
		});
	}

	private List<Long> sortedTrackers(List<Long> ids) {
		return masters.trackers().stream().map(t -> t.id()).filter(ids::contains).toList();
	}

	/** {@code ProjectNestedSet#target_lft}: after the siblings whose name sorts first, else first under the parent (or 1). */
	static int targetLft(SqlOperations tx, Long parentId, String name) {
		Integer siblingsRgt = (parentId == null
				? tx.queryOne(PreparedSql.of("select max(rgt) from projects where parent_id is null and name < ?", name), r -> r.getNullableInt(1))
				: tx.queryOne(PreparedSql.of("select max(rgt) from projects where parent_id = ? and name < ?", parentId, name),
						r -> r.getNullableInt(1))).orElse(null);
		if (siblingsRgt != null) {
			return siblingsRgt + 1;
		}
		if (parentId != null) {
			return tx.queryOne(PreparedSql.of("select lft from projects where id = ?", parentId), r -> r.getInt(1)).orElseThrow() + 1;
		}
		return 1;
	}

	/** Ruby's {@code String#succ}. */
	static String succ(String s) {
		if (s.isEmpty()) {
			return s;
		}
		char[] c = s.toCharArray();
		boolean alnum = false;
		for (char ch : c) {
			alnum |= alnum(ch);
		}
		if (!alnum) {
			c[c.length - 1]++;
			return new String(c);
		}
		int last = -1;
		for (int i = c.length - 1; i >= 0; i--) {
			char ch = c[i];
			if (!alnum(ch)) {
				continue;
			}
			last = i;
			if (ch == 'z') {
				c[i] = 'a';
			} else if (ch == 'Z') {
				c[i] = 'A';
			} else if (ch == '9') {
				c[i] = '0';
			} else {
				c[i]++;
				return new String(c);
			}
		}
		char first = c[last] == '0' ? '1' : c[last];
		return new String(c, 0, last) + first + new String(c, last, c.length - last);
	}

	private static boolean alnum(char ch) {
		return ch >= 'a' && ch <= 'z' || ch >= 'A' && ch <= 'Z' || ch >= '0' && ch <= '9';
	}
}
