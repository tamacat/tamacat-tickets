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
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.activity.ActivityService;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.timelog.TimeEntryService;
import org.tamacat.tickets.user.UserAccount;

/**
 * The activity (T-207, Redmine's {@code /activity} and {@code /projects/{id}/activity}).
 * <pre>
 * GET /api/activity?project=&amp;from=YYYY-MM-DD&amp;with_subprojects=0|1&amp;user_id=&amp;show_issues=1...&amp;submit=1
 * </pre>
 * The days up to {@code from} (default today), the event types shown ({@code show_*}; with
 * {@code submit} they are saved as the user's default), the events by day.
 */
@WebServlet(urlPatterns = "/api/activity")
public class ActivityApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		Project project = null;
		String key = req.getParameter("project");
		if (key != null && !key.isBlank()) {
			project = new ProjectOverviewService(app().db(), app().settings()).visibleProject(key, access);
		} else if (!access.allowedToGlobally("view_project")) {
			throw new ForbiddenException();
		}
		List<String> show = new ArrayList<>();
		for (String t : ActivityService.EVENT_TYPES) {
			if (req.getParameter("show_" + t) != null) {
				show.add(t);
			}
		}
		String submit = req.getParameter("submit");
		ActivityService service = new ActivityService(app().db(), app().settings(), app().clock());
		ActivityService.Result r = service.index(project, new ActivityService.Params(req.getParameter("from"), req.getParameter("with_subprojects"),
				req.getParameter("user_id"), show, submit != null && !submit.isEmpty()), user, access);
		QueryContext ctx = QueryContext.of(app().db(), app().settings(), user, null, app().clock());

		JsonObjectBuilder o = Json.createObjectBuilder();
		if (project == null) {
			o.addNull("project");
		} else {
			Project p = project;
			boolean subprojects = new ProjectRepository(app().db()).visible(access, true).stream()
					.anyMatch(x -> x.id() != p.id() && p.contains(x));
			o.add("project", Json.createObjectBuilder().add("identifier", p.identifier()).add("name", p.name()).add("subprojects", subprojects));
		}
		o.add("eventTypes", Json.createArrayBuilder(r.eventTypes()));
		o.add("scope", Json.createArrayBuilder(r.scope()));
		o.add("from", r.from().toString()).add("to", r.to().toString()).add("days", r.days());
		o.add("previous", r.from().minusDays(1).toString());
		if (r.to().isBefore(ctx.today())) {
			o.add("next", r.to().plusDays(r.days()).toString());
		} else {
			o.addNull("next");
		}
		o.add("withSubprojects", r.withSubprojects());
		if (r.author() == null) {
			o.addNull("author");
		} else {
			o.add("author", Json.createObjectBuilder().add("id", r.author().id()).add("name", r.author().name()));
		}
		JsonArrayBuilder authors = Json.createArrayBuilder();
		service.authors(project, user, access).forEach(a -> authors.add(Json.createObjectBuilder().add("id", a.id()).add("name", a.name())));
		o.add("authors", authors);
		JsonArrayBuilder days = Json.createArrayBuilder();
		TimeEntryService times = new TimeEntryService(app().db(), app().settings(), app().clock());
		for (ActivityService.Day d : r.eventDays()) {
			JsonArrayBuilder events = Json.createArrayBuilder();
			d.entries().forEach(e -> {
				JsonObjectBuilder b = event(e.event()).add("grouped", e.grouped());
				if (e.event().data().get("hours") instanceof Double h) {
					b.add("hoursText", times.formatHours(h));
				}
				events.add(b);
			});
			days.add(Json.createObjectBuilder().add("date", d.date().toString()).add("events", events));
		}
		o.add("eventDays", days);
		ApiSupport.ok(res, o.build());
	}

	private static JsonObjectBuilder event(ActivityService.Event e) {
		JsonObjectBuilder b = Json.createObjectBuilder().add("kind", e.provider()).add("id", e.id()).add("type", e.eventType());
		ApiSupport.addInstant(b, "datetime", e.datetime());
		if (e.authorName() == null || e.authorName().isEmpty() && e.authorId() == null) {
			b.addNull("author");
		} else if (e.authorId() == null) {
			// a changeset's committer that is no user: the name as text
			b.add("author", Json.createObjectBuilder().add("name", e.authorName()));
		} else {
			b.add("author", Json.createObjectBuilder().add("id", e.authorId()).add("name", e.authorName()));
		}
		b.add("project", Json.createObjectBuilder().add("identifier", e.projectIdentifier() == null ? "" : e.projectIdentifier())
				.add("name", e.projectName() == null ? "" : e.projectName()));
		b.add("data", json(e.data()));
		return b.add("description", e.description() == null ? "" : e.description());
	}

	@SuppressWarnings("unchecked")
	static JsonObjectBuilder json(Map<String, Object> data) {
		JsonObjectBuilder b = Json.createObjectBuilder();
		data.forEach((k, v) -> {
			if (v == null) {
				b.addNull(k);
			} else if (v instanceof Map<?, ?> m) {
				b.add(k, json((Map<String, Object>) m));
			} else if (v instanceof Long l) {
				b.add(k, l);
			} else if (v instanceof Integer i) {
				b.add(k, i);
			} else if (v instanceof Double d) {
				b.add(k, d);
			} else if (v instanceof Boolean x) {
				b.add(k, x);
			} else {
				b.add(k, String.valueOf(v));
			}
		});
		return b;
	}
}
