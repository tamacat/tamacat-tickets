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
import org.tamacat.tickets.imports.ImportSupport;
import org.tamacat.tickets.imports.IssueImportService;
import org.tamacat.tickets.imports.TimeEntryImportService;
import org.tamacat.tickets.imports.UserImportService;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.web.ErrorMessages;

/**
 * The issue import (T-502) and the time entry import (T-503), Redmine's {@code ImportsController}
 * with the file kept in the browser: each request carries the file ({@code "file"}: Base64, at most 5 MiB).
 * {@code {kind}} is {@code issues}, {@code time_entries} or {@code users} (T-504, administrators).
 * <pre>
 * POST /api/imports/{kind}/defaults {file, project}             the guessed settings (project: identifier or id)
 * POST /api/imports/{kind}/mapping  {file, settings, mapping}   headers, first rows, projects, choices, fields, mapping
 * POST /api/imports/{kind}          {file, settings, mapping}   starts the import and runs it (10 seconds at most)
 * POST /api/imports/{id}/run        {file}                      runs it again from where it stopped
 * GET  /api/imports/{id}                                        the result: saved objects, failed rows
 * </pre>
 * A file that does not read with the settings answers 422 {@code {"error": key, "value": ...}}.
 * The user needs {@code import_issues} and {@code add_issues}, or {@code import_time_entries} and
 * {@code log_time}, or to be an administrator for users (403); an import is only its user's (404).
 */
