/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.util.ArrayList;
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
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.format.FormatContext;
import org.tamacat.tickets.format.TextFormatter;
import org.tamacat.tickets.master.Masters.Version;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.version.VersionEditService;
import org.tamacat.tickets.version.VersionService;
import org.tamacat.tickets.version.VersionService.IssueItem;
import org.tamacat.tickets.version.VersionService.VersionItem;
import org.tamacat.tickets.web.WebSession;

/**
 * The roadmap and versions (T-204), with Redmine's parameter names.
 *
 * <pre>
 * GET    /api/versions/roadmap?project=demo&amp;tracker_ids[]=1&amp;completed=1&amp;with_subprojects=0
 * GET    /api/versions/settings?project=demo&amp;version_status=open&amp;version_name=  (the versions tab of the project settings)
 * GET    /api/versions/form?project=demo | id=5
 * GET    /api/versions/{id}?status_by=tracker
 * POST   /api/versions {"project": "demo", "version": {"name", "description", "status", "wiki_page_title", "effective_date",
 *                      "sharing", "default_project_version", "custom_field_values": {"3": "x"}}}
 * POST   /api/versions/close_completed {"project": "demo"}
 * PUT    /api/versions/{id} {"version": {...}}
 * DELETE /api/versions/{id}
 * </pre>
 */
