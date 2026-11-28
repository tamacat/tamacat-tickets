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

/**
 * Projects (T-103).
 * <pre>
 * GET /api/projects[?closed=1]   visible projects in tree order, with "depth" among the listed ones
 * GET /api/projects/{id}         overview: project, ancestors, subprojects, members by role, issues per tracker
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
				.add("settings", access.allowedTo("manage_versions", p.id()) || access.allowedTo("manage_categories", p.id()))
				.add("manageVersions", access.allowedTo("manage_versions", p.id()))
				.add("manageCategories", access.allowedTo("manage_categories", p.id()))
				.add("wiki", access.allowedTo("view_wiki_pages", p.id())
						&& new org.tamacat.tickets.wiki.WikiService(app().db()).wiki(p.id()).isPresent())
				.build());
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
