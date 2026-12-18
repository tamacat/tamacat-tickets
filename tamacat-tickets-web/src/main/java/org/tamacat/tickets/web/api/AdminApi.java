/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonValue;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.admin.Attrs;
import org.tamacat.tickets.admin.CustomFieldAdmin;
import org.tamacat.tickets.admin.EnumerationAdmin;
import org.tamacat.tickets.admin.GroupAdmin;
import org.tamacat.tickets.admin.IssueStatusAdmin;
import org.tamacat.tickets.admin.Lookups;
import org.tamacat.tickets.admin.RoleAdmin;
import org.tamacat.tickets.admin.SettingAdmin;
import org.tamacat.tickets.admin.TrackerAdmin;
import org.tamacat.tickets.admin.UserAdmin;
import org.tamacat.tickets.admin.WorkflowAdmin;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.issue.RailsTimeZones;
import org.tamacat.tickets.master.Masters.Tracker;
import org.tamacat.tickets.permission.PermissionCatalog.Permission;
import org.tamacat.tickets.user.AccountService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.web.WebSession;

/**
 * Administration (T-301), administrators only, with Redmine's parameter names. Records are
 * written by their component names ({@link AdminJson}). Creating, updating and deleting roles,
 * users and groups, and saving the settings, need sudo mode ({@code password} in the body when
 * it is not active; 403 {@code error.sudoRequired}).
 *
 * <pre>
 * GET  /api/admin                                    {"sudo": bool}
 * /api/admin/issue_statuses[/{id}]                   GET POST {issue_status} PUT DELETE; POST .../update_issue_done_ratio
 * /api/admin/trackers[/{id}|/new?copy=]              GET POST {tracker, copy_workflow_from} PUT DELETE
 * /api/admin/trackers/fields                         GET PUT {trackers: {id: {core_fields, custom_field_ids}}}
 * /api/admin/roles[/{id}|/new?copy=]                 GET POST {role, copy_workflow_from} PUT DELETE   (sudo)
 * /api/admin/roles/permissions                       GET PUT {permissions: {roleId: [names]}}
 * /api/admin/workflows?tracker_id=&amp;role_id=&amp;used_statuses_only=   GET PUT {tracker_id, role_id, transitions}
 * /api/admin/workflows/permissions?...               GET PUT {tracker_id, role_id, permissions}
 * /api/admin/workflows/copy                          POST {source_tracker_id, source_role_id, target_tracker_ids, target_role_ids}
 * /api/admin/enumerations[/{id}]?type=               GET POST {type, enumeration} PUT DELETE?reassign_to_id=
 * /api/admin/custom_fields[/{id}]                    GET POST {type, custom_field, copy_from} PUT DELETE
 * /api/admin/custom_fields/{id}/enumerations[/{v}]   GET POST {custom_field_enumeration} PUT {custom_field_enumerations} DELETE?reassign_to_id=
 * /api/admin/users[/{id}]?status=&amp;name=&amp;group_id=    GET POST {user, pref} PUT DELETE   (sudo); PUT /{id}/status {status}
 *                                                    POST /{id}/twofa/deactivate (another user's, T-305)
 *                                                    POST /{id}/passkeys/delete {password} all passkeys of the user (sudo, T-403)
 * /api/admin/auth_sources[/{id}]                    GET POST {auth_source} PUT DELETE (sudo); POST /{id}/test_connection;
 *                                                    GET /autocomplete?term= (LDAP users for the new user form, T-404)
 * /api/admin/groups[/{id}]                           GET POST {group} PUT DELETE (sudo); POST /{id}/users {user_ids}; DELETE /{id}/users/{u}
 * /api/admin/settings                                GET PUT {settings: {...}} (sudo); GET also has mail {delivery, queued, failed}
 * /api/admin/test_email                              POST: a test mail to the administrator now (T-303)
 * /api/admin/projects?status=&amp;name=                  GET (T-302; status default 1, "" any)
 * /api/admin/audit?login=&amp;action=&amp;category=&amp;result=&amp;from=&amp;to=&amp;offset=&amp;limit=   GET the audit log, newest first (T-307)
 * /api/admin/info                                    GET the status: versions, schema, checks, storage, mail queue, audit log (T-307)
 * /api/admin/mail_queue/{id}/retry                   POST a failed mail queued again; DELETE /api/admin/mail_queue/{id}
 * </pre>
 * Every change (POST, PUT, DELETE) is recorded in the audit log ({@link #auditedChanges()}).
 * <pre>
 * </pre>
 */
