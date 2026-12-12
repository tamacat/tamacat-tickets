/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.gantt.GanttService;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.issue.query.IssueQuery;
import org.tamacat.tickets.issue.query.IssueQuery.Filter;
import org.tamacat.tickets.issue.query.IssueQueryService;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.issue.query.SavedQueryRepository;
import org.tamacat.tickets.issue.query.SavedQueryRepository.SavedQuery;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.user.UserAccount;

/**
 * The Gantt chart (T-606), Redmine's {@code GanttsController#show}. Read only.
 *
 * <pre>
 * GET /api/gantt?project=&amp;year=&amp;month=&amp;months=&amp;zoom=&amp;query_id=   (or the issue list's filter parameters)
 * </pre>
 * The window, the rows (projects, versions and issues as a tree) with their bars in pixels, and
 * the relations between the issues shown. The query is chosen as in the issue list.
 * {@code view_gantt} in the project, or in some project without one.
 */
@WebServlet(urlPatterns = { "/api/gantt" })
public class GanttApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		if (segments(req).length != 0) {
			throw new NotFoundException(req.getPathInfo());
		}
		Project project = null;
		String key = req.getParameter("project");
		if (key != null && !key.isBlank()) {
			project = new ProjectOverviewService(app().db(), app().settings()).visibleProject(key, access);
		}
		if (project != null ? !access.allowedTo("view_gantt", project.id()) : !access.allowedToGlobally("view_gantt")) {
			throw new ForbiddenException();
		}
		Long projectId = project == null ? null : project.id();
		SavedQueryRepository saved = new SavedQueryRepository(app().db(), app().settings());
		List<SavedQuery> savedQueries = saved.visible(access, user, projectId);
		SavedQuery selected = IssuesApi.selectedQuery(req, saved, savedQueries, access, user, projectId);
		java.util.Set<String> available = new org.tamacat.tickets.issue.query.QueryEditService(app().db(), app().settings())
				.availableFilters(projectId, access, user);
		List<Filter> filters = IssuesApi.queryFilters(req, selected, available);
		// @query.group_by = nil
		IssueQuery query = new IssueQuery(projectId, filters, List.of(), 1, 1);

		QueryContext ctx = QueryContext.of(app().db(), app().settings(), user, app().clock().getZone(), app().clock());
		GanttService service = new GanttService(app().db(), app().settings(), app().clock());
		GanttService.Window w = service.window(req.getParameter("year"), req.getParameter("month"), req.getParameter("zoom"),
				req.getParameter("months"), user == null || user.id() == 0 ? null : user.id(), ctx.today());

		IssueQueryService qs = new IssueQueryService(app().db(), app().settings());
		Map<String, String> invalid = qs.validate(filters, projectId, access);
		JsonArrayBuilder rows = Json.createArrayBuilder();
		boolean truncated = false;
		if (invalid.isEmpty()) {
			GanttService.Chart chart = service.chart(query, access, ctx, w, projectId);
			truncated = chart.truncated();
			for (GanttService.Row r : chart.rows()) {
				rows.add(row(r));
			}
		}

		JsonObjectBuilder q = Json.createObjectBuilder().add("filters", IssuesApi.filtersArray(filters));
		if (selected != null) {
			q.add("id", selected.id()).add("name", selected.name())
					.add("editable", org.tamacat.tickets.issue.query.QueryEditService.editableBy(selected, user, access));
			ApiSupport.addNullable(q, "description", selected.description());
		}
		JsonArrayBuilder savedJson = Json.createArrayBuilder();
		savedQueries.forEach(x -> savedJson.add(Json.createObjectBuilder().add("id", x.id()).add("name", x.name()).add("global", x.projectId() == null)));
		JsonArrayBuilder nonWorking = Json.createArrayBuilder();
		new org.tamacat.tickets.calendar.CalendarService(app().db(), app().settings()).nonWorkingDays().forEach(nonWorking::add);
		JsonObjectBuilder top = Json.createObjectBuilder();
		if (project != null) {
			top.add("project", ref(project.id(), project.name(), project.identifier()));
		}
		Integer maxRows = service.maxRows();
		if (maxRows != null) {
			top.add("maxRows", maxRows);
		}
		ApiSupport.ok(res, top.add("year", w.yearFrom()).add("month", w.monthFrom()).add("months", w.months()).add("zoom", w.zoom())
				.add("monthsLimit", service.monthsLimit()).add("dateFrom", w.dateFrom().toString()).add("dateTo", w.dateTo().toString())
				.add("today", ctx.today().toString()).add("nonWorkingDays", nonWorking).add("truncated", truncated).add("rows", rows)
				.add("query", q).add("savedQueries", savedJson).add("errors", ApiSupport.fieldErrors(invalid).getJsonObject("fields"))
				.add("canSaveQuery", projectId != null ? access.allowedTo("save_queries", projectId) : access.allowedToGlobally("save_queries"))
				.build());
	}

	private static JsonObjectBuilder row(GanttService.Row r) {
		JsonObjectBuilder o = Json.createObjectBuilder().add("kind", r.kind()).add("id", r.id()).add("level", r.level()).add("name", r.name())
				.add("hasChildren", r.hasChildren()).add("markers", r.markers());
		ApiSupport.addNullable(o, "identifier", r.identifier());
		ApiSupport.addNullable(o, "label", r.label());
		GanttService.Coords c = r.coords();
		JsonObjectBuilder co = Json.createObjectBuilder();
		addInt(co, "start", c.start());
		addInt(co, "end", c.end());
		addInt(co, "barStart", c.barStart());
		addInt(co, "barEnd", c.barEnd());
		addInt(co, "barProgressEnd", c.barProgressEnd());
		addInt(co, "barLateEnd", c.barLateEnd());
		o.add("coords", co);
		JsonArrayBuilder classes = Json.createArrayBuilder();
		r.classes().forEach(classes::add);
		o.add("classes", classes);
		GanttService.IssueInfo i = r.issue();
		if (i != null) {
			JsonObjectBuilder io = Json.createObjectBuilder().add("tracker", i.tracker()).add("status", i.status()).add("closed", i.closed())
					.add("priority", i.priority()).add("doneRatio", i.doneRatio())
					.add("project", Json.createObjectBuilder().add("id", i.projectId()).add("name", i.projectName()));
			ApiSupport.addNullable(io, "assignedTo", i.assignedTo());
			ApiSupport.addNullable(io, "startDate", i.startDate() == null ? null : i.startDate().toString());
			ApiSupport.addNullable(io, "dueDate", i.dueDate() == null ? null : i.dueDate().toString());
			o.add("issue", io);
			JsonObjectBuilder rels = Json.createObjectBuilder();
			r.relations().forEach((type, ids) -> {
				JsonArrayBuilder a = Json.createArrayBuilder();
				ids.forEach(a::add);
				rels.add(type, a);
			});
			o.add("relations", rels);
		}
		return o;
	}

	private static void addInt(JsonObjectBuilder o, String name, Integer v) {
		if (v != null) {
			o.add(name, v);
		}
	}

	private static JsonObjectBuilder ref(long id, String name, String identifier) {
		return Json.createObjectBuilder().add("id", id).add("name", name).add("identifier", identifier);
	}
}
