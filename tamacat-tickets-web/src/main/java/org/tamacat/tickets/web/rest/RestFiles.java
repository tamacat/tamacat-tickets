/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;

import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.file.FileService;
import org.tamacat.tickets.project.Project;

/**
 * Files (T-604): {@code GET /projects/:id/files.json} and {@code POST /projects/:id/files.json}
 * ({@code FilesController}, {@code files/index.api.rsb}). The upload answers 204; nothing attached
 * (no file, an unknown token) answers 404 without a body as Redmine does (its {@code bad_request}
 * has no API template). An unknown version also answers 404 (Redmine fails with 500).
 */
final class RestFiles {

	private RestFiles() {
	}

	private static FileService service(Rest r) {
		return new FileService(r.db(), r.app.attachments());
	}

	static void index(Rest r, String projectKey) throws IOException {
		Project p = r.project(projectKey, "view_files");
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (FileService.Container c : service(r).containers(p.id(), r.access, "filename", false)) {
			for (FileService.FileRow f : c.files()) {
				JsonObjectBuilder o = r.attachment(new Rest.AttachmentRow(f.id(), f.filename(), f.filesize(), f.contentType(), f.description(),
						f.authorId(), f.createdOn(), c.type(), c.id()));
				if ("Version".equals(c.type())) {
					o.add("version", Rest.idName(c.id(), c.versionName()));
				}
				Rest.text(o, "digest", f.digest());
				o.add("downloads", f.downloads());
				a.add(o);
			}
		}
		r.ok(Json.createObjectBuilder().add("files", a).build());
	}

	/** {@code save_attachments}: a hash by its keys, the numbers last and in their order. */
	static Object attachments(Object v) {
		if (!(v instanceof Map<?, ?> m)) {
			return v;
		}
		List<Map.Entry<?, ?>> entries = new java.util.ArrayList<>(m.entrySet());
		entries.sort((x, y) -> {
			long a = Rest.rubyToI(String.valueOf(x.getKey()));
			long b = Rest.rubyToI(String.valueOf(y.getKey()));
			if (a > 0 && b > 0) {
				return Long.compare(a, b);
			}
			if (a > 0 || b > 0) {
				return a > 0 ? 1 : -1;
			}
			return FileService.rubyCompare(String.valueOf(x.getKey()), String.valueOf(y.getKey()));
		});
		return entries.stream().map(Map.Entry::getValue).toList();
	}

	static void create(Rest r, String projectKey) throws IOException {
		Project p = new org.tamacat.tickets.project.ProjectRepository(r.db()).find(projectKey).orElseThrow(RestStatus::notFound);
		Map<String, Object> file = r.attributes("file");
		Object version = r.body().get("version_id") != null ? Rest.jsonParam(r.body().get("version_id"))
				: r.param("version_id") != null ? r.param("version_id") : file.get("version_id");
		Long versionId = null;
		if (version != null && !String.valueOf(version).isBlank()) {
			try {
				versionId = Long.parseLong(String.valueOf(version).strip());
			} catch (NumberFormatException e) {
				throw RestStatus.notFound();
			}
		}
		// params[:attachments] (an array, or a hash sorted as save_attachments does), else params[:file]
		Object uploads = r.body().get("attachments") != null ? attachments(Rest.jsonParam(r.body().get("attachments")))
				: file.get("token") == null ? null : List.of(file);
		try {
			service(r).create(p.id(), versionId, r.user, r.access, uploads);
		} catch (ValidationException | NotFoundException e) {
			throw RestStatus.notFound();
		}
		r.noContent();
	}
}
