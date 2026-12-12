/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.util.List;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.file.FileService;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.user.UserAccount;

/**
 * Files (T-604), Redmine's {@code FilesController}.
 *
 * <pre>
 * GET  /api/files?project=&amp;sort=filename|created_on|size|downloads[:desc]   the project's and its versions' files
 * GET  /api/files/new?project=                                       the versions to add files to
 * POST /api/files?project=   {"version_id": null|id, "uploads": [...]}   201 with the ids added
 * </pre>
 * A file is deleted with {@code DELETE /api/attachments/{id}} ({@code manage_files}).
 */
@WebServlet(urlPatterns = { "/api/files", "/api/files/*" })
public class FilesApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	private FileService service() {
		return new FileService(app().db(), app().attachments());
	}

	private Project project(String key, AccessControl access) {
		return new ProjectOverviewService(app().db(), app().settings()).visibleProject(key == null ? "" : key, access);
	}

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		String[] seg = segments(req);
		Project p = project(req.getParameter("project"), access);
		boolean manage = user != null && access.allowedTo("manage_files", p.id());
		if (seg.length == 0) {
			// sort_init 'filename', 'asc'; sort_update: the date, size and downloads default to desc in the headers
			String sort = req.getParameter("sort") == null ? "filename" : req.getParameter("sort");
			String[] parts = sort.split(":", 2);
			String key = FileService.SORTS.contains(parts[0]) ? parts[0] : "filename";
			boolean desc = parts.length > 1 && parts[1].equals("desc");
			JsonArrayBuilder cs = Json.createArrayBuilder();
			for (FileService.Container c : service().containers(p.id(), access, key, desc)) {
				if (c.files().isEmpty()) {
					continue; // next if container.attachments.empty?
				}
				JsonObjectBuilder co = Json.createObjectBuilder().add("type", c.type()).add("id", c.id());
				ApiSupport.addNullable(co, "version", c.versionName());
				JsonArrayBuilder fs = Json.createArrayBuilder();
				for (FileService.FileRow f : c.files()) {
					JsonObjectBuilder o = Json.createObjectBuilder().add("id", f.id()).add("filename", f.filename()).add("filesize", f.filesize())
							.add("downloads", f.downloads()).add("digestType", f.digestType());
					ApiSupport.addNullable(o, "digest", f.digest());
					ApiSupport.addNullable(o, "description", f.description());
					ApiSupport.addNullable(o, "author", f.authorName());
					ApiSupport.addInstant(o, "createdOn", f.createdOn());
					fs.add(o);
				}
				cs.add(co.add("files", fs));
			}
			ApiSupport.ok(res, Json.createObjectBuilder().add("project", projectJson(p)).add("containers", cs)
					.add("sort", key + (desc ? ":desc" : "")).add("manage", manage).build());
		} else if (seg.length == 1 && seg[0].equals("new")) {
			if (!manage) {
				throw new ForbiddenException();
			}
			JsonArrayBuilder vs = Json.createArrayBuilder();
			service().versions(p.id()).forEach(v -> vs.add(Json.createObjectBuilder().add("id", v.id()).add("name", v.name())));
			ApiSupport.ok(res, Json.createObjectBuilder().add("project", projectJson(p)).add("versions", vs).build());
		} else {
			throw new NotFoundException(req.getPathInfo());
		}
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		if (segments(req).length != 0) {
			throw new NotFoundException(req.getPathInfo());
		}
		Project p = project(req.getParameter("project"), access);
		JsonObject body = ApiSupport.readObject(req);
		Long versionId = body.containsKey("version_id") && !body.isNull("version_id") ? body.getJsonNumber("version_id").longValue() : null;
		Object uploads = body.containsKey("uploads") ? IssuesApi.params(Json.createObjectBuilder().add("uploads", body.get("uploads")).build())
				.get("uploads") : null;
		List<Long> ids = service().create(p.id(), versionId, user, access, uploads);
		JsonArrayBuilder a = Json.createArrayBuilder();
		ids.forEach(a::add);
		ApiSupport.write(res, HttpServletResponse.SC_CREATED, Json.createObjectBuilder().add("ids", a).add("project", p.identifier()).build());
	}

	private static JsonObjectBuilder projectJson(Project p) {
		return Json.createObjectBuilder().add("id", p.id()).add("identifier", p.identifier()).add("name", p.name());
	}
}
