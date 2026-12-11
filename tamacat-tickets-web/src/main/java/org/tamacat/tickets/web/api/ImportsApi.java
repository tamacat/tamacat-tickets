/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.imports.CsvFile;
import org.tamacat.tickets.imports.ImportFileException;
import org.tamacat.tickets.imports.ImportSettings;
import org.tamacat.tickets.imports.IssueImportService;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.web.ErrorMessages;

/**
 * The issue import (T-502), Redmine's {@code ImportsController} with the file kept in the browser:
 * each request carries the file ({@code "file"}: Base64, at most 5 MiB).
 * <pre>
 * POST /api/imports/issues/defaults {file, project}             the guessed settings (project: identifier or id)
 * POST /api/imports/issues/mapping  {file, settings, mapping}   headers, first rows, projects, trackers, fields, mapping
 * POST /api/imports/issues          {file, settings, mapping}   starts the import and runs it (10 seconds at most)
 * POST /api/imports/{id}/run        {file}                      runs it again from where it stopped
 * GET  /api/imports/{id}                                        the result: saved issues, failed rows
 * </pre>
 * A file that does not read with the settings answers 422 {@code {"error": key, "value": ...}}.
 * The user needs {@code import_issues} and {@code add_issues} (403); an import is only its user's (404).
 */