@WebServlet(urlPatterns = { "/api/versions", "/api/versions/*" })
public class VersionsApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	private VersionService service() {
		return new VersionService(app().db(), app().settings(), app().clock());
	}

	private VersionEditService edit() {
		return new VersionEditService(app().db(), app().settings(), app().clock());
	}

	private Project project(String key, AccessControl access) {
		if (key == null || key.isBlank()) {
			throw new BadRequestException("project");
		}
		return new ProjectOverviewService(app().db(), app().settings()).visibleProject(key, access);
	}

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		String[] seg = segments(req);
		if (seg.length == 1 && seg[0].equals("roadmap")) {
			roadmap(req, res, user, access);
		} else if (seg.length == 1 && seg[0].equals("settings")) {
			settings(req, res, access);
		} else if (seg.length == 1 && seg[0].equals("form")) {
			form(req, res, user, access);
		} else if (seg.length == 1) {
			detail(req, res, id(seg[0]), user, access);
		} else {
			throw new NotFoundException(req.getRequestURI());
		}
	}

	private static JsonObjectBuilder ref(VersionService.ProjectRef p) {
		return Json.createObjectBuilder().add("id", p.id()).add("identifier", p.identifier()).add("name", p.name());
	}

	static JsonObjectBuilder versionJson(Version v) {
		JsonObjectBuilder b = Json.createObjectBuilder().add("id", v.id()).add("projectId", v.projectId()).add("name", v.name())
				.add("status", v.status() == null ? "open" : v.status()).add("sharing", v.sharing());
		ApiSupport.addNullable(b, "description", v.description());
		ApiSupport.addNullable(b, "effectiveDate", v.effectiveDate() == null ? null : v.effectiveDate().toString());
		ApiSupport.addNullable(b, "wikiPageTitle", v.wikiPageTitle());
		ApiSupport.addInstant(b, "createdOn", v.createdOn());
		ApiSupport.addInstant(b, "updatedOn", v.updatedOn());
		return b;
	}

	private JsonObjectBuilder itemJson(HttpServletRequest req, VersionItem i, UserAccount user, AccessControl access) {
		JsonObjectBuilder b = Json.createObjectBuilder().add("version", versionJson(i.version())).add("project", ref(i.project()))
				.add("completed", i.completed()).add("manageable", i.manageable());
		if (i.progress() == null) {
			b.addNull("progress");
		} else {
			var p = i.progress();
			b.add("progress", Json.createObjectBuilder().add("total", p.total()).add("open", p.open()).add("closed", p.closed())
					.add("closedPercent", p.closedPercent()).add("completedPercent", p.completedPercent()));
		}
		JsonArrayBuilder cvs = Json.createArrayBuilder();
		i.customValues().forEach(c -> cvs.add(Json.createObjectBuilder().add("name", c.name()).add("value", c.value())));
		b.add("customValues", cvs);
		ApiSupport.addNullable(b, "wikiPageTitle", i.wikiPageTitle());
		ApiSupport.addNullable(b, "wikiHtml", i.wikiPageId() == null ? null : wikiHtml(req, i, user, access));
		return b;
	}

	/** The content of the version's wiki page ({@code wiki/content}), formatted in the version's project. */
	private String wikiHtml(HttpServletRequest req, VersionItem i, UserAccount user, AccessControl access) {
		var wikis = new org.tamacat.tickets.wiki.WikiService(app().db());
		var page = wikis.page(i.wikiPageId()).orElse(null);
		if (page == null) {
			return null;
		}
		var v = wikis.version(page, null).orElse(null);
		if (v == null) {
			return null;
		}
		List<Long> ids = app().db().queryList(PreparedSql.of("select id from attachments where container_type = 'WikiPage' and container_id = ?"
				+ " order by created_on, id", page.id()), r -> r.getLong(1));
		List<FormatContext.AttachmentRef> refs = new ArrayList<>();
		ids.forEach(id -> app().attachments().find(id)
				.ifPresent(a -> refs.add(new FormatContext.AttachmentRef(a.id(), a.filename(), a.description(), a.createdOn()))));
		return new TextFormatter(app().db(), app().settings()).toHtml(v.text(), new FormatContext(access, user, i.project().id(), refs,
				req.getContextPath(), new FormatContext.WikiPageRef(page.id(), page.title(), true)).withLocale(WebSession.locale(req)));
	}

	private static JsonObjectBuilder issueJson(IssueItem i) {
		JsonObjectBuilder b = Json.createObjectBuilder().add("id", i.id()).add("project", ref(i.project())).add("tracker", i.tracker())
				.add("subject", i.subject()).add("status", i.status()).add("closed", i.closed());
		if (i.assignedToId() == null) {
			b.addNull("assignedTo");
		} else {
			b.add("assignedTo", Json.createObjectBuilder().add("id", i.assignedToId()).add("name", i.assignedToName() == null ? ""
					: i.assignedToName()));
		}
		return b;
	}

	private void roadmap(HttpServletRequest req, HttpServletResponse res, UserAccount user, AccessControl access) throws IOException {
		Project p = project(req.getParameter("project"), access);
		String[] trackers = req.getParameterValues("tracker_ids[]");
		List<Long> trackerIds = null;
		if (trackers != null) {
			// retrieve_selected_tracker_ids: to_i of each value (the hidden empty value gives 0)
			trackerIds = new ArrayList<>();
			for (String t : trackers) {
				trackerIds.add(toI(t));
			}
		}
		String ws = req.getParameter("with_subprojects");
		Boolean withSub = ws == null ? null : ws.equals("1");
		VersionService.Roadmap r = service().roadmap(p.id(), trackerIds, withSub, req.getParameter("completed") != null
				&& !req.getParameter("completed").isEmpty(), access, user);
		JsonArrayBuilder trackerJson = Json.createArrayBuilder();
		r.trackers().forEach(t -> trackerJson.add(Json.createObjectBuilder().add("id", t.id()).add("name", t.name())));
		JsonArrayBuilder versions = Json.createArrayBuilder();
		for (VersionItem i : r.versions()) {
			JsonArrayBuilder issues = Json.createArrayBuilder();
			r.issues().getOrDefault(i.version().id(), List.of()).forEach(x -> issues.add(issueJson(x)));
			versions.add(itemJson(req, i, user, access).add("issues", issues));
		}
		JsonArrayBuilder completed = Json.createArrayBuilder();
		r.completedVersions().forEach(i -> completed.add(Json.createObjectBuilder().add("version", versionJson(i.version()))
				.add("project", ref(i.project()))));
		ApiSupport.ok(res, Json.createObjectBuilder().add("project", ref(r.project())).add("trackers", trackerJson)
				.add("selectedTrackerIds", Json.createArrayBuilder(r.selectedTrackerIds())).add("withSubprojects", r.withSubprojects())
				.add("subprojectsOption", r.subprojectsOption()).add("showCompleted", r.showCompleted()).add("versions", versions)
				.add("completedVersions", completed).add("canManage", r.canManage()).build());
	}

	private static long toI(String s) {
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\A\\s*[+-]?\\d+").matcher(s == null ? "" : s);
		try {
			return m.find() ? Long.parseLong(m.group().strip().replace("+", "")) : 0;
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	private void detail(HttpServletRequest req, HttpServletResponse res, long id, UserAccount user, AccessControl access) throws IOException {
		VersionService.Detail d = service().detail(id, req.getParameter("status_by"), access, user);
		JsonObjectBuilder b = itemJson(req, d.item(), user, access).add("showTimeTracking", d.showTimeTracking())
				.add("estimatedHours", d.estimatedHours()).add("estimatedRemainingHours", d.estimatedRemainingHours())
				.add("statusByCriteria", d.statusByCriteria()).add("canAddIssue", d.canAddIssue()).add("wikiEditable", d.wikiEditable())
				.add("deletable", d.item().manageable() && edit().deletable(id))
				.add("statusByOptions", Json.createArrayBuilder(VersionService.STATUS_BY_CRITERIA))
				.add("minutes", org.tamacat.tickets.issue.IssueDetailService.minutesFormat(app().settings()));
		if (d.spentHours() == null) {
			b.addNull("spentHours");
		} else {
			b.add("spentHours", d.spentHours());
		}
		if (d.statusBy() == null) {
			b.addNull("statusBy");
		} else {
			JsonArrayBuilder sb = Json.createArrayBuilder();
			d.statusBy().forEach(s -> {
				JsonObjectBuilder o = Json.createObjectBuilder().add("total", s.total()).add("open", s.open()).add("closed", s.closed());
				if (s.id() == null) {
					o.addNull("id").addNull("name");
				} else {
					o.add("id", s.id()).add("name", s.name() == null ? "" : s.name());
				}
				sb.add(o);
			});
			b.add("statusBy", sb);
		}
		JsonArrayBuilder issues = Json.createArrayBuilder();
		d.issues().forEach(x -> issues.add(issueJson(x)));
		ApiSupport.ok(res, b.add("issues", issues).build());
	}

	private void settings(HttpServletRequest req, HttpServletResponse res, AccessControl access) throws IOException {
		Project p = project(req.getParameter("project"), access);
		if (!access.allowedTo("manage_versions", p.id())) {
			throw new org.tamacat.tickets.common.ForbiddenException();
		}
		String status = req.getParameter("version_status");
		if (status == null) {
			status = "open";
		}
		VersionService s = service();
		Long defaultId = s.defaultVersionId(p.id());
		JsonArrayBuilder arr = Json.createArrayBuilder();
		java.util.Map<Long, VersionService.ProjectRef> refs = new java.util.HashMap<>();
		var wikis = new org.tamacat.tickets.wiki.WikiService(app().db());
		for (Version v : s.settingsVersions(p.id(), status, req.getParameter("version_name"))) {
			VersionService.ProjectRef pr = refs.computeIfAbsent(v.projectId(), id -> app().db().queryOne(PreparedSql.of(
					"select id, identifier, name from projects where id = ?", id), r -> new VersionService.ProjectRef(r.getLong(1),
							r.getString(2), r.getString(3))).orElseThrow());
			boolean own = v.projectId() == p.id();
			boolean wiki = v.wikiPageTitle() != null && !v.wikiPageTitle().isBlank() && wikis.wiki(v.projectId()).isPresent();
			arr.add(Json.createObjectBuilder().add("version", versionJson(v)).add("project", ref(pr)).add("shared", !own)
					.add("isDefault", defaultId != null && defaultId == v.id()).add("wikiLink", wiki && access.allowedTo("view_wiki_pages",
							v.projectId())).add("wikiTitle", wiki ? org.tamacat.tickets.wiki.WikiService.titleize(v.wikiPageTitle()) : "")
					.add("editable", own).add("deletable", own && edit().deletable(v.id())));
		}
		ApiSupport.ok(res, Json.createObjectBuilder().add("project", Json.createObjectBuilder().add("id", p.id())
				.add("identifier", p.identifier()).add("name", p.name())).add("status", status)
				.add("name", req.getParameter("version_name") == null ? "" : req.getParameter("version_name")).add("versions", arr).build());
	}

	private void form(HttpServletRequest req, HttpServletResponse res, UserAccount user, AccessControl access) throws IOException {
		String id = req.getParameter("id");
		JsonObjectBuilder top = Json.createObjectBuilder();
		VersionEditService.Form f;
		long projectId;
		if (id != null && !id.isBlank()) {
			Version v = service().visible(id(id), access);
			projectId = v.projectId();
			f = edit().form(v.id(), projectId, user);
			top.add("version", versionJson(v));
		} else {
			projectId = project(req.getParameter("project"), access).id();
			f = edit().form(null, projectId, user);
		}
		var pr = new org.tamacat.tickets.project.ProjectRepository(app().db()).findById(projectId).orElseThrow();
		JsonArrayBuilder cfs = Json.createArrayBuilder();
		f.customFields().forEach(c -> {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", c.id()).add("name", c.name()).add("format", c.format())
					.add("required", c.required()).add("possibleValues", Json.createArrayBuilder(c.possibleValues()));
			ApiSupport.addNullable(o, "defaultValue", c.defaultValue());
			cfs.add(o);
		});
		JsonObjectBuilder values = Json.createObjectBuilder();
		f.values().forEach((k, v) -> {
			if (v == null) {
				values.addNull(String.valueOf(k));
			} else {
				values.add(String.valueOf(k), v);
			}
		});
		ApiSupport.ok(res, top.add("project", Json.createObjectBuilder().add("id", pr.id()).add("identifier", pr.identifier())
				.add("name", pr.name())).add("sharings", Json.createArrayBuilder(f.sharings())).add("customFields", cfs)
				.add("values", values).add("wikiEnabled", f.wikiEnabled()).build());
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		JsonObject body = ApiSupport.readObject(req);
		Project p = project(ApiSupport.str(body, "project"), access);
		if (seg.length == 1 && seg[0].equals("close_completed")) {
			int n = edit().closeCompleted(p.id(), user);
			ApiSupport.ok(res, Json.createObjectBuilder().add("closed", n).build());
			return;
		}
		if (seg.length != 0) {
			throw new NotFoundException(req.getRequestURI());
		}
		Map<String, Object> params = IssuesApi.params(body.getJsonObject("version"));
		long id = edit().create(p.id(), user, params);
		ApiSupport.write(res, HttpServletResponse.SC_CREATED, Json.createObjectBuilder().add("id", id).build());
	}

	@Override
	protected void doPut(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getRequestURI());
		}
		UserAccount user = user(req);
		JsonObject body = ApiSupport.readObject(req);
		edit().update(id(seg[0]), user, IssuesApi.params(body.getJsonObject("version")));
		ApiSupport.ok(res, Json.createObjectBuilder().add("id", id(seg[0])).build());
	}

	@Override
	protected void doDelete(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getRequestURI());
		}
		edit().destroy(id(seg[0]), user(req));
		ApiSupport.ok(res, Json.createObjectBuilder().add("deleted", true).build());
	}
}
