/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.project.ProjectOverviewService.Overview;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.project.ProjectSettingsService;
import org.tamacat.tickets.user.UserAccount;

/**
 * Projects (T-103).
 * <pre>
 * GET /api/projects[?closed=1]   visible projects in tree order, with "depth" among the listed ones
 * GET /api/projects/{id}         overview: project, ancestors, subprojects, members by role, issues per tracker
 * GET /api/projects/{id}/settings                the settings page (T-208): tabs, project, modules, trackers, members ...
 * PUT /api/projects/{id}          {"project": {...}}   ProjectsController#update (edit_project)
 * POST /api/projects/{id}/memberships  {"user_ids": [], "role_ids": []}   MembersController#create (manage_members)
 * </pre>
 * {@code {id}} is the identifier or the numeric id. 404 when there is no such project, 403 when
 * the user may not see it.
 */
@WebServlet(urlPatterns = "/api/projects/*")
public class ProjectsApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		AccessControl access = app().access(user(req));
		String[] seg = segments(req);
		if (seg.length == 0) {
			list(req, res, access);
		} else if (seg.length == 1) {
			overview(res, seg[0], access);
		} else if (seg.length == 2 && seg[1].equals("settings")) {
			Project p = new ProjectOverviewService(app().db(), app().settings()).visibleProject(seg[0], access);
			ApiSupport.ok(res, settingsJson(service().settings(p.id(), user(req))));
		} else {
			throw new NotFoundException(req.getPathInfo());
		}
	}

	private void list(HttpServletRequest req, HttpServletResponse res, AccessControl access) throws IOException {
		List<Project> projects = new ProjectRepository(app().db()).visible(access, "1".equals(req.getParameter("closed")));
		JsonArrayBuilder arr = Json.createArrayBuilder();
		List<Project> open = new ArrayList<>(); // the listed ancestors of the current project
		for (Project p : projects) {
			open.removeIf(a -> !a.contains(p));
			arr.add(project(p).add("depth", open.size()));
			open.add(p);
		}
		ApiSupport.ok(res, Json.createObjectBuilder().add("projects", arr).build());
	}

	private void overview(HttpServletResponse res, String key, AccessControl access) throws IOException {
		Overview o = new ProjectOverviewService(app().db(), app().settings()).overview(key, access);
		JsonArrayBuilder ancestors = Json.createArrayBuilder();
		o.ancestors().forEach(a -> ancestors.add(Json.createObjectBuilder().add("identifier", a.identifier()).add("name", a.name())));
		JsonArrayBuilder subprojects = Json.createArrayBuilder();
		o.subprojects().forEach(s -> subprojects.add(project(s)));
		JsonArrayBuilder members = Json.createArrayBuilder();
		o.members().forEach(rm -> {
			JsonArrayBuilder principals = Json.createArrayBuilder();
			rm.principals().forEach(pr -> principals.add(Json.createObjectBuilder().add("id", pr.id()).add("name", pr.name())
					.add("group", pr.group())));
			members.add(Json.createObjectBuilder().add("roleId", rm.roleId()).add("role", rm.roleName()).add("principals", principals));
		});
		JsonArrayBuilder trackers = Json.createArrayBuilder();
		long open = 0;
		long total = 0;
		for (ProjectOverviewService.TrackerCount c : o.issues()) {
			trackers.add(Json.createObjectBuilder().add("id", c.tracker().id()).add("name", c.tracker().name())
					.add("open", c.open()).add("closed", c.closed()).add("total", c.total()));
			open += c.open();
			total += c.total();
		}
		Project p = o.project();
		JsonObjectBuilder project = project(p);
		ApiSupport.addNullable(project, "homepage", p.homepage());
		ApiSupport.addInstant(project, "createdOn", p.createdOn());
		ApiSupport.ok(res, Json.createObjectBuilder()
				.add("project", project)
				.add("ancestors", ancestors)
				.add("subprojects", subprojects)
				.add("members", members)
				.add("issues", Json.createObjectBuilder().add("withSubprojects", o.withSubprojects()).add("trackers", trackers)
						.add("open", open).add("closed", total - open).add("total", total)
						.add("visible", access.allowedTo("view_issues", p.id())))
				// the wiki tab: a wiki row and view_wiki_pages (Redmine's project menu)
				.add("timeEntries", access.allowedTo("view_time_entries", p.id()))
				// the roadmap tab: view_issues and versions to show; the settings tab (T-204: versions and categories)
				.add("roadmap", access.allowedTo("view_issues", p.id())
						&& new org.tamacat.tickets.version.VersionService(app().db(), app().settings(), app().clock()).hasRoadmap(p.id()))
				.add("settings", !service().tabs(p, access).isEmpty())
				.add("manageVersions", access.allowedTo("manage_versions", p.id()))
				.add("manageCategories", access.allowedTo("manage_categories", p.id()))
				.add("wiki", access.allowedTo("view_wiki_pages", p.id())
						&& new org.tamacat.tickets.wiki.WikiService(app().db()).wiki(p.id()).isPresent())
				.build());
	}

	private ProjectSettingsService service() {
		return new ProjectSettingsService(app().db(), app().settings(), app().clock());
	}

	@Override
	protected void doPut(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getPathInfo());
		}
		UserAccount user = user(req);
		Project p = new ProjectOverviewService(app().db(), app().settings()).visibleProject(seg[0], app().access(user));
		JsonObject body = ApiSupport.readObject(req);
		service().update(p.id(), user, IssuesApi.params(body.getJsonObject("project")));
		ApiSupport.ok(res, Json.createObjectBuilder().add("id", p.id()).build());
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		if (seg.length != 2 || !seg[1].equals("memberships")) {
			throw new NotFoundException(req.getPathInfo());
		}
		UserAccount user = user(req);
		Project p = new ProjectOverviewService(app().db(), app().settings()).visibleProject(seg[0], app().access(user));
		JsonObject body = ApiSupport.readObject(req);
		List<Long> created = service().addMembers(p.id(), user, strings(body, "user_ids"), strings(body, "role_ids"));
		JsonArrayBuilder ids = Json.createArrayBuilder();
		created.forEach(id -> {
			if (id == null) {
				ids.addNull();
			} else {
				ids.add(id);
			}
		});
		ApiSupport.ok(res, Json.createObjectBuilder().add("created", ids).build());
	}

	static List<String> strings(JsonObject body, String key) {
		List<String> out = new ArrayList<>();
		if (body.containsKey(key) && body.get(key) instanceof jakarta.json.JsonArray a) {
			a.forEach(v -> out.add(v instanceof jakarta.json.JsonString js ? js.getString() : v.toString()));
		}
		return out;
	}

	private static JsonArrayBuilder options(List<ProjectSettingsService.Option> list) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		list.forEach(o -> a.add(Json.createObjectBuilder().add("id", o.id()).add("name", o.name())));
		return a;
	}

	private static void nullable(JsonObjectBuilder b, String key, Long v) {
		if (v == null) {
			b.addNull(key);
		} else {
			b.add(key, v);
		}
	}

	private static JsonObject settingsJson(ProjectSettingsService.Settings s) {
		Project p = s.project();
		JsonObjectBuilder project = project(p);
		ApiSupport.addNullable(project, "homepage", p.homepage());
		project.add("inheritMembers", p.inheritMembers());
		JsonObjectBuilder o = Json.createObjectBuilder().add("project", project).add("tabs", Json.createArrayBuilder(s.tabs()))
				.add("publicEditable", s.publicEditable()).add("modulesEditable", s.modulesEditable()).add("inheritEditable", s.inheritEditable());
		if (s.parents() == null) {
			o.addNull("parents");
		} else {
			JsonArrayBuilder parents = Json.createArrayBuilder();
			s.parents().forEach(x -> {
				JsonObjectBuilder b = Json.createObjectBuilder().add("name", x.name()).add("depth", x.depth());
				nullable(b, "id", x.id());
				parents.add(b);
			});
			o.add("parents", parents);
		}
		o.add("modules", Json.createArrayBuilder(s.modules())).add("enabledModules", Json.createArrayBuilder(s.enabledModules()));
		o.add("trackers", options(s.trackers())).add("trackerIds", Json.createArrayBuilder(s.trackerIds()));
		JsonArrayBuilder cfs = Json.createArrayBuilder();
		s.issueCustomFields().forEach(cf -> cfs.add(Json.createObjectBuilder().add("id", cf.id()).add("name", cf.name()).add("forAll", cf.forAll())));
		o.add("issueCustomFields", cfs).add("issueCustomFieldIds", Json.createArrayBuilder(s.issueCustomFieldIds()));
		nullable(o, "defaultVersionId", s.defaultVersionId());
		o.add("versions", options(s.versions()));
		nullable(o, "defaultAssignedToId", s.defaultAssignedToId());
		o.add("assignables", options(s.assignables()));
		nullable(o, "defaultIssueQueryId", s.defaultIssueQueryId());
		o.add("globalQueries", options(s.globalQueries())).add("projectQueries", options(s.projectQueries()));
		JsonArrayBuilder fields = Json.createArrayBuilder();
		s.customFields().forEach(f -> {
			JsonObjectBuilder b = Json.createObjectBuilder().add("id", f.id()).add("name", f.name()).add("format", f.format())
					.add("required", f.required()).add("possibleValues", Json.createArrayBuilder(f.possibleValues()));
			ApiSupport.addNullable(b, "value", f.value());
			fields.add(b);
		});
		o.add("customFields", fields);
		JsonArrayBuilder members = Json.createArrayBuilder();
		s.members().forEach(m -> {
			JsonArrayBuilder roles = Json.createArrayBuilder();
			m.roles().forEach(r -> roles.add(Json.createObjectBuilder().add("id", r.roleId()).add("name", r.name()).add("inherited", r.inherited())
					.add("inheritedFrom", Json.createArrayBuilder(r.inheritedFrom())).add("editable", r.editable())));
			members.add(Json.createObjectBuilder().add("id", m.id()).add("principalId", m.principalId()).add("name", m.name())
					.add("type", m.type()).add("roles", roles).add("deletable", m.deletable()));
		});
		o.add("members", members).add("roles", options(s.roles())).add("managedRoleIds", Json.createArrayBuilder(s.managedRoleIds()))
				.add("principals", options(s.principals()));
		return o.build();
	}

	private static JsonObjectBuilder project(Project p) {
		JsonObjectBuilder b = Json.createObjectBuilder()
				.add("id", p.id())
				.add("identifier", p.identifier())
				.add("name", p.name())
				.add("isPublic", p.isPublic())
				.add("status", p.status());
		ApiSupport.addNullable(b, "description", p.description());
		if (p.parentId() == null) {
			b.addNull("parentId");
		} else {
			b.add("parentId", p.parentId());
		}
		return b;
	}
}
