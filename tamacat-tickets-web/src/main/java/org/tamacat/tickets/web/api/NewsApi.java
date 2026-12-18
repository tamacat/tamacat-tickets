/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.format.FormatContext;
import org.tamacat.tickets.format.TextFormatter;
import org.tamacat.tickets.issue.IssueDetailService;
import org.tamacat.tickets.news.NewsService;
import org.tamacat.tickets.news.NewsService.News;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.reaction.ReactionService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;
import org.tamacat.tickets.web.WebSession;

/**
 * News (T-601), Redmine's {@code NewsController}, {@code CommentsController} and the watchers of
 * news and of a project's news module.
 *
 * <pre>
 * GET    /api/news?project=&amp;page=&amp;limit=  the list (10 a page), the rights, the module watched
 * GET    /api/news/new?project=              the projects where news may be added
 * GET    /api/news/{id}                      a news: the text as HTML, attachments, comments, rights
 * POST   /api/news                           {"project", "news": {"title", "summary", "description", "uploads"}}
 * PUT    /api/news/{id}                      {"news": {...}}
 * DELETE /api/news/{id}
 * POST   /api/news/{id}/comments             {"comment": {"comments"}}
 * DELETE /api/news/{id}/comments/{commentId}
 * POST   /api/news/{id}/watch                {"watch": true|false}
 * POST   /api/news/watch?project=            {"watch": true|false}: the project's news module
 * </pre>
 */
