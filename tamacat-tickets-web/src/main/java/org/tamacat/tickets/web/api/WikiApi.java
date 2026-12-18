/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.format.FormatContext;
import org.tamacat.tickets.format.TextFormatter;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;
import org.tamacat.tickets.wiki.WikiEditService;
import org.tamacat.tickets.wiki.WikiService;
import org.tamacat.tickets.wiki.WikiService.Page;

/**
 * The wiki of a project (T-201). The page title is a query parameter ({@code title}; blank is
 * the start page), so any title fits.
 *
 * <pre>
 * GET    /api/wiki/{project}/pages                       the page list (tree) and the rights
 * GET    /api/wiki/{project}/page?title=&amp;version=        a page (or the form of a new page)
 * GET    /api/wiki/{project}/history?title=&amp;offset=
 * GET    /api/wiki/{project}/diff?title=&amp;version=&amp;version_from=
 * PUT    /api/wiki/{project}/page?title=   {"page": {"text", "comments", "version", "parent_id", "is_start_page",
 *                                                     "deleted_attachment_ids", "uploads"}}
 * POST   /api/wiki/{project}/rename?title= {"page": {"title", "parent_id", "redirect_existing_links", "wiki_id", "is_start_page"}}
 * POST   /api/wiki/{project}/protect?title= {"protected": true}
 * POST   /api/wiki/{project}/attachments?title= {"uploads": [...]}
 * DELETE /api/wiki/{project}/page?title=&amp;todo=nullify|destroy|reassign&amp;reassign_to_id=
 * DELETE /api/wiki/{project}/version?title=&amp;version=
 * </pre>
 */
