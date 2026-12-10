/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;

import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.wiki.WikiService;
import org.tamacat.tickets.wiki.WikiService.Page;
import org.tamacat.tickets.wiki.WikiService.Wiki;

/**
 * {@code GET /projects/:id/wiki/index.json}, {@code /projects/:id/wiki/:title.json} and
 * {@code /projects/:id/wiki/:title/:version.json} ({@code WikiController#index} / {@code #show},
 * {@code wiki/index.api.rsb} / {@code show.api.rsb}).
 */
final class RestWiki {

	private RestWiki() {
	}

	/** {@code find_wiki} and {@code authorize}: 404 without a wiki, 403 without the permission. */
	private static Wiki wiki(Rest r, Project p, WikiService service) {
		Wiki w = service.wiki(p.id()).orElseThrow(RestStatus::notFound);
		if (!r.access.allowedTo("view_wiki_pages", p.id())) {
			throw RestStatus.forbidden();
		}
		return w;
	}

	private static Project project(Rest r, String key) {
		return new org.tamacat.tickets.project.ProjectRepository(r.db()).find(key).orElseThrow(RestStatus::notFound);
	}

	/** The pages ordered by title, with their parent's title and their latest version. */
	static void index(Rest r, String key) throws IOException {
		Project p = project(r, key);
		WikiService service = new WikiService(r.db());
		Wiki w = wiki(r, p, service);
		List<Page> pages = service.pages(w.id());
		Map<Long, String> titles = new HashMap<>();
		pages.forEach(x -> titles.put(x.id(), x.title()));
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (Page page : pages) {
			JsonObjectBuilder o = Json.createObjectBuilder().add("title", page.title());
			if (page.parentId() != null && titles.containsKey(page.parentId())) {
				o.add("parent", Json.createObjectBuilder().add("title", titles.get(page.parentId())));
			}
			Rest.integer(o, "version", page.version());
			o.add("project", Rest.idName(p.id(), p.name()));
			Rest.time(o, "created_on", page.createdOn());
			Rest.time(o, "updated_on", page.updatedOn());
			a.add(o);
		}
		r.ok(Json.createObjectBuilder().add("wiki_pages", a).build());
	}

	/** A page (or one of its versions, with {@code view_wiki_edits}); a missing page is 404. */
	static void show(Rest r, String key, String title, String version) throws IOException {
		show(r, key, title, version, 200);
	}

	/** {@code show.api.rsb}: 201 after {@code update} created the page. */
	static void show(Rest r, String key, String title, String version, int status) throws IOException {
		Project p = project(r, key);
		WikiService service = new WikiService(r.db());
		Wiki w = wiki(r, p, service);
		WikiService.Found found = service.find(w, title, true).orElseThrow(RestStatus::notFound);
		Page page = found.page();
		if (found.redirected()) {
			// redirect_to_page: the page under its current title
			Project target = service.wikiById(page.wikiId()).flatMap(x -> new org.tamacat.tickets.project.ProjectRepository(r.db())
					.findById(x.projectId())).orElseThrow(RestStatus::notFound);
			r.res.sendRedirect(r.baseUrl() + "/projects/" + Rest.escapeSegment(target.identifier()) + "/wiki/"
					+ Rest.escapeSegment(page.title()) + (version == null ? "" : "/" + version) + ".json");
			return;
		}
		Integer v = null;
		if (version != null) {
			if (!r.access.allowedTo("view_wiki_edits", p.id())) {
				throw RestStatus.forbidden();
			}
			v = (int) Rest.rubyToI(version);
		}
		WikiService.Version content = service.version(page, v).orElseThrow(RestStatus::notFound);
		JsonObjectBuilder o = Json.createObjectBuilder().add("title", page.title());
		if (page.parentId() != null) {
			service.page(page.parentId()).ifPresent(parent -> o.add("parent", Json.createObjectBuilder().add("title", parent.title())));
		}
		o.add("text", content.text());
		o.add("version", content.version());
		if (content.authorId() != null) {
			r.principal(o, "author", content.authorId());
		}
		Rest.text(o, "comments", content.comments());
		o.add("project", Rest.idName(p.id(), p.name()));
		Rest.time(o, "created_on", page.createdOn());
		Rest.time(o, "updated_on", content.updatedOn());
		if (r.include("attachments")) {
			o.add("attachments", r.attachmentArray(r.attachments("WikiPage", page.id())));
		}
		r.write(status, Json.createObjectBuilder().add("wiki_page", o).build());
	}
}
