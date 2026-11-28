/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.version.CategoryService;

/**
 * Issue categories (T-204), with Redmine's parameter names.
 *
 * <pre>
 * GET    /api/issue_categories?project=demo        (the categories tab: categories, assignable users)
 * GET    /api/issue_categories/{id}                (with the number of issues and the other categories)
 * POST   /api/issue_categories {"project": "demo", "issue_category": {"name", "assigned_to_id"}}
 * PUT    /api/issue_categories/{id} {"issue_category": {...}}
 * DELETE /api/issue_categories/{id}?todo=nullify|reassign&amp;reassign_to_id=3   (409 error.category.inUse without todo)
 * </pre>
 */
@WebServlet(urlPatterns = { "/api/issue_categories", "/api/issue_categories/*" })
public class CategoriesApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	private CategoryService service() {
		return new CategoryService(app().db(), app().settings());
	}

	private Project project(String key, AccessControl access) {
		if (key == null || key.isBlank()) {
			throw new BadRequestException("project");
		}
		Project p = new ProjectOverviewService(app().db(), app().settings()).visibleProject(key, access);
		if (!access.allowedTo("manage_categories", p.id())) {
			throw new ForbiddenException();
		}
		return p;
	}

	private static JsonObjectBuilder json(CategoryService.Category c) {
		JsonObjectBuilder b = Json.createObjectBuilder().add("id", c.id()).add("projectId", c.projectId()).add("name", c.name())
				.add("issueCount", c.issueCount());
		if (c.assignedToId() == null) {
			b.addNull("assignedTo");
		} else {
			b.add("assignedTo", Json.createObjectBuilder().add("id", c.assignedToId()).add("name", c.assignedToName() == null ? ""
					: c.assignedToName()));
		}
		return b;
	}

	private JsonArrayBuilder assignable(long projectId) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		service().assignable(projectId).forEach(o -> a.add(Json.createObjectBuilder().add("id", o.id()).add("name", o.name())));
		return a;
	}

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		String[] seg = segments(req);
		CategoryService s = service();
		if (seg.length == 0) {
			Project p = project(req.getParameter("project"), access);
			JsonArrayBuilder arr = Json.createArrayBuilder();
			s.list(p.id()).forEach(c -> arr.add(json(c)));
			ApiSupport.ok(res, Json.createObjectBuilder().add("project", Json.createObjectBuilder().add("id", p.id())
					.add("identifier", p.identifier()).add("name", p.name())).add("categories", arr).add("assignable", assignable(p.id()))
					.build());
		} else if (seg.length == 1) {
			CategoryService.Category c = s.find(id(seg[0]), user);
			Project p = new org.tamacat.tickets.project.ProjectRepository(app().db()).findById(c.projectId()).orElseThrow();
			JsonArrayBuilder others = Json.createArrayBuilder();
			s.list(c.projectId()).stream().filter(x -> x.id() != c.id())
					.forEach(x -> others.add(Json.createObjectBuilder().add("id", x.id()).add("name", x.name())));
			ApiSupport.ok(res, Json.createObjectBuilder().add("category", json(c)).add("project", Json.createObjectBuilder()
					.add("id", p.id()).add("identifier", p.identifier()).add("name", p.name())).add("others", others)
					.add("assignable", assignable(c.projectId())).build());
		} else {
			throw new NotFoundException(req.getRequestURI());
		}
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		if (segments(req).length != 0) {
			throw new NotFoundException(req.getRequestURI());
		}
		UserAccount user = user(req);
		JsonObject body = ApiSupport.readObject(req);
		Project p = project(ApiSupport.str(body, "project"), app().access(user));
		long id = service().create(p.id(), user, IssuesApi.params(body.getJsonObject("issue_category")));
		ApiSupport.write(res, HttpServletResponse.SC_CREATED, Json.createObjectBuilder().add("id", id).build());
	}

	@Override
	protected void doPut(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getRequestURI());
		}
		JsonObject body = ApiSupport.readObject(req);
		service().update(id(seg[0]), user(req), IssuesApi.params(body.getJsonObject("issue_category")));
		ApiSupport.ok(res, Json.createObjectBuilder().add("id", id(seg[0])).build());
	}

	@Override
	protected void doDelete(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getRequestURI());
		}
		String reassign = req.getParameter("reassign_to_id");
		Long to = null;
		if (reassign != null && reassign.matches("\\d{1,18}")) {
			to = Long.parseLong(reassign);
		}
		service().destroy(id(seg[0]), user(req), req.getParameter("todo"), to);
		ApiSupport.ok(res, Json.createObjectBuilder().add("deleted", true).build());
	}
}