@WebServlet(urlPatterns = { "/api/imports", "/api/imports/*" })
public class ImportsApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	/** Base64 of the largest file, and the rest of the body. */
	private static final long MAX_BODY = (IssueImportService.MAX_FILE_SIZE + 2) / 3 * 4L + 64 * 1024;

	private IssueImportService issues() {
		return new IssueImportService(app().db(), app().settings(), app().clock(), app().issueEdit());
	}

	private TimeEntryImportService timeEntries() {
		return new TimeEntryImportService(app().db(), app().settings(), app().clock());
	}

	private UserImportService users() {
		return new UserImportService(app().db(), app().settings(), app().clock(), app().ldapEnabled());
	}

	/** The kind of an import of the user ({@code issues}, {@code time_entries}, {@code users}); 404 for others. */
	private String kindOf(UserAccount user, String id) {
		String type = new ImportSupport(app().db(), app().settings(), app().clock()).type(user, id)
				.orElseThrow(() -> new NotFoundException("import " + id));
		return switch (type) {
		case IssueImportService.TYPE -> "issues";
		case TimeEntryImportService.TYPE -> "time_entries";
		case UserImportService.TYPE -> "users";
		default -> throw new NotFoundException("import " + id);
		};
	}

	/** {@code Import.authorized?} of the kind. */
	private static void authorize(UserAccount user, AccessControl access, String kind) {
		boolean ok = switch (kind) {
		case "issues" -> IssueImportService.authorized(access);
		case "time_entries" -> TimeEntryImportService.authorized(access);
		case "users" -> UserImportService.authorized(user);
		default -> throw new NotFoundException(kind);
		};
		if (!ok) {
			throw new org.tamacat.tickets.common.ForbiddenException();
		}
	}

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getPathInfo());
		}
		AccessControl access = app().access(user);
		String kind = kindOf(user, seg[0]);
		authorize(user, access, kind);
		JsonArrayBuilder saved = Json.createArrayBuilder();
		JsonArrayBuilder failed = Json.createArrayBuilder();
		String id;
		int total;
		boolean finished;
		List<ImportSupport.Failed> failures;
		if (kind.equals("issues")) {
			IssueImportService.Result r = issues().result(access, user, seg[0]);
			r.saved().forEach(s -> saved.add(Json.createObjectBuilder().add("position", s.position()).add("id", s.issueId())
					.add("tracker", nz(s.tracker())).add("status", nz(s.status())).add("subject", nz(s.subject()))));
			id = r.id();
			total = r.total();
			finished = r.finished();
			failures = r.failed();
		} else if (kind.equals("users")) {
			UserImportService.Result r = users().result(user, seg[0]);
			r.saved().forEach(u -> saved.add(Json.createObjectBuilder().add("id", u.id()).add("login", nz(u.login()))
					.add("firstname", nz(u.firstname())).add("lastname", nz(u.lastname())).add("mail", nz(u.mail())).add("admin", u.admin())
					.add("status", u.status())));
			id = r.id();
			total = r.total();
			finished = r.finished();
			failures = r.failed();
		} else {
			TimeEntryImportService.Result r = timeEntries().result(access, user, seg[0]);
			r.saved().forEach(e -> {
				JsonObjectBuilder b = Json.createObjectBuilder().add("id", e.id()).add("project", nz(e.projectName()))
						.add("projectIdentifier", nz(e.projectIdentifier())).add("userId", e.userId()).add("user", nz(e.userName()))
						.add("activity", nz(e.activity())).add("spentOn", e.spentOn()).add("hours", e.hours()).add("comments", nz(e.comments()));
				if (e.issueId() == null) {
					b.addNull("issueId");
				} else {
					b.add("issueId", e.issueId()).add("issue", nz(e.issueTracker()) + " #" + e.issueId() + ": " + nz(e.issueSubject()));
				}
				saved.add(b);
			});
			id = r.id();
			total = r.total();
			finished = r.finished();
			failures = r.failed();
		}
		failures.forEach(f -> failed.add(Json.createObjectBuilder().add("position", f.position()).add("message", nz(f.message()))));
		ApiSupport.ok(res, Json.createObjectBuilder().add("id", id).add("type", kind).add("total", total).add("finished", finished)
				.add("saved", saved).add("failed", failed).build());
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		String[] seg = segments(req);
		AccessControl access = app().access(user);
		if (seg.length == 0 || seg.length > 2) {
			throw new NotFoundException(req.getPathInfo());
		}
		boolean isRun = seg.length == 2 && seg[1].equals("run");
		String kind = isRun ? kindOf(user, seg[0]) : seg[0];
		authorize(user, access, kind);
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
		boolean isIssues = kind.equals("issues");
		boolean isUsers = kind.equals("users");
		java.util.function.Function<Map<String, String>, String> errorText = e -> ErrorMessages.join(app().db(), lang, e);
		try {
			if (seg.length == 2 && seg[1].equals("defaults")) {
				// the project of the page: an identifier or an id
				String project = ApiSupport.str(body, "project");
				Long projectId = project == null || project.isBlank() ? null
						: app().db().queryOne(org.tamacat.dao.PreparedSql.of("select id from projects where identifier = ? or id = ?", project,
								project.matches("\\d{1,18}") ? Long.parseLong(project) : -1L), r -> r.getLong(1)).orElse(null);
				ImportSettings d = isIssues ? issues().defaults(access, user, file, projectId)
						: isUsers ? users().defaults(user, file) : timeEntries().defaults(access, user, file, projectId);
				ApiSupport.ok(res, settingsJson(d).build());
			} else if (seg.length == 2 && seg[1].equals("mapping")) {
				ImportSettings s = settings(body, kind).validate();
				ApiSupport.ok(res, isIssues ? mappingJson(issues().mapping(access, user, file, s, lang))
						: isUsers ? mappingJson(users().mapping(user, file, s, lang)) : mappingJson(timeEntries().mapping(access, user, file, s, lang)));
			} else if (seg.length == 1) {
				ImportSettings s = settings(body, kind);
				ApiSupport.ok(res, progressJson(isIssues ? issues().start(access, user, file, s, lang, errorText)
						: isUsers ? users().start(user, file, s, lang, userErrorText(lang)) : timeEntries().start(access, user, file, s, lang, errorText)));
			} else if (isRun) {
				ApiSupport.ok(res, progressJson(isIssues ? issues().resume(access, user, seg[0], file, lang, errorText)
						: isUsers ? users().resume(user, seg[0], file, lang, userErrorText(lang))
						: timeEntries().resume(access, user, seg[0], file, lang, errorText)));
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
	private static ImportSettings settings(JsonObject body, String kind) {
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
			s.mapping = new LinkedHashMap<>(kind.equals("issues") ? IssueImportService.cleanMapping(mapping)
					: kind.equals("users") ? UserImportService.cleanMapping(mapping) : TimeEntryImportService.cleanMapping(mapping));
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

	private static JsonObject mappingJson(TimeEntryImportService.Mapping m) {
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
				.add("projects", projects).add("activities", options(m.activities())).add("users", options(m.users()))
				.add("otherUsers", m.otherUsers()).add("currentUserId", m.currentUserId()).add("customFields", options(m.customFields()));
		if (m.projectId() == null) {
			b.addNull("projectId");
		} else {
			b.add("projectId", m.projectId());
		}
		return b.build();
	}

	/** The users' messages: the administration's labels (Redmine's field_login ...) before the general ones. */
	private java.util.function.Function<Map<String, String>, String> userErrorText(String lang) {
		return e -> ErrorMessages.join(app().db(), lang, e, "admin.field.");
	}

	private static JsonObject mappingJson(UserImportService.Mapping m) {
		JsonArrayBuilder headers = Json.createArrayBuilder();
		m.headers().forEach(headers::add);
		JsonArrayBuilder preview = Json.createArrayBuilder();
		for (List<String> row : m.preview()) {
			JsonArrayBuilder r = Json.createArrayBuilder();
			row.forEach(v -> r.add(v == null ? "" : v));
			preview.add(r);
		}
		return settingsJson(m.settings()).add("total", m.total()).add("headers", headers).add("preview", preview)
				.add("projects", Json.createArrayBuilder()).addNull("projectId").add("authSources", m.authSources())
				.add("customFields", options(m.customFields())).build();
	}

	private static JsonArrayBuilder options(List<org.tamacat.tickets.issue.edit.IssueEditService.Option> options) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		options.forEach(o -> a.add(Json.createObjectBuilder().add("id", o.id()).add("name", o.name())));
		return a;
	}

	private static JsonObject progressJson(ImportSupport.Progress p) {
		return Json.createObjectBuilder().add("id", p.id()).add("current", p.current()).add("total", p.total()).add("finished", p.finished())
				.build();
	}
}
