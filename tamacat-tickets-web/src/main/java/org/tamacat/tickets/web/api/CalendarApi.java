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

import org.tamacat.tickets.calendar.CalendarService;
import org.tamacat.tickets.common.ForbiddenException;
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
 * The calendar (T-605), Redmine's {@code CalendarsController#show}.
 *
 * <pre>
 * GET /api/calendar?project=&amp;year=&amp;month=&amp;query_id=   (or the issue list's filter parameters)
 * </pre>
 * The month's days, the issues starting or due in them and the versions dated in them. The query
 * is chosen as in the issue list: {@code query_id}, else the filter parameters, else the default
 * query (or the open issues). {@code view_calendar} in the project, or in some project without one.
 */
@WebServlet(urlPatterns = { "/api/calendar" })
public class CalendarApi extends ApiServlet {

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
		// find_optional_project: view_calendar in the project, or globally
		if (project != null ? !access.allowedTo("view_calendar", project.id()) : !access.allowedToGlobally("view_calendar")) {
			throw new ForbiddenException();
		}
		Long projectId = project == null ? null : project.id();
		SavedQueryRepository saved = new SavedQueryRepository(app().db(), app().settings());
		List<SavedQuery> savedQueries = saved.visible(access, user, projectId);
		SavedQuery selected = IssuesApi.selectedQuery(req, saved, savedQueries, access, user, projectId);
		java.util.Set<String> available = new org.tamacat.tickets.issue.query.QueryEditService(app().db(), app().settings())
				.availableFilters(projectId, access, user);
		List<Filter> filters = IssuesApi.queryFilters(req, selected, available);
		// @query.group_by = nil; @query.sort_criteria = nil
		IssueQuery query = new IssueQuery(projectId, filters, List.of(), 1, 1);

		QueryContext ctx = QueryContext.of(app().db(), app().settings(), user, app().clock().getZone(), app().clock());
		CalendarService service = new CalendarService(app().db(), app().settings());
		CalendarService.Month month = service.month(req.getParameter("year"), req.getParameter("month"), ctx.today());

		IssueQueryService qs = new IssueQueryService(app().db(), app().settings());
		Map<String, String> invalid = qs.validate(filters, projectId, access);
		JsonArrayBuilder issues = Json.createArrayBuilder();
		JsonArrayBuilder versions = Json.createArrayBuilder();
		if (invalid.isEmpty()) {
			for (IssueQueryService.Row r : service.issues(query, access, ctx, month)) {
				JsonObjectBuilder o = Json.createObjectBuilder().add("id", r.id()).add("tracker", r.trackerName()).add("subject", r.subject())
						.add("project", ref(r.projectId(), r.projectName(), r.projectIdentifier())).add("status", r.statusName())
						.add("closed", r.statusClosed()).add("priority", r.priorityName()).add("private", r.isPrivate());
				ApiSupport.addNullable(o, "startDate", r.startDate() == null ? null : r.startDate().toString());
				ApiSupport.addNullable(o, "dueDate", r.dueDate() == null ? null : r.dueDate().toString());
				ApiSupport.addNullable(o, "assignedTo", r.assignedToName());
				ApiSupport.addInstant(o, "closedOn", r.statusClosed() ? r.closedOn() : null);
				issues.add(o);
			}
			for (CalendarService.Version v : service.versions(query, access, month)) {
				versions.add(Json.createObjectBuilder().add("id", v.id()).add("name", v.name()).add("date", v.effectiveDate().toString())
						.add("project", ref(v.projectId(), v.projectName(), v.projectIdentifier())));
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
		service.nonWorkingDays().forEach(nonWorking::add);
		JsonObjectBuilder top = Json.createObjectBuilder();
		if (project != null) {
			top.add("project", ref(project.id(), project.name(), project.identifier()));
		}
		ApiSupport.ok(res, top.add("year", month.year()).add("month", month.month()).add("start", month.start().toString())
				.add("end", month.end().toString()).add("today", ctx.today().toString()).add("firstWday", month.firstWday())
				.add("nonWorkingDays", nonWorking).add("query", q).add("savedQueries", savedJson)
				.add("errors", ApiSupport.fieldErrors(invalid).getJsonObject("fields")).add("issues", issues).add("versions", versions)
				.add("canSaveQuery", projectId != null ? access.allowedTo("save_queries", projectId) : access.allowedToGlobally("save_queries"))
				.build());
	}

	private static JsonObjectBuilder ref(long id, String name, String identifier) {
		return Json.createObjectBuilder().add("id", id).add("name", name).add("identifier", identifier);
	}
}
