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

import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.search.SearchService;
import org.tamacat.tickets.user.UserAccount;

/**
 * The search (T-207, Redmine's {@code /search} and {@code /projects/{id}/search}).
 * <pre>
 * GET /api/search?q=&amp;project=&amp;scope=all|my_projects|bookmarks|subprojects&amp;issues=1&amp;wiki_pages=1&amp;projects=1
 *     &amp;all_words=1|&amp;titles_only=1&amp;attachments=0|1|only&amp;open_issues=1&amp;page=
 * </pre>
 * As Redmine: {@code all_words} is on unless sent empty; "#123" or "123" of a visible issue
 * answers {@code {"redirect": 123}}.
 */
@WebServlet(urlPatterns = "/api/search")
public class SearchApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		Project project = null;
		String key = req.getParameter("project");
		if (key != null && !key.isBlank()) {
			project = new ProjectOverviewService(app().db(), app().settings()).visibleProject(key, access);
		} else if (!access.allowedToGlobally("view_project")) {
			throw new ForbiddenException();
		}
		String allWords = req.getParameter("all_words");
		String titlesOnly = req.getParameter("titles_only");
		String openIssues = req.getParameter("open_issues");
		SearchService.Options options = new SearchService.Options(allWords == null || !allWords.isBlank(), titlesOnly != null && !titlesOnly.isBlank(),
				req.getParameter("attachments"), openIssues != null && !openIssues.isBlank());
		List<String> types = new ArrayList<>();
		for (String t : SearchService.TYPES) {
			String v = req.getParameter(t);
			if (v != null && !v.isBlank()) {
				types.add(t);
			}
		}
		int page = 1;
		String pageParam = req.getParameter("page");
		if (pageParam != null && pageParam.matches("\\d{1,9}")) {
			page = Integer.parseInt(pageParam);
		}
		SearchService.Result r = new SearchService(app().db(), app().settings(), app().clock()).search(req.getParameter("q"), project,
				req.getParameter("scope"), types, options, page, user, access);
		JsonObjectBuilder o = Json.createObjectBuilder();
		if (r.redirectIssueId() != null) {
			ApiSupport.ok(res, o.add("redirect", r.redirectIssueId()).build());
			return;
		}
		// the project scopes offered (Redmine's project_select_tag)
		JsonArrayBuilder scopes = Json.createArrayBuilder().add("all");
		if (!access.memberProjectIds().isEmpty()) {
			scopes.add("my_projects");
		}
		if (!new SearchService(app().db(), app().settings(), app().clock()).bookmarks(user.id()).isEmpty()) {
			scopes.add("bookmarks");
		}
		if (project != null) {
			Project p = project;
			boolean active = new ProjectRepository(app().db()).visible(access, false).stream().anyMatch(x -> x.id() != p.id() && p.contains(x));
			if (active) {
				scopes.add("subprojects");
			}
			scopes.add("");
			o.add("project", Json.createObjectBuilder().add("identifier", p.identifier()).add("name", p.name()));
		} else {
			o.addNull("project");
		}
		o.add("scopes", scopes);
		o.add("question", r.question());
		o.add("tokens", Json.createArrayBuilder(r.tokens()));
		o.add("objectTypes", Json.createArrayBuilder(r.objectTypes()));
		o.add("scope", Json.createArrayBuilder(r.scope()));
		o.add("count", r.count());
		JsonObjectBuilder byType = Json.createObjectBuilder();
		r.countByType().forEach(byType::add);
		o.add("countByType", byType);
		o.add("page", r.page()).add("perPage", r.perPage());
		JsonArrayBuilder results = Json.createArrayBuilder();
		for (SearchService.Hit h : r.hits()) {
			JsonObjectBuilder b = Json.createObjectBuilder().add("kind", h.type()).add("id", h.id()).add("type", h.eventType());
			ApiSupport.addInstant(b, "datetime", h.datetime());
			b.add("project", Json.createObjectBuilder().add("identifier", h.projectIdentifier() == null ? "" : h.projectIdentifier())
					.add("name", h.projectName() == null ? "" : h.projectName()));
			b.add("data", ActivityApi.json(h.data()));
			b.add("description", h.description() == null ? "" : h.description());
			results.add(b);
		}
		o.add("results", results);
		ApiSupport.ok(res, o.build());
	}
}