@WebServlet(urlPatterns = { "/api/news/*" })
public class NewsApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	/** {@code NewsController#index}: 10 a page. */
	static final int PER_PAGE = 10;

	private NewsService service() {
		return new NewsService(app().db(), app().clock(), app().attachments());
	}

	private Project project(String key, AccessControl access) {
		return new ProjectOverviewService(app().db(), app().settings()).visibleProject(key, access);
	}

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		String[] seg = segments(req);
		if (seg.length == 0) {
			list(req, res, user, access);
		} else if (seg.length == 1 && seg[0].equals("new")) {
			ApiSupport.ok(res, Json.createObjectBuilder().add("projects", manageable(access)).build());
		} else if (seg.length == 1) {
			show(req, res, user, access, id(seg[0]));
		} else {
			throw new NotFoundException(req.getPathInfo());
		}
	}

	private void list(HttpServletRequest req, HttpServletResponse res, UserAccount user, AccessControl access) throws IOException {
		String key = req.getParameter("project");
		Project p = key == null || key.isBlank() ? null : project(key, access);
		if (p != null && !access.allowedTo("view_news", p.id())) {
			throw new org.tamacat.tickets.common.ForbiddenException();
		}
		int page = 1;
		try {
			page = Math.max(1, Integer.parseInt(req.getParameter("page") == null ? "1" : req.getParameter("page")));
		} catch (NumberFormatException e) {
			page = 1;
		}
		NewsService s = service();
		int limit = PER_PAGE;
		if (req.getParameter("limit") != null) {
			try {
				limit = Math.min(PER_PAGE, Math.max(1, Integer.parseInt(req.getParameter("limit")))); // the home page: News.latest (5)
			} catch (NumberFormatException e) {
				limit = PER_PAGE;
			}
		}
		NewsService.Page result = s.list(access, p == null ? null : p.id(), (page - 1) * limit, limit);
		JsonArrayBuilder items = Json.createArrayBuilder();
		for (News n : result.items()) {
			items.add(newsJson(n).add("html", html(req, access, user, n.projectId(), n.description(), List.of())));
		}
		JsonObjectBuilder b = Json.createObjectBuilder().add("total", result.total()).add("page", page).add("perPage", PER_PAGE)
				.add("items", items);
		if (p != null) {
			b.add("project", Json.createObjectBuilder().add("id", p.id()).add("identifier", p.identifier()).add("name", p.name()));
			b.add("manage", s.rights(access, user, p.id()).manage()).add("watching", s.watchingModule(p.id(), user));
		} else {
			b.addNull("project").add("manage", !s.manageableProjects(access).isEmpty()).add("watching", false);
		}
		ApiSupport.ok(res, b.build());
	}

	private JsonArrayBuilder manageable(AccessControl access) {
		JsonArrayBuilder arr = Json.createArrayBuilder();
		List<Long> ids = service().manageableProjects(access);
		if (!ids.isEmpty()) {
			app().db().queryList(org.tamacat.tickets.permission.SqlFragment.in("id", ids).toSql("select id, identifier, name from projects where")
					.append("order by lft, id"), r -> Json.createObjectBuilder().add("id", r.getLong(1)).add("identifier", r.getString(2))
							.add("name", r.getString(3))).forEach(arr::add);
		}
		return arr;
	}

	private void show(HttpServletRequest req, HttpServletResponse res, UserAccount user, AccessControl access, long id) throws IOException {
		NewsService s = service();
		News n = s.find(id, access);
		List<AttachmentService.Attachment> files = s.attachments(id);
		List<FormatContext.AttachmentRef> refs = files.stream()
				.map(a -> new FormatContext.AttachmentRef(a.id(), a.filename(), a.description(), a.createdOn())).toList();
		NewsService.Rights rights = s.rights(access, user, n.projectId());
		ReactionService reactions = ReactionsApi.service(app());
		boolean reactionsOn = reactions.enabled();
		boolean reactionEditable = reactionsOn && reactions.editable(access, user, ReactionService.NEWS, id);
		List<NewsService.Comment> comments = s.comments(id, new IssueDetailService(app().db(), app().settings()).commentsInReverseOrder(user));
		Map<Long, ReactionService.Detail> commentReactions = reactionsOn
				? reactions.details(access, user, ReactionService.COMMENT, comments.stream().map(NewsService.Comment::id).toList()) : Map.of();
		JsonArrayBuilder cs = Json.createArrayBuilder();
		for (NewsService.Comment c : comments) {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", c.id());
			if (c.authorId() == null) {
				o.addNull("authorId");
			} else {
				o.add("authorId", c.authorId());
			}
			ApiSupport.addNullable(o, "author", c.authorName());
			ApiSupport.addInstant(o, "createdOn", c.createdOn());
			o.add("html", html(req, access, user, n.projectId(), c.content(), List.of()));
			if (reactionsOn) {
				o.add("reaction", ReactionsApi.json(commentReactions.getOrDefault(c.id(), ReactionService.Detail.EMPTY), reactionEditable));
			}
			cs.add(o);
		}
		Map<Long, String> authors = new HashMap<>();
		UserNames names = UserNames.of(app().db());
		JsonArrayBuilder atts = Json.createArrayBuilder();
		for (AttachmentService.Attachment a : files) {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", a.id()).add("filename", a.filename()).add("filesize", a.filesize());
			ApiSupport.addNullable(o, "description", a.description());
			ApiSupport.addNullable(o, "author", authors.computeIfAbsent(a.authorId(),
					x -> app().users().findById(x).map(u -> u.displayName(names)).orElse(null)));
			ApiSupport.addInstant(o, "createdOn", a.createdOn());
			o.add("thumbnail", org.tamacat.tickets.attachment.Thumbnails.thumbnailable(a.filename()));
			atts.add(o);
		}
		JsonObjectBuilder b = Json.createObjectBuilder().add("news", newsJson(n)).add("html", html(req, access, user, n.projectId(),
				n.description(), refs)).add("attachments", atts).add("thumbnails", ApiSupport.thumbnails(app().attachments().thumbnails()))
				.add("comments", cs).add("rights", Json.createObjectBuilder().add("manage", rights.manage()).add("comment", rights.comment())
						.add("watch", rights.watch()))
				.add("watching", s.watching(id, user));
		if (reactionsOn) {
			b.add("reaction", ReactionsApi.json(reactions.detail(access, user, ReactionService.NEWS, id), reactionEditable));
		}
		ApiSupport.ok(res, b.build());
	}

	static JsonObjectBuilder newsJson(News n) {
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", n.id()).add("title", n.title() == null ? "" : n.title())
				.add("summary", n.summary() == null ? "" : n.summary()).add("description", n.description() == null ? "" : n.description())
				.add("commentsCount", n.commentsCount())
				.add("project", Json.createObjectBuilder().add("id", n.projectId()).add("identifier", n.projectIdentifier())
						.add("name", n.projectName()));
		ApiSupport.addNullable(o, "author", n.authorName());
		ApiSupport.addInstant(o, "createdOn", n.createdOn());
		return o;
	}

	private String html(HttpServletRequest req, AccessControl access, UserAccount user, long projectId, String text,
			List<FormatContext.AttachmentRef> refs) {
		return new TextFormatter(app().db(), app().settings()).toHtml(text == null ? "" : text,
				new FormatContext(access, user, projectId, refs, req.getContextPath()).withLocale(WebSession.locale(req)));
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		String[] seg = segments(req);
		JsonObject body = ApiSupport.readObject(req);
		NewsService s = service();
		if (seg.length == 0) {
			Project p = project(body.getString("project", ""), access);
			NewsService.Saved saved = s.create(p.id(), user, access, IssuesApi.params(body.getJsonObject("news")));
			ApiSupport.write(res, HttpServletResponse.SC_CREATED, Json.createObjectBuilder().add("id", saved.id())
					.add("failedUploads", saved.failedUploads()).build());
		} else if (seg.length == 1 && seg[0].equals("watch")) {
			Project p = project(req.getParameter("project") == null ? "" : req.getParameter("project"), access);
			boolean watch = body.getBoolean("watch", true);
			s.watchModule(p.id(), user, access, watch);
			ApiSupport.ok(res, Json.createObjectBuilder().add("watching", watch).build());
		} else if (seg.length == 2 && seg[1].equals("watch")) {
			boolean watch = body.getBoolean("watch", true);
			s.watch(id(seg[0]), user, access, watch);
			ApiSupport.ok(res, Json.createObjectBuilder().add("watching", watch).build());
		} else if (seg.length == 2 && seg[1].equals("comments")) {
			JsonObject c = body.getJsonObject("comment");
			long cid = s.addComment(id(seg[0]), user, access, c == null ? null : c.getString("comments", null));
			ApiSupport.write(res, HttpServletResponse.SC_CREATED, Json.createObjectBuilder().add("id", cid).build());
		} else {
			throw new NotFoundException(req.getPathInfo());
		}
	}

	@Override
	protected void doPut(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getPathInfo());
		}
		JsonObject body = ApiSupport.readObject(req);
		NewsService.Saved saved = service().update(id(seg[0]), user, app().access(user), IssuesApi.params(body.getJsonObject("news")));
		ApiSupport.ok(res, Json.createObjectBuilder().add("id", saved.id()).add("failedUploads", saved.failedUploads()).build());
	}

	@Override
	protected void doDelete(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		String[] seg = segments(req);
		if (seg.length == 1) {
			long projectId = service().destroy(id(seg[0]), user, access);
			String identifier = app().db().queryOne(PreparedSql.of("select identifier from projects where id = ?", projectId),
					r -> r.getString(1)).orElse("");
			ApiSupport.ok(res, Json.createObjectBuilder().add("id", id(seg[0])).add("project", identifier).build());
		} else if (seg.length == 3 && seg[1].equals("comments")) {
			service().deleteComment(id(seg[0]), id(seg[2]), user, access);
			ApiSupport.ok(res, Json.createObjectBuilder().add("id", id(seg[2])).build());
		} else {
			throw new NotFoundException(req.getPathInfo());
		}
	}
}
