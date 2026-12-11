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
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.issue.query.IssueQuery.Filter;
import org.tamacat.tickets.issue.query.IssueQuery.Sort;
import org.tamacat.tickets.issue.query.IssueQueryService;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.timelog.TimeEntryService;
import org.tamacat.tickets.timelog.TimeReport;
import org.tamacat.tickets.user.UserAccount;

/**
 * Spent time (T-203), with Redmine's parameter names.
 *
 * <pre>
 * GET    /api/time_entries?project=demo&amp;f[]=spent_on&amp;op[spent_on]=&gt;&lt;&amp;v[spent_on][]=...&amp;sort=spent_on:desc&amp;page=
 *        (short forms: from=, to=, issue_id=~12, user_id=me, activity_id=9)
 * GET    /api/time_entries/report?project=&amp;criteria[]=user&amp;columns=month (+ the same filters)
 * GET    /api/time_entries/form?project=demo | issue_id=12 | id=5
 * GET    /api/time_entries/{id}
 * POST   /api/time_entries {"project": "demo" (or none), "time_entry": {"issue_id", "hours", "activity_id", "spent_on", "comments",
 *                         "user_id", "custom_field_values": {"3": "x"}}}
 * PUT    /api/time_entries/{id} {"time_entry": {...}}
 * DELETE /api/time_entries/{id}
 * </pre>
 */
@WebServlet(urlPatterns = { "/api/time_entries", "/api/time_entries/*" })
public class TimeEntriesApi extends ApiServlet {

	private static final long serialVersionUID = 1L;
	private static final List<Integer> PER_PAGE = List.of(25, 50, 100);

	private TimeEntryService service() {
		return new TimeEntryService(app().db(), app().settings(), app().clock());
	}