@WebServlet(urlPatterns = { "/api/admin", "/api/admin/*" })
public class AdminApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	private UserAccount admin(HttpServletRequest req) {
		UserAccount user = user(req);
		Attrs.requireAdmin(user);
		return user;
	}

	@Override
	protected String auditedChanges() {
		return org.tamacat.tickets.audit.AuditLog.ADMIN;
	}

	/** An ISO-8601 instant parameter, or null. */
	private static java.time.Instant instant(String s) {
		if (s == null || s.isBlank()) {
			return null;
		}
		try {
			return java.time.Instant.parse(s);
		} catch (java.time.format.DateTimeParseException e) {
			throw new BadRequestException("bad time: " + s);
		}
	}

	private static int intParam(String s, int defaultValue) {
		if (s == null || s.isBlank()) {
			return defaultValue;
		}
		try {
			return Integer.parseInt(s.strip());
		} catch (NumberFormatException e) {
			throw new BadRequestException("bad number: " + s);
		}
	}

	private static NotFoundException notFound(HttpServletRequest req) {
		return new NotFoundException(req.getRequestURI());
	}

	private static void ok(HttpServletResponse res) throws IOException {
		ApiSupport.ok(res, Json.createObjectBuilder().add("ok", true).build());
	}

	/** LDAP off (the default, T-404): the auth sources do not exist for the API (no directory is contacted). */
	private void ldapGuard(HttpServletRequest req, String[] seg) {
		if (seg.length > 0 && seg[0].equals("auth_sources") && !app().ldapEnabled()) {
			throw notFound(req);
		}
	}

	/** The user's attributes; with LDAP off, the authentication mode is not changed. */
	private Map<String, Object> userParams(JsonObject body) {
		Map<String, Object> user = params(body, "user");
		if (!app().ldapEnabled()) {
			user.remove("auth_source_id");
		}
		return user;
	}

	private org.tamacat.tickets.admin.AuthSourceAdmin authSourceAdmin() {
		return new org.tamacat.tickets.admin.AuthSourceAdmin(app().db(), app().authSources());
	}

	/**
	 * {@code GET /auth_sources}: the LDAP sources with their user counts; {@code /auth_sources/{id}}
	 * one (the account password never, only whether there is one); {@code /auth_sources/autocomplete?term=}
	 * users found in the searchable sources (Redmine's autocomplete_for_new_user, for the new user form).
	 */
	private void getAuthSources(HttpServletRequest req, HttpServletResponse res, String[] seg) throws IOException {
		org.tamacat.tickets.authsource.AuthSourceRepository repo = app().authSources();
		if (seg.length == 1) {
			List<Map<String, Object>> list = new java.util.ArrayList<>();
			for (org.tamacat.tickets.authsource.AuthSource a : repo.list()) {
				Map<String, Object> m = new LinkedHashMap<>();
				m.put("id", a.id());
				m.put("name", a.name());
				m.put("host", a.host());
				m.put("port", a.port());
				m.put("ldapMode", a.ldapMode());
				m.put("ontheflyRegister", a.ontheflyRegister());
				m.put("users", repo.userCount(a.id()));
				list.add(m);
			}
			json(res, Map.of("authSources", list, "sudo", WebSession.sudoActive(req, app().clock().instant())));
			return;
		}
		if (seg.length == 2 && seg[1].equals("autocomplete")) {
			List<Map<String, Object>> found = new java.util.ArrayList<>();
			for (org.tamacat.tickets.authsource.AuthSource a : repo.list()) {
				try {
					for (var u : org.tamacat.tickets.authsource.LdapClient.search(a, req.getParameter("term"))) {
						Map<String, Object> m = new LinkedHashMap<>();
						m.put("login", nz(u.login()));
						m.put("firstname", nz(u.firstname()));
						m.put("lastname", nz(u.lastname()));
						m.put("mail", nz(u.mail()));
						m.put("authSourceId", a.id());
						found.add(m);
					}
				} catch (org.tamacat.tickets.authsource.AuthSourceException e) {
					org.slf4j.LoggerFactory.getLogger(AdminApi.class).error("Error while searching users in {}: {}", a.name(), e.getMessage());
				}
			}
			json(res, Map.of("users", found));
			return;
		}
		if (seg.length != 2) {
			throw notFound(req);
		}
		if (seg[1].equals("new")) {
			json(res, Map.of("sudo", WebSession.sudoActive(req, app().clock().instant())));
			return;
		}
		org.tamacat.tickets.authsource.AuthSource a = authSourceAdmin().find(id(seg[1]));
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("id", a.id());
		m.put("name", a.name());
		m.put("host", a.host());
		m.put("port", a.port());
		m.put("ldapMode", a.ldapMode());
		m.put("account", nz(a.account()));
		m.put("hasAccountPassword", a.accountPassword() == null || !a.accountPassword().isEmpty());
		m.put("baseDn", nz(a.baseDn()));
		m.put("attrLogin", nz(a.attrLogin()));
		m.put("attrFirstname", nz(a.attrFirstname()));
		m.put("attrLastname", nz(a.attrLastname()));
		m.put("attrMail", nz(a.attrMail()));
		m.put("ontheflyRegister", a.ontheflyRegister());
		m.put("filter", nz(a.filter()));
		m.put("timeout", a.timeout() == null ? "" : String.valueOf(a.timeout()));
		m.put("users", repo.userCount(a.id()));
		json(res, Map.of("authSource", m, "sudo", WebSession.sudoActive(req, app().clock().instant())));
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}

	private static void created(HttpServletResponse res, long id) throws IOException {
		ApiSupport.write(res, HttpServletResponse.SC_CREATED, Json.createObjectBuilder().add("id", id).build());
	}

	private static void json(HttpServletResponse res, Map<String, ?> m) throws IOException {
		ApiSupport.ok(res, (JsonObject) AdminJson.of(m));
	}

	private boolean sudo(HttpServletRequest req, HttpServletResponse res, UserAccount user, JsonObject body) throws IOException {
		return sudo(req, res, user, ApiSupport.str(body, "password"));
	}

	private static Map<String, Object> params(JsonObject body, String key) {
		JsonValue v = body.get(key);
		return v instanceof JsonObject o ? IssuesApi.params(o) : new LinkedHashMap<>();
	}

	@SuppressWarnings("unchecked")
	private static <T> T cast(Object o) {
		return (T) o;
	}

	private static Long longParam(String v) {
		Integer i = Attrs.asInteger(v);
		return i == null || i <= 0 ? null : i.longValue();
	}

	/** Ids from repeated or comma-separated query parameters. */
	private static List<Long> idParams(HttpServletRequest req, String name) {
		List<String> raw = new ArrayList<>();
		String[] values = req.getParameterValues(name);
		if (values != null) {
			for (String v : values) {
				raw.addAll(List.of(v.split(",")));
			}
		}
		return new Attrs(Map.of("ids", raw)).ids("ids").stream().filter(x -> x > 0).distinct().toList();
	}

	private static List<Long> ids(JsonObject body, String key) {
		Object v = IssuesApi.params(body).get(key);
		List<Object> l = v instanceof List<?> x ? cast(x) : v == null || "".equals(v) ? List.of() : List.of(v);
		return new Attrs(Map.of("ids", l)).ids("ids").stream().filter(x -> x > 0).distinct().toList();
	}

	// ---- GET -------------------------------------------------------------------------------------

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		admin(req);
		String[] seg = segments(req);
		ldapGuard(req, seg);
		if (seg.length == 0) {
			ApiSupport.ok(res, Json.createObjectBuilder().add("sudo", WebSession.sudoActive(req, app().clock().instant())).build());
			return;
		}
		switch (seg[0]) {
		case "issue_statuses" -> getStatuses(req, res, seg);
		case "trackers" -> getTrackers(req, res, seg);
		case "roles" -> getRoles(req, res, seg);
		case "workflows" -> getWorkflows(req, res, seg);
		case "enumerations" -> getEnumerations(req, res, seg);
		case "custom_fields" -> getCustomFields(req, res, seg);
		case "users" -> getUsers(req, res, seg);
		case "groups" -> getGroups(req, res, seg);
		case "auth_sources" -> getAuthSources(req, res, seg);
		case "projects" -> {
			if (seg.length != 1) {
				throw notFound(req);
			}
			String status = req.getParameter("status");
			Integer st = status == null ? Integer.valueOf(1) : status.isBlank() ? null : Attrs.asInteger(status);
			json(res, Map.of("projects", new Lookups(app().db()).adminProjects(st, req.getParameter("name"))));
		}
		case "audit" -> {
			if (seg.length != 1) {
				throw notFound(req);
			}
			org.tamacat.tickets.audit.AuditLog.Page page = app().audit().search(new org.tamacat.tickets.audit.AuditLog.Query(
					req.getParameter("login"), req.getParameter("category"), req.getParameter("action"), req.getParameter("result"),
					instant(req.getParameter("from")), instant(req.getParameter("to")), intParam(req.getParameter("offset"), 0),
					intParam(req.getParameter("limit"), 50)));
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("persistent", app().audit().persistent());
			m.put("total", page.total());
			m.put("entries", page.entries());
			json(res, m);
		}
		case "info" -> {
			if (seg.length != 1) {
				throw notFound(req);
			}
			json(res, new AdminInfo(app()).info());
		}
		case "settings" -> {
			if (seg.length != 1) {
				throw notFound(req);
			}
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("catalog", SettingAdmin.catalog().values());
			m.put("values", new SettingAdmin(app().db(), app().clock()).values());
			m.put("sudo", WebSession.sudoActive(req, app().clock().instant()));
			org.tamacat.tickets.mail.MailQueue.Stats q = app().notifier().queue().stats();
			m.put("mail", Map.of("delivery", app().mailSender().delivery(), "queued", q.queued(), "failed", q.failed()));
			json(res, m);
		}
		default -> throw notFound(req);
		}
	}

	/**
	 * {@code POST /api/admin/test_email}: Redmine's {@code AdminController#test_email}, sent now to
	 * the administrator; {@code {ok, to}} or {@code {ok: false, error}} with the delivery error.
	 */
	private void testEmail(HttpServletResponse res, UserAccount user) throws IOException {
		java.util.Optional<org.tamacat.tickets.mail.MailMessage> m = app().notifier().testEmail(user);
		if (m.isEmpty()) {
			throw org.tamacat.tickets.common.ValidationException.of("base", "error.mail.noAddress");
		}
		try {
			app().mailSender().send(m.get(), app().clock().instant());
			ApiSupport.ok(res, Json.createObjectBuilder().add("ok", true).add("to", String.join(", ", m.get().to())).build());
		} catch (jakarta.mail.MessagingException | RuntimeException e) {
			org.slf4j.LoggerFactory.getLogger(AdminApi.class).warn("Test email failed", e);
			ApiSupport.ok(res, Json.createObjectBuilder().add("ok", false).add("error", String.valueOf(e.getMessage())).build());
		}
	}

	private IssueStatusAdmin statuses() {
		return new IssueStatusAdmin(app().db(), app().settings());
	}

	private void getStatuses(HttpServletRequest req, HttpServletResponse res, String[] seg) throws IOException {
		Map<String, Object> m = new LinkedHashMap<>();
		if (seg.length == 1) {
			m.put("statuses", statuses().list());
			m.put("doneRatioByStatus", "issue_status".equals(app().settings().raw("issue_done_ratio").orElse("issue_field")));
		} else if (seg.length == 2) {
			m.put("status", statuses().find(id(seg[1])));
		} else {
			throw notFound(req);
		}
		json(res, m);
	}

	private static Map<String, Object> tracker(Tracker t) {
		Map<String, Object> m = new LinkedHashMap<>(AdminJson.record(t).build());
		m.put("disabledCoreFields", t.disabledCoreFields());
		return m;
	}

	private void getTrackers(HttpServletRequest req, HttpServletResponse res, String[] seg) throws IOException {
		TrackerAdmin s = new TrackerAdmin(app().db());
		Map<String, Object> m = new LinkedHashMap<>();
		if (seg.length == 1) {
			m.put("trackers", s.list().stream().map(AdminApi::tracker).toList());
			json(res, m);
			return;
		}
		if (seg.length != 2) {
			throw notFound(req);
		}
		m.put("trackers", s.list().stream().map(AdminApi::tracker).toList());
		m.put("coreFields", Tracker.CORE_FIELDS);
		m.put("customFields", new CustomFieldAdmin(app().db(), app().settings()).list().stream()
				.filter(f -> f.type().equals("IssueCustomField")).toList());
		if (seg[1].equals("fields")) {
			Map<Long, List<Long>> byTracker = new LinkedHashMap<>();
			s.list().forEach(t -> byTracker.put(t.id(), s.detail(t.id()).customFieldIds()));
			m.put("customFieldIds", byTracker);
			json(res, m);
			return;
		}
		TrackerAdmin.Detail d = seg[1].equals("new") ? s.newTracker(longParam(req.getParameter("copy"))) : s.detail(id(seg[1]));
		m.put("tracker", tracker(d.tracker()));
		m.put("customFieldIds", d.customFieldIds());
		m.put("projectIds", d.projectIds());
		m.put("statuses", statuses().list());
		m.put("projects", new Lookups(app().db()).projects());
		json(res, m);
	}

	private void getRoles(HttpServletRequest req, HttpServletResponse res, String[] seg) throws IOException {
		RoleAdmin s = new RoleAdmin(app().db());
		Map<String, Object> m = new LinkedHashMap<>();
		List<RoleAdmin.RoleRow> roles = s.list();
		m.put("roles", roles);
		if (seg.length == 1) {
			json(res, m);
			return;
		}
		if (seg.length != 2) {
			throw notFound(req);
		}
		if (seg[1].equals("permissions")) {
			m.put("permissions", RoleAdmin.setablePermissions(0));
			Map<Long, List<String>> setable = new LinkedHashMap<>();
			roles.forEach(r -> setable.put(r.id(), RoleAdmin.setablePermissions(r.builtin()).stream().map(Permission::name).toList()));
			m.put("setable", setable);
			json(res, m);
			return;
		}
		RoleAdmin.RoleRow role = seg[1].equals("new") ? s.newRole(longParam(req.getParameter("copy"))) : s.find(id(seg[1]));
		m.put("role", role);
		m.put("permissions", RoleAdmin.setablePermissions(role.builtin()));
		m.put("trackers", new TrackerAdmin(app().db()).list());
		m.put("activities", new EnumerationAdmin(app().db()).list("TimeEntryActivity"));
		m.put("issuesVisibility", RoleAdmin.ISSUES_VISIBILITY);
		m.put("usersVisibility", RoleAdmin.USERS_VISIBILITY);
		m.put("timeEntriesVisibility", RoleAdmin.TIME_ENTRIES_VISIBILITY);
		json(res, m);
	}

	private void getWorkflows(HttpServletRequest req, HttpServletResponse res, String[] seg) throws IOException {
		WorkflowAdmin s = new WorkflowAdmin(app().db());
		List<Long> trackers = idParams(req, "tracker_id");
		List<Long> roles = idParams(req, "role_id");
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("trackers", new TrackerAdmin(app().db()).list().stream().map(AdminApi::tracker).toList());
		m.put("roles", s.workflowRoles());
		m.put("statuses", statuses().list());
		if (seg.length == 1) {
			boolean used = !"0".equals(req.getParameter("used_statuses_only"));
			m.put("counts", s.counts());
			m.put("statusIds", s.statusIds(trackers, used));
			m.put("transitions", s.transitions(trackers, roles));
		} else if (seg.length == 2 && seg[1].equals("permissions")) {
			boolean used = !"0".equals(req.getParameter("used_statuses_only"));
			m.put("statusIds", s.statusIds(trackers, used));
			m.put("rules", s.rulesByStatusId(trackers, roles));
			m.put("coreFields", List.of("project_id", "tracker_id", "subject", "priority_id", "is_private", "assigned_to_id", "category_id",
					"fixed_version_id", "parent_issue_id", "start_date", "due_date", "estimated_hours", "done_ratio", "description"));
			m.put("customFields", new CustomFieldAdmin(app().db(), app().settings()).list().stream()
					.filter(f -> f.type().equals("IssueCustomField") && f.trackerIds().stream().anyMatch(trackers::contains)).toList());
		} else {
			throw notFound(req);
		}
		json(res, m);
	}

	private void getEnumerations(HttpServletRequest req, HttpServletResponse res, String[] seg) throws IOException {
		EnumerationAdmin s = new EnumerationAdmin(app().db());
		Map<String, Object> m = new LinkedHashMap<>();
		if (seg.length == 1) {
			Map<String, Object> byType = new LinkedHashMap<>();
			EnumerationAdmin.TYPES.forEach(t -> byType.put(t, s.list(t)));
			m.put("types", byType);
		} else if (seg.length == 2) {
			EnumerationAdmin.Enumeration e = s.find(id(seg[1]));
			m.put("enumeration", e);
			m.put("objectsCount", s.objectsCount(e.id()));
			m.put("others", s.list(e.type()).stream().filter(x -> x.id() != e.id()).toList());
		} else {
			throw notFound(req);
		}
		json(res, m);
	}

	private void getCustomFields(HttpServletRequest req, HttpServletResponse res, String[] seg) throws IOException {
		CustomFieldAdmin s = new CustomFieldAdmin(app().db(), app().settings());
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("types", CustomFieldAdmin.TYPES);
		m.put("formats", CustomFieldAdmin.FORMATS);
		if (seg.length == 1) {
			m.put("customFields", s.list());
			json(res, m);
			return;
		}
		if (seg.length == 3 && seg[2].equals("enumerations")) {
			m.put("customField", s.find(id(seg[1])));
			m.put("enumerations", s.enumerations(id(seg[1])));
			json(res, m);
			return;
		}
		if (seg.length != 2) {
			throw notFound(req);
		}
		if (!seg[1].equals("new")) {
			m.put("customField", s.find(id(seg[1])));
			m.put("enumerations", s.enumerations(id(seg[1])));
		} else if (longParam(req.getParameter("copy")) != null) {
			m.put("copy", s.find(longParam(req.getParameter("copy"))));
		}
		m.put("trackers", new TrackerAdmin(app().db()).list());
		m.put("roles", new RoleAdmin(app().db()).list().stream().filter(r -> r.builtin() == 0).toList());
		m.put("projects", new Lookups(app().db()).projects());
		m.put("progressbarInterval", app().settings().raw("issue_done_ratio_interval").orElse("10"));
		json(res, m);
	}

	private UserAdmin users() {
		return new UserAdmin(app().db(), app().settings(), app().clock());
	}

	private GroupAdmin groups() {
		return new GroupAdmin(app().db(), app().clock());
	}

	private void getUsers(HttpServletRequest req, HttpServletResponse res, String[] seg) throws IOException {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("groups", groups().list().stream().filter(g -> !g.builtin()).toList());
		if (seg.length == 1) {
			String status = req.getParameter("status");
			Integer st = status == null ? Integer.valueOf(UserAdmin.STATUS_ACTIVE) : status.isBlank() ? null : Attrs.asInteger(status);
			m.put("users", users().list(st, req.getParameter("name"), longParam(req.getParameter("group_id"))));
		} else if (seg.length == 2) {
			if (!seg[1].equals("new")) {
				long id = id(seg[1]);
				m.put("user", users().find(id));
				m.put("pref", new AccountService(app().db(), app().settings(), app().clock()).load(id));
				m.put("passkeys", app().passkeys().count(id));
			} else {
				// UsersController#new: the language and notification option of the settings
				Map<String, Object> values = new SettingAdmin(app().db(), app().clock()).values();
				m.put("defaults", Map.of("language", String.valueOf(values.getOrDefault("default_language", "en")), "mailNotification",
						String.valueOf(values.getOrDefault("default_notification_option", "only_my_events"))));
			}
			m.put("timeZones", RailsTimeZones.names());
			m.put("autoWatchOptions", AccountService.AUTO_WATCH_ON);
			m.put("passwordMinLength", app().settings().passwordMinLength());
			m.put("twofaEnabled", app().twofa().enabled());
			// the LDAP sources a user may sign in with (T-404)
			m.put("authSources", !app().ldapEnabled() ? List.of() : app().authSources().list().stream().map(a -> Map.of("id", a.id(), "name", a.name())).toList());
			m.put("passkeysEnabled", app().passkeys().enabled());
		} else {
			throw notFound(req);
		}
		m.put("mailNotifications", AccountService.MAIL_NOTIFICATIONS);
		json(res, m);
	}

	private void getGroups(HttpServletRequest req, HttpServletResponse res, String[] seg) throws IOException {
		Map<String, Object> m = new LinkedHashMap<>();
		if (seg.length == 1) {
			m.put("groups", groups().list());
		} else if (seg.length == 2) {
			GroupAdmin.Group g = groups().find(id(seg[1]));
			m.put("group", g);
			org.tamacat.tickets.user.UserNames names = org.tamacat.tickets.user.UserNames.of(app().db());
			m.put("users", g.builtin() ? List.of() : named(users().list(null, null, g.id()), names));
			m.put("available", named(users().list(UserAdmin.STATUS_ACTIVE, null, null).stream().filter(u -> !g.userIds().contains(u.id())).toList(),
					names));
		} else {
			throw notFound(req);
		}
		json(res, m);
	}

	/** The id, login and name ({@code user_format}) of users, sorted by name. */
	private static List<Map<String, Object>> named(List<UserAdmin.User> users, org.tamacat.tickets.user.UserNames names) {
		return users.stream().map(u -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("id", u.id());
			m.put("login", nz(u.login()));
			m.put("name", names.name(u.firstname(), u.lastname(), u.login()));
			return m;
		}).sorted(java.util.Comparator.comparing((Map<String, Object> m) -> ((String) m.get("name")).toLowerCase(java.util.Locale.ROOT))
				.thenComparingLong(m -> (Long) m.get("id"))).toList();
	}

	// ---- POST ------------------------------------------------------------------------------------

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = admin(req);
		String[] seg = segments(req);
		ldapGuard(req, seg);
		JsonObject body = ApiSupport.readOptionalObject(req);
		if (seg.length == 0) {
			throw notFound(req);
		}
		switch (seg[0] + "/" + seg.length) {
		case "issue_statuses/1" -> created(res, statuses().create(params(body, "issue_status")));
		case "issue_statuses/2" -> {
			if (!seg[1].equals("update_issue_done_ratio")) {
				throw notFound(req);
			}
			ApiSupport.ok(res, Json.createObjectBuilder().add("ok", statuses().updateIssueDoneRatios()).build());
		}
		case "trackers/1" -> created(res, new TrackerAdmin(app().db()).create(params(body, "tracker"),
				longParam(ApiSupport.str(body, "copy_workflow_from"))));
		case "roles/1" -> {
			if (sudo(req, res, user, body)) {
				created(res, new RoleAdmin(app().db()).create(params(body, "role"), longParam(ApiSupport.str(body, "copy_workflow_from"))));
			}
		}
		case "workflows/2" -> {
			if (!seg[1].equals("copy")) {
				throw notFound(req);
			}
			Long st = longParam(ApiSupport.str(body, "source_tracker_id"));
			Long sr = longParam(ApiSupport.str(body, "source_role_id"));
			List<Long> tt = ids(body, "target_tracker_ids");
			List<Long> tr = ids(body, "target_role_ids");
			if (st == null && sr == null) {
				throw ValidationException.of("source_tracker_id", "error.workflow.copySource");
			}
			if (tt.isEmpty() || tr.isEmpty()) {
				throw ValidationException.of("target_tracker_ids", "error.workflow.copyTarget");
			}
			new WorkflowAdmin(app().db()).copy(st, sr, tt, tr);
			ok(res);
		}
		case "enumerations/1" -> created(res, new EnumerationAdmin(app().db()).create(type(body, EnumerationAdmin.TYPES),
				params(body, "enumeration")));
		case "custom_fields/1" -> created(res, new CustomFieldAdmin(app().db(), app().settings()).create(type(body, CustomFieldAdmin.TYPES),
				params(body, "custom_field"), longParam(ApiSupport.str(body, "copy_from"))));
		case "custom_fields/3" -> {
			if (!seg[2].equals("enumerations")) {
				throw notFound(req);
			}
			created(res, new CustomFieldAdmin(app().db(), app().settings()).createEnumeration(id(seg[1]),
					params(body, "custom_field_enumeration")));
		}
		case "test_email/1" -> testEmail(res, user);
		case "mail_queue/3" -> {
			if (!seg[2].equals("retry") || !app().notifier().queue().retry(id(seg[1]), app().clock().instant())) {
				throw notFound(req);
			}
			app().sendQueuedMails();
			ok(res);
		}
		case "auth_sources/1" -> created(res, authSourceAdmin().create(params(body, "auth_source")));
		case "auth_sources/3" -> {
			// POST /auth_sources/{id}/test_connection: {ok} or {ok: false, error} (Redmine's flash)
			if (!seg[2].equals("test_connection")) {
				throw notFound(req);
			}
			org.tamacat.tickets.authsource.AuthSource a = authSourceAdmin().find(id(seg[1]));
			try {
				org.tamacat.tickets.authsource.LdapClient.testConnection(a);
				ApiSupport.ok(res, Json.createObjectBuilder().add("ok", true).build());
			} catch (org.tamacat.tickets.authsource.AuthSourceException e) {
				ApiSupport.ok(res, Json.createObjectBuilder().add("ok", false).add("error", e.getMessage()).build());
			}
		}
		case "users/1" -> {
			if (sudo(req, res, user, body)) {
				created(res, users().create(userParams(body), params(body, "pref")));
			}
		}
		case "groups/1" -> {
			if (sudo(req, res, user, body)) {
				created(res, groups().create(params(body, "group")));
			}
		}
		case "users/4" -> {
			if (seg[2].equals("passkeys") && seg[3].equals("delete")) {
				// a user who lost the passkeys signs in with the password again (T-403)
				long target = id(seg[1]);
				users().find(target);
				if (!app().passkeys().enabled()) {
					throw new org.tamacat.tickets.common.ConflictException("error.passkey.disabled");
				}
				if (sudo(req, res, user, body)) {
					int n = app().passkeys().deleteAll(target);
					org.tamacat.tickets.audit.AuditEvents.add(org.tamacat.tickets.audit.AuditLog.AUTH, "passkey.reset", "user", target,
							java.util.Map.of("deleted", n));
					ApiSupport.ok(res, Json.createObjectBuilder().add("deleted", n).build());
				}
				return;
			}
			// POST /users/{id}/twofa/deactivate: Redmine's admin_deactivate (T-305)
			if (!seg[2].equals("twofa") || !seg[3].equals("deactivate")) {
				throw notFound(req);
			}
			if (!app().twofa().enabled()) {
				throw new org.tamacat.tickets.common.ForbiddenException();
			}
			if (!app().twofa().adminDeactivate(user.id(), id(seg[1]), WebSession.clientIp(req))) {
				throw notFound(req);
			}
			ApiSupport.ok(res, Json.createObjectBuilder().build());
		}
		case "groups/3" -> {
			if (!seg[2].equals("users")) {
				throw notFound(req);
			}
			if (sudo(req, res, user, body)) {
				List<Long> added = groups().addUsers(id(seg[1]), ids(body, "user_ids").stream().map(String::valueOf).toList());
				ApiSupport.ok(res, Json.createObjectBuilder().add("added", AdminJson.of(added)).build());
			}
		}
		default -> throw notFound(req);
		}
	}

	private static String type(JsonObject body, List<String> types) {
		String t = ApiSupport.str(body, "type");
		if (t == null || !types.contains(t)) {
			throw new NotFoundException("type " + t);
		}
		return t;
	}

	// ---- PUT -------------------------------------------------------------------------------------

	@Override
	protected void doPut(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = admin(req);
		String[] seg = segments(req);
		ldapGuard(req, seg);
		JsonObject body = ApiSupport.readOptionalObject(req);
		if (seg.length == 0) {
			throw notFound(req);
		}
		String key = seg[0] + "/" + (seg.length == 2 && !seg[1].matches("\\d+") ? seg[1] : String.valueOf(seg.length));
		switch (key) {
		case "issue_statuses/2" -> statuses().update(id(seg[1]), params(body, "issue_status"));
		case "trackers/2" -> new TrackerAdmin(app().db()).update(id(seg[1]), params(body, "tracker"));
		case "trackers/fields" -> new TrackerAdmin(app().db()).updateFields(cast(params(body, "trackers")));
		case "roles/2" -> {
			if (!sudo(req, res, user, body)) {
				return;
			}
			new RoleAdmin(app().db()).update(id(seg[1]), params(body, "role"));
		}
		case "roles/permissions" -> {
			Map<String, List<String>> byRole = new LinkedHashMap<>();
			params(body, "permissions").forEach((k, v) -> byRole.put(k, v instanceof List<?> l ? l.stream().map(String::valueOf).toList()
					: List.of()));
			new RoleAdmin(app().db()).updatePermissions(byRole);
		}
		case "workflows/1" -> {
			List<Long> trackers = ids(body, "tracker_id");
			List<Long> roles = ids(body, "role_id");
			if (trackers.isEmpty() || roles.isEmpty()) {
				throw ValidationException.of("tracker_id", "error.blank");
			}
			new WorkflowAdmin(app().db()).replaceTransitions(trackers, roles, cast(params(body, "transitions")));
		}
		case "workflows/permissions" -> {
			List<Long> trackers = ids(body, "tracker_id");
			List<Long> roles = ids(body, "role_id");
			if (trackers.isEmpty() || roles.isEmpty()) {
				throw ValidationException.of("tracker_id", "error.blank");
			}
			Map<String, Map<String, String>> perms = new LinkedHashMap<>();
			params(body, "permissions").forEach((status, fields) -> {
				Map<String, String> f = new LinkedHashMap<>();
				if (fields instanceof Map<?, ?> fm) {
					fm.forEach((k, v) -> f.put(String.valueOf(k), String.valueOf(v)));
				}
				perms.put(status, f);
			});
			new WorkflowAdmin(app().db()).replacePermissions(trackers, roles, perms);
		}
		case "enumerations/2" -> new EnumerationAdmin(app().db()).update(id(seg[1]), params(body, "enumeration"));
		case "custom_fields/2" -> new CustomFieldAdmin(app().db(), app().settings()).update(id(seg[1]), params(body, "custom_field"));
		case "custom_fields/3" -> {
			if (!seg[2].equals("enumerations")) {
				throw notFound(req);
			}
			if (!new CustomFieldAdmin(app().db(), app().settings()).updateEnumerations(id(seg[1]),
					cast(params(body, "custom_field_enumerations")))) {
				throw ValidationException.of("base", "error.invalid");
			}
		}
		case "users/2" -> {
			if (!sudo(req, res, user, body)) {
				return;
			}
			users().update(id(seg[1]), userParams(body), params(body, "pref"));
		}
		case "users/3" -> {
			if (!seg[2].equals("status")) {
				throw notFound(req);
			}
			Integer st = Attrs.asInteger(IssuesApi.params(body).get("status"));
			if (st == null || st < 1 || st > 3) {
				throw ValidationException.of("status", "error.inclusion");
			}
			if (id(seg[1]) == user.id()) {
				throw ValidationException.of("status", "error.user.lockSelf");
			}
			if (!sudo(req, res, user, body)) {
				return;
			}
			users().setStatus(id(seg[1]), st);
		}
		case "groups/2" -> {
			if (!sudo(req, res, user, body)) {
				return;
			}
			groups().update(id(seg[1]), params(body, "group"));
		}
		case "settings/1" -> {
			if (!sudo(req, res, user, body)) {
				return;
			}
			new SettingAdmin(app().db(), app().clock()).save(params(body, "settings"), user.id(), WebSession.clientIp(req));
		}
		case "auth_sources/2" -> {
			if (!sudo(req, res, user, body)) {
				return;
			}
			authSourceAdmin().update(id(seg[1]), params(body, "auth_source"));
		}
		default -> throw notFound(req);
		}
		ok(res);
	}

	// ---- DELETE ----------------------------------------------------------------------------------

	@Override
	protected void doDelete(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = admin(req);
		String[] seg = segments(req);
		ldapGuard(req, seg);
		JsonObject body = ApiSupport.readOptionalObject(req);
		if (seg.length == 0) {
			throw notFound(req);
		}
		Long reassign = longParam(req.getParameter("reassign_to_id"));
		switch (seg[0] + "/" + seg.length) {
		case "issue_statuses/2" -> statuses().delete(id(seg[1]));
		case "auth_sources/2" -> {
			if (!sudo(req, res, user, body)) {
				return;
			}
			authSourceAdmin().delete(id(seg[1]));
		}
		case "trackers/2" -> new TrackerAdmin(app().db()).delete(id(seg[1]));
		case "roles/2" -> {
			if (!sudo(req, res, user, body)) {
				return;
			}
			new RoleAdmin(app().db()).delete(id(seg[1]));
		}
		case "enumerations/2" -> new EnumerationAdmin(app().db()).delete(id(seg[1]), reassign);
		case "custom_fields/2" -> new CustomFieldAdmin(app().db(), app().settings()).delete(id(seg[1]));
		case "mail_queue/2" -> {
			if (!app().notifier().queue().delete(id(seg[1]))) {
				throw notFound(req);
			}
		}
		case "custom_fields/4" -> {
			if (!seg[2].equals("enumerations")) {
				throw notFound(req);
			}
			new CustomFieldAdmin(app().db(), app().settings()).deleteEnumeration(id(seg[1]), id(seg[3]), reassign);
		}
		case "users/2" -> {
			if (id(seg[1]) == user.id()) {
				throw ValidationException.of("base", "error.user.deleteSelf");
			}
			if (!sudo(req, res, user, body)) {
				return;
			}
			users().delete(id(seg[1]));
			app().passkeys().deleteAll(id(seg[1])); // extension rows Redmine does not know (T-403)
		}
		case "groups/2" -> {
			if (!sudo(req, res, user, body)) {
				return;
			}
			groups().delete(id(seg[1]));
		}
		case "groups/4" -> {
			if (!seg[2].equals("users")) {
				throw notFound(req);
			}
			if (!sudo(req, res, user, body)) {
				return;
			}
			groups().removeUsers(id(seg[1]), List.of(String.valueOf(id(seg[3]))));
		}
		default -> throw notFound(req);
		}
		ok(res);
	}
}
