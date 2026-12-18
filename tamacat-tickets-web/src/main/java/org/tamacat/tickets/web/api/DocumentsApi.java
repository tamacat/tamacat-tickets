/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.document.DocumentService;
import org.tamacat.tickets.document.DocumentService.Document;
import org.tamacat.tickets.format.FormatContext;
import org.tamacat.tickets.format.TextFormatter;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;
import org.tamacat.tickets.web.WebSession;

/**
 * Documents (T-603), Redmine's {@code DocumentsController}.
 *
 * <pre>
 * GET    /api/documents?project=          the project's documents (the screen groups them)
 * GET    /api/documents/new?project=      the categories and the custom fields of a new document
 * GET    /api/documents/{id}              a document, its files and custom fields
 * GET    /api/documents/{id}/edit         a document with the categories and custom fields
 * POST   /api/documents?project=          {"document": {"category_id", "title", "description", "custom_field_values", "uploads"}}
 * PUT    /api/documents/{id}              {"document": {...}}
 * DELETE /api/documents/{id}
 * POST   /api/documents/{id}/attachments  {"uploads": [...]} (add_attachment)
 * </pre>
 */
@WebServlet(urlPatterns = { "/api/documents", "/api/documents/*" })
public class DocumentsApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	private DocumentService service() {
		return new DocumentService(app().db(), app().clock(), app().attachments());
	}

	private Project project(String key, AccessControl access) {
		return new ProjectOverviewService(app().db(), app().settings()).visibleProject(key == null ? "" : key, access);
	}

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		String[] seg = segments(req);
		DocumentService s = service();
		if (seg.length == 0) {
			Project p = project(req.getParameter("project"), access);
			List<Document> docs = s.documents(p.id(), access);
			JsonArrayBuilder a = Json.createArrayBuilder();
			for (Document d : docs) {
				a.add(documentJson(d).add("html", html(req, access, user, d.projectId(), truncateLines(d.description()), List.of())));
			}
			DocumentService.Rights r = s.rights(user, access, p.id());
			ApiSupport.ok(res, Json.createObjectBuilder().add("project", projectJson(p.id(), p.identifier(), p.name())).add("documents", a)
					.add("rights", rightsJson(r)).build());
		} else if (seg.length == 1 && seg[0].equals("new")) {
			Project p = project(req.getParameter("project"), access);
			if (!s.rights(user, access, p.id()).add()) {
				throw new org.tamacat.tickets.common.ForbiddenException();
			}
			JsonObjectBuilder o = Json.createObjectBuilder().add("project", projectJson(p.id(), p.identifier(), p.name()))
					.add("categories", categories(s)).add("fields", fields(s.fields(null, p.id(), access)));
			s.defaultCategory().ifPresentOrElse(c -> o.add("defaultCategoryId", c.id()), () -> o.addNull("defaultCategoryId"));
			ApiSupport.ok(res, o.build());
		} else if (seg.length == 1) {
			Document d = s.find(id(seg[0]), access);
			List<AttachmentService.Attachment> files = s.attachments(List.of(d.id())).getOrDefault(d.id(), List.of());
			List<FormatContext.AttachmentRef> refs = files.stream()
					.map(a -> new FormatContext.AttachmentRef(a.id(), a.filename(), a.description(), a.createdOn())).toList();
			DocumentService.Rights r = s.rights(user, access, d.projectId());
			ApiSupport.ok(res, Json.createObjectBuilder().add("document", documentJson(d)
					.add("html", html(req, access, user, d.projectId(), d.description(), refs)))
					.add("project", projectJson(d.projectId(), d.projectIdentifier(), d.projectName()))
					.add("fields", fields(s.fields(d.id(), d.projectId(), access))).add("attachments", attachmentsJson(files))
					.add("thumbnails", ApiSupport.thumbnails(app().attachments().thumbnails())).add("rights", rightsJson(r))
					// add_attachment: add_documents or edit_documents
					.add("addFiles", r.add() || r.edit()).build());
		} else if (seg.length == 2 && seg[1].equals("edit")) {
			Document d = s.find(id(seg[0]), access);
			if (!s.rights(user, access, d.projectId()).edit()) {
				throw new org.tamacat.tickets.common.ForbiddenException();
			}
			ApiSupport.ok(res, Json.createObjectBuilder().add("document", documentJson(d))
					.add("project", projectJson(d.projectId(), d.projectIdentifier(), d.projectName())).add("categories", categories(s))
					.add("fields", fields(s.fields(d.id(), d.projectId(), access))).build());
		} else {
			throw new NotFoundException(req.getPathInfo());
		}
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		String[] seg = segments(req);
		JsonObject body = ApiSupport.readObject(req);
		if (seg.length == 0) {
			Project p = project(req.getParameter("project"), access);
			DocumentService.Saved saved = service().create(p.id(), user, access, params(body));
			ApiSupport.write(res, HttpServletResponse.SC_CREATED, Json.createObjectBuilder().add("id", saved.id())
					.add("failedUploads", saved.failedUploads()).build());
		} else if (seg.length == 2 && seg[1].equals("attachments")) {
			Object uploads = body.containsKey("uploads") ? IssuesApi.params(Json.createObjectBuilder().add("uploads", body.get("uploads")).build())
					.get("uploads") : null;
			DocumentService.Saved saved = service().addAttachments(id(seg[0]), user, access, uploads);
			ApiSupport.ok(res, Json.createObjectBuilder().add("id", saved.id()).add("failedUploads", saved.failedUploads()).build());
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
		service().update(id(seg[0]), user, app().access(user), params(ApiSupport.readObject(req)));
		ApiSupport.ok(res, Json.createObjectBuilder().add("id", id(seg[0])).build());
	}

	@Override
	protected void doDelete(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getPathInfo());
		}
		Document d = service().find(id(seg[0]), access);
		service().destroy(d.id(), user, access);
		ApiSupport.ok(res, Json.createObjectBuilder().add("id", d.id()).add("project", d.projectIdentifier()).build());
	}

	// ---- JSON -----------------------------------------------------------------------------------

	private static Map<String, Object> params(JsonObject body) {
		JsonObject o = body.getJsonObject("document");
		return o == null ? new HashMap<>() : IssuesApi.params(o);
	}

	private static JsonObjectBuilder projectJson(long id, String identifier, String name) {
		return Json.createObjectBuilder().add("id", id).add("identifier", identifier).add("name", name);
	}

	private static JsonObjectBuilder rightsJson(DocumentService.Rights r) {
		return Json.createObjectBuilder().add("add", r.add()).add("edit", r.edit()).add("delete", r.delete());
	}

	private static JsonObjectBuilder documentJson(Document d) {
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", d.id()).add("title", d.title() == null ? "" : d.title())
				.add("description", d.description() == null ? "" : d.description()).add("categoryId", d.categoryId())
				.add("category", d.categoryName() == null ? "" : d.categoryName());
		if (d.categoryPosition() == null) {
			o.addNull("categoryPosition");
		} else {
			o.add("categoryPosition", d.categoryPosition());
		}
		ApiSupport.addInstant(o, "createdOn", d.createdOn());
		ApiSupport.addInstant(o, "updatedOn", d.updatedOn());
		if (d.lastAuthorId() == null) {
			o.addNull("lastAuthor");
		} else {
			o.add("lastAuthor", Json.createObjectBuilder().add("id", d.lastAuthorId()).add("name", d.lastAuthorName() == null ? "" : d.lastAuthorName()));
		}
		return o;
	}

	private static JsonArrayBuilder categories(DocumentService s) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		s.categories().forEach(c -> a.add(Json.createObjectBuilder().add("id", c.id()).add("name", c.name()).add("active", c.active())));
		return a;
	}

	private static JsonArrayBuilder fields(List<DocumentService.Field> fields) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (DocumentService.Field f : fields) {
			JsonArrayBuilder pv = Json.createArrayBuilder();
			f.possibleValues().forEach(pv::add);
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", f.id()).add("name", f.name()).add("format", f.format())
					.add("required", f.required()).add("possibleValues", pv);
			ApiSupport.addNullable(o, "value", f.value());
			a.add(o);
		}
		return a;
	}

	private JsonArrayBuilder attachmentsJson(List<AttachmentService.Attachment> files) {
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
		return atts;
	}

	private String html(HttpServletRequest req, AccessControl access, UserAccount user, long projectId, String text,
			List<FormatContext.AttachmentRef> refs) {
		return new TextFormatter(app().db(), app().settings()).toHtml(text == null ? "" : text,
				new FormatContext(access, user, projectId, refs, req.getContextPath()).withLocale(WebSession.locale(req)));
	}

	private static final Pattern TRUNCATE = Pattern.compile("\\A(.{250}.*?)$", Pattern.DOTALL | Pattern.MULTILINE);

	/** {@code truncate_lines}: 250 characters, then to the end of that line, and "...". */
	static String truncateLines(String s) {
		if (s == null) {
			return "";
		}
		Matcher m = TRUNCATE.matcher(s);
		return m.find() ? m.group(1) + "..." : s;
	}
}
