/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import java.io.IOException;
import java.util.Map;

import jakarta.json.JsonObject;
import jakarta.json.JsonValue;

import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.wiki.WikiEditService;
import org.tamacat.tickets.wiki.WikiService;

/** {@code WikiController#update} and {@code #destroy}. */
final class RestWikiWrites {

	private RestWikiWrites() {
	}

	private static WikiEditService service(Rest r) {
		return new WikiEditService(r.db(), r.app.settings(), r.app.clock(), r.app.attachments());
	}

	/**
	 * {@code PUT /projects/:id/wiki/:title.json} {@code {"wiki_page": {"text", "comments", "version",
	 * "parent_title", "uploads"}}}: a new page is 201 with the page, an existing one 204. A
	 * {@code version} older than the page's is 409.
	 */
	static void update(Rest r, String key, String title) throws IOException {
		Project p = new ProjectRepository(r.db()).find(key).orElseThrow(RestStatus::notFound);
		WikiService wikis = new WikiService(r.db());
		WikiService.Wiki wiki = wikis.wiki(p.id()).orElseThrow(RestStatus::notFound);
		Map<String, Object> attrs = r.attributes("wiki_page");
		JsonValue content = r.body().get("content");
		if (content instanceof JsonObject c) {
			// params[:content] (the older form) wins over wiki_page's text / comments / version
			attrs.remove("text");
			attrs.remove("comments");
			attrs.remove("version");
			attrs.putAll(org.tamacat.tickets.web.api.IssuesApi.params(c));
		}
		if (attrs.containsKey("parent_title")) {
			// WikiPage#parent_title=: the page of that title, else invalid
			String parentTitle = String.valueOf(attrs.remove("parent_title"));
			if (parentTitle.isBlank()) {
				attrs.put("parent_id", "");
			} else {
				WikiService.Page parent = wikis.find(wiki, parentTitle, false).map(WikiService.Found::page).orElse(null);
				if (parent == null) {
					// an error of the page: render_validation_errors(@content) lists none
					r.validationErrors(Map.of());
					return;
				}
				attrs.put("parent_id", String.valueOf(parent.id()));
			}
		}
		WikiEditService.Saved saved = service(r).save(p.identifier(), title, r.user, attrs);
		if (saved.created()) {
			// project_wiki_page_path: a path, not a URL
			r.res.setHeader("Location", r.req.getContextPath() + "/projects/" + Rest.escapeSegment(p.identifier()) + "/wiki/"
					+ Rest.escapeSegment(saved.title()));
			RestWiki.show(r, p.identifier(), saved.title(), null, 201);
		} else {
			r.noContent();
		}
	}

	/** {@code DELETE /projects/:id/wiki/:title.json}: 204. Without {@code todo}, the pages below become root pages. */
	static void destroy(Rest r, String key, String title) throws IOException {
		Project p = new ProjectRepository(r.db()).find(key).orElseThrow(RestStatus::notFound);
		String todo = r.value("todo");
		WikiEditService.Todo t = switch (todo == null ? "" : todo) {
			case "destroy" -> WikiEditService.Todo.DESTROY;
			case "reassign" -> WikiEditService.Todo.REASSIGN;
			default -> WikiEditService.Todo.NULLIFY;
		};
		String reassignTo = r.value("reassign_to_id");
		service(r).destroy(p.identifier(), title, r.user, t,
				reassignTo == null || !reassignTo.strip().matches("\\d+") ? null : Long.parseLong(reassignTo.strip()));
		r.noContent();
	}
}