	/** The project of the request (visible, time tracking enabled), or null for all projects. */
	private Project project(HttpServletRequest req, AccessControl access) {
		String key = req.getParameter("project");
		if (key == null || key.isBlank()) {
			return null;
		}
		return new ProjectOverviewService(app().db(), app().settings()).visibleProject(key, access);
	}

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		String[] seg = segments(req);
		if (seg.length == 0) {
			list(req, res, user, access);
		} else if (seg.length == 1 && seg[0].equals("csv")) {
			csv(req, res, user, access);
		} else if (seg.length == 1 && seg[0].equals("report")) {
			report(req, res, user, access);
		} else if (seg.length == 1 && seg[0].equals("form")) {
			form(req, res, user, access);
		} else if (seg.length == 1) {
			TimeEntryService.Entry e = service().visible(id(seg[0]), access);
			ApiSupport.ok(res, Json.createObjectBuilder().add("timeEntry", entry(e, service(), user)).build());
		} else {
			throw new NotFoundException(req.getRequestURI());
		}
	}

	/** Filters from f[] / op[] / v[][] or the short forms. */
	public static List<Filter> filters(HttpServletRequest req) {
		List<Filter> filters = new ArrayList<>();
		String[] fields = req.getParameterValues("f[]");
		if (fields != null) {
			for (String field : fields) {
				if (field == null || field.isBlank()) {
					continue;
				}
				String op = req.getParameter("op[" + field + "]");
				String[] values = req.getParameterValues("v[" + field + "][]");
				filters.add(new Filter(field, op == null ? "=" : op, values == null ? List.of("") : List.of(values)));
			}
		}
		for (String field : List.of("issue_id", "user_id", "author_id", "activity_id", "project_id")) {
			String v = req.getParameter(field);
			if (v == null || v.isBlank() || filters.stream().anyMatch(f -> f.field().equals(field))) {
				continue;
			}
			if (v.equals("*") || v.equals("!*")) {
				filters.add(new Filter(field, v, List.of("")));
			} else if (v.startsWith("~")) {
				filters.add(new Filter(field, "~", List.of(v.substring(1))));
			} else if (v.startsWith("!")) {
				filters.add(new Filter(field, "!", List.of(v.substring(1).split("\\|"))));
			} else {
				filters.add(new Filter(field, "=", List.of(v.split("\\|"))));
			}
		}
		// build_from_params: from / to on spent_on
		String from = req.getParameter("from");
		String to = req.getParameter("to");
		boolean f = from != null && !from.isBlank();
		boolean t = to != null && !to.isBlank();
		if (f || t) {
			filters.removeIf(x -> x.field().equals("spent_on"));
			filters.add(f && t ? new Filter("spent_on", "><", List.of(from, to)) : f ? new Filter("spent_on", ">=", List.of(from))
					: new Filter("spent_on", "<=", List.of(to)));
		}
		if (filters.isEmpty()) {
			filters.addAll(TimeEntryService.DEFAULT_FILTERS);
		}
		return filters;
	}

	public static List<Sort> sort(String param) {
		List<Sort> sort = new ArrayList<>();
		if (param == null || param.isBlank()) {
			return TimeEntryService.DEFAULT_SORT;
		}
		for (String part : param.split(",")) {
			String[] cd = part.strip().split(":");
			if (!cd[0].isEmpty()) {
				sort.add(new Sort(cd[0], cd.length > 1 && cd[1].equalsIgnoreCase("desc")));
			}
			if (sort.size() == 3) {
				break;
			}
		}
		return sort;
	}

	private static int parseInt(String s, int def) {
		try {
			return s == null ? def : Integer.parseInt(s.strip());
		} catch (NumberFormatException e) {
			return def;
		}
	}

	private QueryContext ctx(UserAccount user) {
		return QueryContext.of(app().db(), app().settings(), user, app().clock().getZone(), app().clock());
	}

	private void checkView(Project p, AccessControl access) {
		// find_optional_project + authorize: view_time_entries in the project, or in some project
		if (p != null ? !access.allowedTo("view_time_entries", p.id()) : !access.allowedToGlobally("view_time_entries")) {
			throw new ForbiddenException();
		}
	}

	/** {@code GET /api/time_entries/csv} (T-210): every entry of the query as CSV. */
	private void csv(HttpServletRequest req, HttpServletResponse res, UserAccount user, AccessControl access) throws IOException {
		Project p = project(req, access);
		checkView(p, access);
		String[] c = req.getParameterValues("c[]");
		String lang = org.tamacat.tickets.web.WebSession.locale(req);
		String encoding = req.getParameter("encoding");
		byte[] body = new org.tamacat.tickets.issue.query.CsvExport(app().db(), app().settings()).timeEntries(p == null ? null : p.id(),
				filters(req), sort(req.getParameter("sort")), c == null ? null : List.of(c), lang, encoding, req.getParameter("field_separator"),
				access, ctx(user));
		ApiSupport.csv(res, body, null, "timelog", org.tamacat.tickets.issue.query.CsvWriter.charset(
				encoding == null || encoding.isBlank() ? org.tamacat.tickets.issue.query.CsvLocale.of(lang).encoding() : encoding));
	}

	private void list(HttpServletRequest req, HttpServletResponse res, UserAccount user, AccessControl access) throws IOException {
		Project p = project(req, access);
		checkView(p, access);
		List<Filter> filters = filters(req);
		List<Sort> sort = sort(req.getParameter("sort"));
		int perPage = parseInt(req.getParameter("per_page"), PER_PAGE.get(0));
		if (!PER_PAGE.contains(perPage)) {
			perPage = PER_PAGE.get(0);
		}
		TimeEntryService s = service();
		TimeEntryService.Result r;
		try {
			r = s.query(p == null ? null : p.id(), filters, sort, parseInt(req.getParameter("page"), 1), perPage, access, ctx(user));
		} catch (IssueQueryService.UnsupportedFilterException e) {
			ApiSupport.write(res, HttpServletResponse.SC_BAD_REQUEST, Json.createObjectBuilder().add("error", "error.query.unsupported")
					.add("detail", e.getMessage()).build());
			return;
		}
		JsonArrayBuilder entries = Json.createArrayBuilder();
		r.entries().forEach(e -> entries.add(entry(e, s, user)));
		JsonArrayBuilder fs = Json.createArrayBuilder();
		filters.forEach(f -> fs.add(Json.createObjectBuilder().add("field", f.field()).add("operator", f.operator()).add("values",
				Json.createArrayBuilder(f.values()))));
		JsonArrayBuilder ss = Json.createArrayBuilder();
		sort.forEach(x -> ss.add(Json.createObjectBuilder().add("column", x.column()).add("desc", x.desc())));
		JsonObjectBuilder top = Json.createObjectBuilder();
		if (p != null) {
			top.add("project", projectJson(p));
		}
		ApiSupport.ok(res, top.add("query", Json.createObjectBuilder().add("filters", fs).add("sort", ss)
				.add("columns", Json.createArrayBuilder(TimeEntryService.defaultColumns(p != null))))
				.add("total", r.total()).add("totalHours", r.totalHours()).add("totalHoursText", s.formatHours(r.totalHours()))
				.add("page", r.page()).add("perPage", r.perPage()).add("perPageOptions", Json.createArrayBuilder(PER_PAGE))
				.add("canLog", p != null ? access.allowedTo("log_time", p.id()) : access.allowedToGlobally("log_time"))
				// the "Import" link (T-503): import_time_entries and log_time in the project, or in some project
				.add("canImport", p != null ? access.allowedTo("import_time_entries", p.id()) && access.allowedTo("log_time", p.id())
						: org.tamacat.tickets.imports.TimeEntryImportService.authorized(access))
				.add("activities", options(activityFilterOptions(p)))
				.add("entries", entries).build());
	}

	/** The activities a filter offers (the project's, or the shared ones; the parent id for overrides). */
	private List<TimeEntryService.Option> activityFilterOptions(Project p) {
		return app().db().queryList(p == null
				? PreparedSql.of("select id, name from enumerations where type = 'TimeEntryActivity' and project_id is null order by position, id")
				: PreparedSql.of("select coalesce(parent_id, id), name from enumerations where type = 'TimeEntryActivity' and (project_id is null"
						+ " or project_id = ?) and active = ? order by position, id", p.id(), true),
				r -> new TimeEntryService.Option(r.getLong(1), r.getString(2)));
	}

	private static JsonObjectBuilder projectJson(Project p) {
		return Json.createObjectBuilder().add("id", p.id()).add("identifier", p.identifier()).add("name", p.name());
	}

	private static JsonArrayBuilder options(List<TimeEntryService.Option> list) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		list.forEach(o -> a.add(Json.createObjectBuilder().add("id", o.id()).add("name", o.name())));
		return a;
	}

	private JsonObjectBuilder entry(TimeEntryService.Entry e, TimeEntryService s, UserAccount user) {
		JsonObjectBuilder b = Json.createObjectBuilder().add("id", e.id())
				.add("project", Json.createObjectBuilder().add("id", e.projectId()).add("identifier", e.projectIdentifier()).add("name",
						e.projectName()))
				.add("user", Json.createObjectBuilder().add("id", e.userId()).add("name", e.userName()))
				.add("activity", Json.createObjectBuilder().add("id", e.activityId()).add("name", e.activityName() == null ? "" : e.activityName()))
				.add("hours", e.hours()).add("hoursText", s.formatHours(e.hours())).add("spentOn", e.spentOn().toString())
				.add("editable", s.editable(e.id(), user));
		if (e.issueId() == null) {
			b.addNull("issue");
		} else {
			JsonObjectBuilder i = Json.createObjectBuilder().add("id", e.issueId());
			ApiSupport.addNullable(i, "subject", e.issueSubject());
			ApiSupport.addNullable(i, "tracker", e.issueTracker());
			b.add("issue", i);
		}
		if (e.authorId() == null) {
			b.addNull("author");
		} else {
			b.add("author", Json.createObjectBuilder().add("id", e.authorId()).add("name", e.authorName()));
		}
		ApiSupport.addNullable(b, "comments", e.comments());
		ApiSupport.addInstant(b, "createdOn", e.createdOn());
		ApiSupport.addInstant(b, "updatedOn", e.updatedOn());
		return b;
	}

	private void report(HttpServletRequest req, HttpServletResponse res, UserAccount user, AccessControl access) throws IOException {
		Project p = project(req, access);
		checkView(p, access);
		String[] criteria = req.getParameterValues("criteria[]");
		TimeReport.Report r;
		try {
			r = new TimeReport(app().db(), app().settings()).run(p == null ? null : p.id(), filters(req),
					criteria == null ? List.of() : List.of(criteria), req.getParameter("columns"), access, ctx(user));
		} catch (IssueQueryService.UnsupportedFilterException e) {
			ApiSupport.write(res, HttpServletResponse.SC_BAD_REQUEST, Json.createObjectBuilder().add("error", "error.query.unsupported")
					.add("detail", e.getMessage()).build());
			return;
		}
		TimeEntryService s = service();
		JsonArrayBuilder rows = Json.createArrayBuilder();
		r.rows().forEach(x -> {
			JsonArrayBuilder values = Json.createArrayBuilder();
			x.values().forEach(v -> {
				if (v == null) {
					values.addNull();
				} else {
					values.add(v);
				}
			});
			rows.add(Json.createObjectBuilder().add("values", values).add("period", x.period()).add("hours", x.hours()));
		});
		JsonObjectBuilder names = Json.createObjectBuilder();
		r.names().forEach((c, m) -> {
			JsonObjectBuilder o = Json.createObjectBuilder();
			m.forEach((id, n) -> o.add(String.valueOf(id), n == null ? "" : n));
			names.add(c, o);
		});
		JsonObjectBuilder top = Json.createObjectBuilder();
		if (p != null) {
			top.add("project", projectJson(p));
		}
		ApiSupport.ok(res, top.add("criteria", Json.createArrayBuilder(r.criteria())).add("columns", r.columns())
				.add("availableCriteria", Json.createArrayBuilder(new ArrayList<>(TimeReport.CRITERIA.keySet())))
				.add("periods", Json.createArrayBuilder(r.periods())).add("rows", rows).add("names", names)
				.add("totalHours", r.totalHours()).add("totalHoursText", s.formatHours(r.totalHours()))
				.add("minutes", org.tamacat.tickets.issue.IssueDetailService.minutesFormat(app().settings())).build());
	}

	private void form(HttpServletRequest req, HttpServletResponse res, UserAccount user, AccessControl access) throws IOException {
		Long projectId = null;
		JsonObjectBuilder top = Json.createObjectBuilder();
		String id = req.getParameter("id");
		String issueId = req.getParameter("issue_id");
		if (id != null && !id.isBlank()) {
			TimeEntryService.Entry e = service().visible(id(id), access);
			projectId = e.projectId();
			top.add("timeEntry", entry(e, service(), user));
		} else if (issueId != null && !issueId.isBlank()) {
			var issue = new org.tamacat.tickets.issue.IssueDetailService(app().db(), app().settings()).visibleIssue(id(issueId), access);
			projectId = issue.projectId();
			top.add("issue", Json.createObjectBuilder().add("id", issue.id()).add("subject", issue.subject()).add("tracker", issue.trackerName()));
		} else {
			Project p = project(req, access);
			projectId = p == null ? null : p.id();
		}
		if (projectId != null) {
			Project p = new org.tamacat.tickets.project.ProjectRepository(app().db()).findById(projectId).orElseThrow();
			top.add("project", projectJson(p));
		}
		TimeEntryService.Form f = service().form(user, projectId);
		JsonArrayBuilder cfs = Json.createArrayBuilder();
		f.customFields().forEach(c -> {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", c.id()).add("name", c.name()).add("format", c.format())
					.add("required", c.required()).add("possibleValues", Json.createArrayBuilder(c.possibleValues()));
			ApiSupport.addNullable(o, "defaultValue", c.defaultValue());
			cfs.add(o);
		});
		// the projects where the user may log time (the select of a global form)
		JsonArrayBuilder projects = Json.createArrayBuilder();
		new org.tamacat.tickets.project.ProjectRepository(app().db()).visible(access, false).stream()
				.filter(p -> access.allowedTo("log_time", p.id())).forEach(p -> projects.add(projectJson(p)));
		top.add("activities", options(f.activities()));
		if (f.defaultActivityId() == null) {
			top.addNull("defaultActivityId");
		} else {
			top.add("defaultActivityId", f.defaultActivityId());
		}
		ApiSupport.ok(res, top.add("users", options(f.users())).add("otherUsers", f.otherUsers()).add("customFields", cfs)
				.add("projects", projects).add("today", ctx(user).today().toString()).build());
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		if (segments(req).length != 0) {
			throw new NotFoundException(req.getRequestURI());
		}
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		JsonObject body = ApiSupport.readObject(req);
		Map<String, Object> params = IssuesApi.params(body.getJsonObject("time_entry"));
		String key = ApiSupport.str(body, "project");
		Long projectId = null;
		if (key != null && !key.isBlank()) {
			projectId = new ProjectOverviewService(app().db(), app().settings()).visibleProject(key, access).id();
			if (!access.allowedTo("log_time", projectId)) {
				throw new ForbiddenException();
			}
		} else if (params.get("issue_id") != null && !String.valueOf(params.get("issue_id")).isBlank()) {
			// /issues/{id}/time_entries: the issue's project, log_time there
			var issue = new org.tamacat.tickets.issue.IssueDetailService(app().db(), app().settings())
					.visibleIssue(id(String.valueOf(params.get("issue_id"))), access);
			if (!access.allowedTo("log_time", issue.projectId())) {
				throw new ForbiddenException();
			}
		} else if (!access.allowedToGlobally("log_time")) {
			throw new ForbiddenException();
		}
		long id = service().create(user, projectId, params);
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
		service().update(id(seg[0]), user, IssuesApi.params(body.getJsonObject("time_entry")));
		ApiSupport.ok(res, Json.createObjectBuilder().add("id", id(seg[0])).build());
	}

	@Override
	protected void doDelete(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getRequestURI());
		}
		service().delete(List.of(id(seg[0])), user(req));
		ApiSupport.ok(res, Json.createObjectBuilder().add("deleted", true).build());
	}
}