@WebServlet(urlPatterns = { "/api/wiki/*" })
public class WikiApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	/** The project, its wiki and the viewer. */
	private record Ctx(UserAccount user, AccessControl access, Project project, WikiService.Wiki wiki, WikiService service) {
	}

	private Ctx ctx(HttpServletRequest req, String projectKey) {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		WikiService service = new WikiService(app().db());
		Project p = service.project(projectKey, access);
		WikiService.Wiki wiki = service.wiki(p.id()).orElseThrow(() -> new NotFoundException("wiki"));
		if (!access.allowedTo("view_wiki_pages", p.id())) {
			throw new ForbiddenException();
		}
		return new Ctx(user, access, p, wiki, service);
	}

	private static String title(HttpServletRequest req) {
		String t = req.getParameter("title");
		return t == null ? "" : t;
	}

	private static Integer intParam(HttpServletRequest req, String name) {
		String v = req.getParameter(name);
		if (v == null || v.isBlank()) {
			return null;
		}
		try {
			return Integer.valueOf(v.strip());
		} catch (NumberFormatException e) {
			throw new BadRequestException(name);
		}
	}

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		if (seg.length != 2) {
			throw new NotFoundException(req.getRequestURI());
		}
		Ctx c = ctx(req, seg[0]);
		switch (seg[1]) {
		case "pages" -> pages(res, c);
		case "page" -> page(req, res, c);
		case "history" -> history(req, res, c);
		case "diff" -> diff(req, res, c);
		default -> throw new NotFoundException(req.getRequestURI());
		}
	}

	private JsonObjectBuilder rights(Ctx c, Page page) {
		WikiEditService.Rights r = WikiEditService.rights(c.access(), c.project().id(), page);
		return Json.createObjectBuilder().add("viewEdits", r.viewEdits()).add("edit", r.edit()).add("rename", r.rename())
				.add("delete", r.delete()).add("protect", r.protect()).add("manage", r.manage()).add("deleteAttachments", r.deleteAttachments())
				.add("watch", false);
	}

	private JsonObjectBuilder project(Ctx c) {
		return Json.createObjectBuilder().add("id", c.project().id()).add("identifier", c.project().identifier())
				.add("name", c.project().name()).add("startPage", c.wiki().startPage());
	}

	private static JsonObjectBuilder pageJson(Page p, Map<Long, String> titles) {
		JsonObjectBuilder b = Json.createObjectBuilder().add("id", p.id()).add("title", p.title()).add("prettyTitle", p.prettyTitle())
				.add("protected", p.isProtected());
		if (p.parentId() == null) {
			b.addNull("parentId");
		} else {
			b.add("parentId", p.parentId());
			ApiSupport.addNullable(b, "parentTitle", titles.get(p.parentId()));
		}
		if (p.version() == null) {
			b.addNull("version");
		} else {
			b.add("version", p.version());
		}
		ApiSupport.addInstant(b, "updatedOn", p.updatedOn());
		ApiSupport.addInstant(b, "createdOn", p.createdOn());
		return b;
	}

	private void pages(HttpServletResponse res, Ctx c) throws IOException {
		List<Page> pages = c.service().pages(c.wiki().id());
		Map<Long, String> titles = new HashMap<>();
		pages.forEach(p -> titles.put(p.id(), p.title()));
		JsonArrayBuilder arr = Json.createArrayBuilder();
		pages.forEach(p -> arr.add(pageJson(p, titles)));
		ApiSupport.ok(res, Json.createObjectBuilder().add("project", project(c)).add("pages", arr)
				.add("rights", rights(c, null)).build());
	}

	private void page(HttpServletRequest req, HttpServletResponse res, Ctx c) throws IOException {
		Integer version = intParam(req, "version");
		var found = c.service().find(c.wiki(), title(req), true);
		long pid = c.project().id();
		JsonObjectBuilder b = Json.createObjectBuilder().add("project", project(c));
		if (found.isEmpty()) {
			// show: a new page opens the form when the user may edit it, else 404
			String t = WikiService.titleize(title(req).isBlank() ? c.wiki().startPage() : title(req));
			WikiEditService.Rights r = WikiEditService.rights(c.access(), pid, null);
			if (version != null || !r.edit() || t.isEmpty()) {
				throw new NotFoundException("wiki page");
			}
			ApiSupport.ok(res, b.add("newPage", true).add("page", Json.createObjectBuilder().add("title", t).add("prettyTitle",
					WikiService.prettyTitle(t))).add("text", initialText(t)).add("rights", rights(c, null))
					.add("parentCandidates", parentCandidates(c, null)).build());
			return;
		}
		if (version != null && !c.access().allowedTo("view_wiki_edits", pid)) {
			throw new ForbiddenException();
		}
		Page page = found.get().page();
		WikiService.Version v = c.service().version(page, version).orElseThrow(() -> new NotFoundException("version"));
		List<org.tamacat.tickets.attachment.AttachmentService.Attachment> files = attachments(page);
		List<FormatContext.AttachmentRef> refs = files.stream()
				.map(a -> new FormatContext.AttachmentRef(a.id(), a.filename(), a.description(), a.createdOn())).toList();
		String html = new TextFormatter(app().db(), app().settings()).toHtml(v.text(),
				new FormatContext(c.access(), c.user(), pid, refs, req.getContextPath(), new FormatContext.WikiPageRef(page.id(), page.title(),
						version == null || (page.version() != null && v.version() == page.version()))).withLocale(
								org.tamacat.tickets.web.WebSession.locale(req)));
		Map<Long, String> titles = new HashMap<>();
		List<Page> ancestors = c.service().ancestors(page);
		JsonArrayBuilder anc = Json.createArrayBuilder();
		for (int i = ancestors.size() - 1; i >= 0; i--) {
			anc.add(Json.createObjectBuilder().add("title", ancestors.get(i).title()).add("prettyTitle", ancestors.get(i).prettyTitle()));
		}
		ancestors.forEach(a -> titles.put(a.id(), a.title()));
		JsonObjectBuilder ver = Json.createObjectBuilder().add("version", v.version()).add("current", version == null
				|| (page.version() != null && v.version() == page.version()));
		ApiSupport.addNullable(ver, "author", v.authorName());
		ApiSupport.addNullable(ver, "comments", v.comments());
		ApiSupport.addInstant(ver, "updatedOn", v.updatedOn());
		c.service().neighbour(page, v.version(), true).ifPresentOrElse(n -> ver.add("previous", n), () -> ver.addNull("previous"));
		c.service().neighbour(page, v.version(), false).ifPresentOrElse(n -> ver.add("next", n), () -> ver.addNull("next"));
		JsonArrayBuilder atts = Json.createArrayBuilder();
		Map<Long, String> authors = authorNames(files);
		files.forEach(a -> {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", a.id()).add("filename", a.filename()).add("filesize", a.filesize());
			ApiSupport.addNullable(o, "description", a.description());
			ApiSupport.addNullable(o, "author", authors.get(a.authorId()));
			ApiSupport.addInstant(o, "createdOn", a.createdOn());
			o.add("thumbnail", org.tamacat.tickets.attachment.Thumbnails.thumbnailable(a.filename()));
			atts.add(o);
		});
		JsonArrayBuilder children = Json.createArrayBuilder();
		c.service().children(page.id()).forEach(ch -> children.add(Json.createObjectBuilder().add("title", ch.title())
				.add("prettyTitle", ch.prettyTitle())));
		ApiSupport.ok(res, b.add("newPage", false).add("redirected", found.get().redirected()).add("page", pageJson(page, titles))
				.add("ancestors", anc).add("children", children).add("content", ver).add("text", v.text()).add("html", html)
				.add("attachments", atts).add("thumbnails", ApiSupport.thumbnails(app().attachments().thumbnails())).add("rights", rights(c, page)).add("isStartPage", page.title().equals(c.wiki().startPage()))
				.add("parentCandidates", parentCandidates(c, page)).add("wikis", moveTargets(c)).build());
	}

	/** initial_page_content: "# Title" for CommonMark, "h1. Title" for Textile. */
	private String initialText(String title) {
		String formatting = app().settings().raw("text_formatting").orElse("common_mark");
		return ("textile".equals(formatting) ? "h1. " : "# ") + WikiService.prettyTitle(title);
	}

	/** The pages a page may have as parent: all but itself and its descendants. */
	private JsonArrayBuilder parentCandidates(Ctx c, Page page) {
		Set<Long> excluded = new HashSet<>();
		if (page != null) {
			excluded.add(page.id());
			c.service().descendants(page).forEach(d -> excluded.add(d.id()));
		}
		JsonArrayBuilder arr = Json.createArrayBuilder();
		c.service().pages(c.wiki().id()).stream().filter(p -> !excluded.contains(p.id()))
				.forEach(p -> arr.add(Json.createObjectBuilder().add("id", p.id()).add("title", p.title()).add("prettyTitle", p.prettyTitle())));
		return arr;
	}

	/** wiki_page_wiki_options_for_select: the wikis of the projects where the user may rename pages. */
	private JsonArrayBuilder moveTargets(Ctx c) {
		JsonArrayBuilder arr = Json.createArrayBuilder();
		app().db().queryList(PreparedSql.of("select w.id, p.id, p.name from wikis w join projects p on p.id = w.project_id"
				+ " where p.status <> 9 order by p.lft, p.id"), r -> new Object[] { r.getLong(1), r.getLong(2), r.getString(3) }).forEach(x -> {
					if (c.access().allowedTo("rename_wiki_pages", (Long) x[1])) {
						arr.add(Json.createObjectBuilder().add("id", (Long) x[0]).add("projectId", (Long) x[1]).add("name", (String) x[2]));
					}
				});
		return arr;
	}

	private List<org.tamacat.tickets.attachment.AttachmentService.Attachment> attachments(Page page) {
		List<Long> ids = app().db().queryList(PreparedSql.of("select id from attachments where container_type = 'WikiPage' and container_id = ?"
				+ " order by created_on, id", page.id()), r -> r.getLong(1));
		List<org.tamacat.tickets.attachment.AttachmentService.Attachment> out = new ArrayList<>();
		ids.forEach(id -> app().attachments().find(id).ifPresent(out::add));
		return out;
	}

	private Map<Long, String> authorNames(List<org.tamacat.tickets.attachment.AttachmentService.Attachment> files) {
		UserNames names = UserNames.of(app().db());
		Map<Long, String> m = new HashMap<>();
		for (var a : files) {
			m.computeIfAbsent(a.authorId(), id -> app().users().findById(id).map(u -> u.displayName(names)).orElse(null));
		}
		return m;
	}

	private void history(HttpServletRequest req, HttpServletResponse res, Ctx c) throws IOException {
		if (!c.access().allowedTo("view_wiki_edits", c.project().id())) {
			throw new ForbiddenException();
		}
		Page page = existing(c, req);
		Integer offset = intParam(req, "offset");
		int limit = 25;
		JsonArrayBuilder arr = Json.createArrayBuilder();
		c.service().history(page, offset == null ? 0 : Math.max(0, offset), limit).forEach(h -> {
			JsonObjectBuilder o = Json.createObjectBuilder().add("version", h.version());
			ApiSupport.addNullable(o, "author", h.authorName());
			ApiSupport.addNullable(o, "comments", h.comments());
			ApiSupport.addInstant(o, "updatedOn", h.updatedOn());
			arr.add(o);
		});
		ApiSupport.ok(res, Json.createObjectBuilder().add("project", project(c)).add("page", pageJson(page, Map.of()))
				.add("versions", arr).add("total", c.service().versionCount(page)).add("limit", limit).add("rights", rights(c, page)).build());
	}

	private void diff(HttpServletRequest req, HttpServletResponse res, Ctx c) throws IOException {
		if (!c.access().allowedTo("view_wiki_edits", c.project().id())) {
			throw new ForbiddenException();
		}
		Page page = existing(c, req);
		WikiService.Diff d = c.service().diff(page, intParam(req, "version"), intParam(req, "version_from"))
				.orElseThrow(() -> new NotFoundException("diff"));
		ApiSupport.ok(res, Json.createObjectBuilder().add("project", project(c)).add("page", pageJson(page, Map.of()))
				.add("to", versionJson(d.to())).add("from", versionJson(d.from())).add("html", d.html()).build());
	}

	private static JsonObjectBuilder versionJson(WikiService.Version v) {
		JsonObjectBuilder o = Json.createObjectBuilder().add("version", v.version());
		ApiSupport.addNullable(o, "author", v.authorName());
		ApiSupport.addNullable(o, "comments", v.comments());
		ApiSupport.addInstant(o, "updatedOn", v.updatedOn());
		return o;
	}

	private static Page existing(Ctx c, HttpServletRequest req) {
		return c.service().find(c.wiki(), title(req), true).map(WikiService.Found::page)
				.orElseThrow(() -> new NotFoundException("wiki page"));
	}

	// ---- changes ----------------------------------------------------------------------------------

	private WikiEditService edit() {
		return new WikiEditService(app().db(), app().settings(), app().clock(), app().attachments());
	}

	@Override
	protected void doPut(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		if (seg.length != 2 || !seg[1].equals("page")) {
			throw new NotFoundException(req.getRequestURI());
		}
		UserAccount user = user(req);
		JsonObject body = ApiSupport.readObject(req, 4 * 1024 * 1024);
		Map<String, Object> params = IssuesApi.params(body.getJsonObject("page"));
		WikiEditService.Saved s = edit().save(seg[0], title(req), user, params);
		ApiSupport.ok(res, saved(s));
	}

	private static JsonObject saved(WikiEditService.Saved s) {
		return Json.createObjectBuilder().add("id", s.pageId()).add("title", s.title()).add("version", s.version()).add("created", s.created())
				.add("failedUploads", s.failedUploads()).build();
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		if (seg.length != 2) {
			throw new NotFoundException(req.getRequestURI());
		}
		UserAccount user = user(req);
		JsonObject body = ApiSupport.readObject(req);
		switch (seg[1]) {
		case "rename" -> ApiSupport.ok(res, saved(edit().rename(seg[0], title(req), user, IssuesApi.params(body.getJsonObject("page")))));
		case "protect" -> {
			edit().protect(seg[0], title(req), user, ApiSupport.bool(body, "protected", false));
			ApiSupport.ok(res, Json.createObjectBuilder().add("protected", ApiSupport.bool(body, "protected", false)).build());
		}
		case "attachments" -> {
			Object uploads = IssuesApi.params(body).get("uploads");
			int failed = edit().addAttachments(seg[0], title(req), user, uploads);
			ApiSupport.ok(res, Json.createObjectBuilder().add("failedUploads", failed).build());
		}
		default -> throw new NotFoundException(req.getRequestURI());
		}
	}

	@Override
	protected void doDelete(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		if (seg.length != 2) {
			throw new NotFoundException(req.getRequestURI());
		}
		UserAccount user = user(req);
		switch (seg[1]) {
		case "page" -> {
			String todo = req.getParameter("todo");
			WikiEditService.Todo t = todo == null || todo.isBlank() ? null : switch (todo) {
			case "nullify" -> WikiEditService.Todo.NULLIFY;
			case "destroy" -> WikiEditService.Todo.DESTROY;
			case "reassign" -> WikiEditService.Todo.REASSIGN;
			default -> throw new BadRequestException("todo");
			};
			Integer to = intParam(req, "reassign_to_id");
			try {
				edit().destroy(seg[0], title(req), user, t, to == null ? null : to.longValue());
			} catch (WikiEditService.ChildrenException e) {
				// the children decision is needed: 409 with the number of pages below
				ApiSupport.write(res, HttpServletResponse.SC_CONFLICT, Json.createObjectBuilder().add("error", "error.wiki.children")
						.add("descendants", e.descendants()).build());
				return;
			}
			ApiSupport.ok(res, Json.createObjectBuilder().add("deleted", true).build());
		}
		case "version" -> {
			Integer v = intParam(req, "version");
			if (v == null) {
				throw new BadRequestException("version");
			}
			edit().destroyVersion(seg[0], title(req), user, v);
			ApiSupport.ok(res, Json.createObjectBuilder().add("deleted", true).build());
		}
		default -> throw new NotFoundException(req.getRequestURI());
		}
	}
}