@WebServlet(urlPatterns = { "/api/imports", "/api/imports/*" })
public class ImportsApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	/** Base64 of the largest file, and the rest of the body. */
	private static final long MAX_BODY = (IssueImportService.MAX_FILE_SIZE + 2) / 3 * 4L + 64 * 1024;

	private IssueImportService service() {
		return new IssueImportService(app().db(), app().settings(), app().clock(), app().issueEdit());
	}

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getPathInfo());
		}
		IssueImportService.Result r = service().result(app().access(user), user, seg[0]);
		JsonArrayBuilder saved = Json.createArrayBuilder();
		r.saved().forEach(s -> saved.add(Json.createObjectBuilder().add("position", s.position()).add("id", s.issueId())
				.add("tracker", nz(s.tracker())).add("status", nz(s.status())).add("subject", nz(s.subject()))));
		JsonArrayBuilder failed = Json.createArrayBuilder();
		r.failed().forEach(f -> failed.add(Json.createObjectBuilder().add("position", f.position()).add("message", nz(f.message()))));
		ApiSupport.ok(res, Json.createObjectBuilder().add("id", r.id()).add("type", "issues").add("total", r.total())
				.add("finished", r.finished()).add("saved", saved).add("failed", failed).build());
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		String[] seg = segments(req);
		AccessControl access = app().access(user);
		if (!IssueImportService.authorized(access)) {
			throw new org.tamacat.tickets.common.ForbiddenException();
		}
		JsonObject body = ApiSupport.readObject(req, MAX_BODY);
		byte[] file = file(body);
		if (file == null) {
			ApiSupport.write(res, 422, Json.createObjectBuilder().add("error", "error.import.noFile").build());
			return;
		}
		if (file.length > IssueImportService.MAX_FILE_SIZE) {
			ApiSupport.write(res, 422, Json.createObjectBuilder().add("error", "error.import.tooLarge").build());
			return;
		}
		// l(): the request's language (the user's, else the one chosen in the browser); lu(user) is the service's
		String lang = org.tamacat.tickets.web.WebSession.locale(req).startsWith("ja") ? "ja" : "en";
		IssueImportService s = service();
		try {
			if (seg.length == 2 && seg[0].equals("issues") && seg[1].equals("defaults")) {
				// the project of the page: an identifier or an id
				String project = ApiSupport.str(body, "project");
				Long projectId = project == null || project.isBlank() ? null
						: app().db().queryOne(org.tamacat.dao.PreparedSql.of("select id from projects where identifier = ? or id = ?", project,
								project.matches("\\d{1,18}") ? Long.parseLong(project) : -1L), r -> r.getLong(1)).orElse(null);
				ApiSupport.ok(res, settingsJson(s.defaults(access, user, file, projectId)).build());
			} else if (seg.length == 2 && seg[0].equals("issues") && seg[1].equals("mapping")) {
				IssueImportService.Mapping m = s.mapping(access, user, file, settings(body).validate(), lang);
				ApiSupport.ok(res, mappingJson(m));
			} else if (seg.length == 1 && seg[0].equals("issues")) {
				ApiSupport.ok(res, progressJson(s.start(access, user, file, settings(body), lang, e -> ErrorMessages.join(app().db(), lang, e))));
			} else if (seg.length == 2 && seg[1].equals("run")) {
				ApiSupport.ok(res, progressJson(s.resume(access, user, seg[0], file, lang, e -> ErrorMessages.join(app().db(), lang, e))));
			} else {
				throw new NotFoundException(req.getPathInfo());
			}
		} catch (ImportFileException e) {
			JsonObjectBuilder b = Json.createObjectBuilder().add("error", e.key());
			if (e.value() != null) {
				b.add("value", e.value());
			}
			ApiSupport.write(res, 422, b.build());
		}
	}

	private static byte[] file(JsonObject body) {
		String f = ApiSupport.str(body, "file");
		if (f == null || f.isEmpty()) {
			return null;
		}
		try {
			return Base64.getDecoder().decode(f);
		} catch (IllegalArgumentException e) {
			throw new BadRequestException("file must be Base64");
		}
	}

	/** {@code import_settings}: the settings and the mapping of the body. */
	private static ImportSettings settings(JsonObject body) {
		ImportSettings s = new ImportSettings();
		if (body.get("settings") instanceof JsonObject o) {
			s.separator = str(o, "separator", s.separator);
			s.wrapper = str(o, "wrapper", s.wrapper);
			s.newline = str(o, "newline", s.newline);
			s.encoding = str(o, "encoding", s.encoding);
			s.dateFormat = str(o, "dateFormat", s.dateFormat);
			s.notifications = ApiSupport.bool(o, "notifications", false) ? "1" : "0";
		}
		if (body.get("mapping") instanceof JsonObject m) {
			Map<String, String> mapping = new LinkedHashMap<>();
			m.forEach((k, v) -> {
				if (v instanceof JsonString js) {
					mapping.put(k, js.getString());
				} else if (v instanceof jakarta.json.JsonNumber n) {
					mapping.put(k, n.toString());
				} else if (v == JsonValue.TRUE || v == JsonValue.FALSE) {
					mapping.put(k, v == JsonValue.TRUE ? "1" : "0");
				}
			});
			s.mapping = new LinkedHashMap<>(IssueImportService.cleanMapping(mapping));
		}
		return s;
	}

	private static String str(JsonObject o, String key, String def) {
		String v = ApiSupport.str(o, key);
		return v == null ? def : v;
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}

	private static JsonObjectBuilder settingsJson(ImportSettings s) {
		JsonObjectBuilder mapping = Json.createObjectBuilder();
		s.mapping.forEach(mapping::add);
		JsonArrayBuilder encodings = Json.createArrayBuilder();
		CsvFile.ENCODINGS.forEach(encodings::add);
		JsonArrayBuilder formats = Json.createArrayBuilder();
		ImportSettings.DATE_FORMATS.forEach(formats::add);
		return Json.createObjectBuilder().add("settings", Json.createObjectBuilder().add("separator", s.separator).add("wrapper", s.wrapper)
				.add("newline", s.newline).add("encoding", s.encoding).add("dateFormat", s.dateFormat).add("notifications", s.notifies()))
				.add("mapping", mapping).add("encodings", encodings).add("dateFormats", formats)
				.add("maxFileSize", IssueImportService.MAX_FILE_SIZE);
	}

	private static JsonObject mappingJson(IssueImportService.Mapping m) {
		JsonArrayBuilder headers = Json.createArrayBuilder();
		m.headers().forEach(headers::add);
		JsonArrayBuilder preview = Json.createArrayBuilder();
		for (List<String> row : m.preview()) {
			JsonArrayBuilder r = Json.createArrayBuilder();
			row.forEach(v -> r.add(v == null ? "" : v));
			preview.add(r);
		}
		JsonArrayBuilder projects = Json.createArrayBuilder();
		m.projects().forEach(p -> projects.add(Json.createObjectBuilder().add("id", p.id()).add("name", p.name()).add("level", p.level())));
		JsonObjectBuilder b = settingsJson(m.settings()).add("total", m.total()).add("headers", headers).add("preview", preview)
				.add("projects", projects).add("trackers", options(m.trackers())).add("customFields", options(m.customFields()))
				.add("canCreateCategories", m.canCreateCategories()).add("canCreateVersions", m.canCreateVersions());
		if (m.projectId() == null) {
			b.addNull("projectId");
		} else {
			b.add("projectId", m.projectId());
		}
		return b.build();
	}

	private static JsonArrayBuilder options(List<org.tamacat.tickets.issue.edit.IssueEditService.Option> options) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		options.forEach(o -> a.add(Json.createObjectBuilder().add("id", o.id()).add("name", o.name())));
		return a;
	}

	private static JsonObject progressJson(IssueImportService.Progress p) {
		return Json.createObjectBuilder().add("id", p.id()).add("current", p.current()).add("total", p.total()).add("finished", p.finished())
				.build();
	}
}
