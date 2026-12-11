/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import java.io.IOException;
import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;

import org.tamacat.tickets.news.NewsService;
import org.tamacat.tickets.news.NewsService.News;
import org.tamacat.tickets.project.Project;

/**
 * News (T-601): {@code GET /news.json}, {@code /projects/:id/news.json}, {@code /news/:id.json}
 * ({@code include=attachments,comments}), {@code POST /projects/:id/news.json} (or {@code /news.json}
 * with {@code project_id}), {@code PUT} and {@code DELETE /news/:id.json} ({@code NewsController},
 * {@code news/index.api.rsb} / {@code show.api.rsb}). Writes answer 204 ({@code render_api_ok}).
 */
final class RestNews {

	private RestNews() {
	}

	private static NewsService service(Rest r) {
		return new NewsService(r.db(), r.app.clock(), r.app.attachments());
	}

	static void index(Rest r, String projectKey) throws IOException {
		Project project = projectKey == null ? null : r.project(projectKey, "view_news");
		long[] ol = r.offsetAndLimit();
		NewsService.Page page = service(r).list(r.access, project == null ? null : project.id(), (int) ol[0], (int) ol[1]);
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (News n : page.items()) {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", n.id()).add("project", Rest.idName(n.projectId(), n.projectName()));
			r.principal(o, "author", n.authorId());
			Rest.text(o, "title", n.title());
			Rest.text(o, "summary", n.summary());
			Rest.text(o, "description", n.description());
			Rest.time(o, "created_on", n.createdOn());
			a.add(o);
		}
		JsonObjectBuilder root = Json.createObjectBuilder().add("news", a);
		r.meta(root, page.total(), ol[0], ol[1]);
		r.ok(root.build());
	}

	static void show(Rest r, String id) throws IOException {
		NewsService s = service(r);
		News n = s.find(RestIssues.id(id), r.access); // 404 / 403
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", n.id()).add("project", Rest.idName(n.projectId(), n.projectName()));
		r.principal(o, "author", n.authorId());
		Rest.text(o, "title", n.title());
		if (n.summary() != null && !n.summary().isBlank()) {
			Rest.text(o, "summary", n.summary());
		}
		Rest.text(o, "description", n.description());
		Rest.time(o, "created_on", n.createdOn());
		if (r.include("attachments")) {
			o.add("attachments", r.attachmentArray(r.attachments(NewsService.TYPE, n.id())));
		}
		if (r.include("comments")) {
			JsonArrayBuilder cs = Json.createArrayBuilder();
			for (NewsService.Comment c : s.comments(n.id(), new org.tamacat.tickets.issue.IssueDetailService(r.db(), r.app.settings())
					.commentsInReverseOrder(r.user))) {
				JsonObjectBuilder co = Json.createObjectBuilder().add("id", c.id());
				r.principal(co, "author", c.authorId());
				Rest.text(co, "content", c.content());
				cs.add(co);
			}
			o.add("comments", cs);
		}
		r.ok(Json.createObjectBuilder().add("news", o).build());
	}

	/** {@code create}: the project of the path, else {@code project_id}; 204, or 422 with the errors. */
	static void create(Rest r, String projectKey) throws IOException {
		String key = projectKey != null ? projectKey : r.param("project_id");
		Project p = key == null || key.isBlank() ? null
				: new org.tamacat.tickets.project.ProjectRepository(r.db()).find(key).orElseThrow(RestStatus::notFound);
		if (p == null) {
			throw RestStatus.notFound(); // find_project_by_project_id
		}
		Map<String, Object> attrs = r.attributes("news");
		service(r).create(p.id(), r.user, r.access, attrs);
		r.noContent();
	}

	static void update(Rest r, String id) throws IOException {
		service(r).update(RestIssues.id(id), r.user, r.access, r.attributes("news"));
		r.noContent();
	}

	static void destroy(Rest r, String id) throws IOException {
		service(r).destroy(RestIssues.id(id), r.user, r.access);
		r.noContent();
	}
}
