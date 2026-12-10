/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;

import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.issue.query.IssueQuery.Filter;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.timelog.TimeEntryService;
import org.tamacat.tickets.web.api.TimeEntriesApi;

/**
 * {@code GET /time_entries.json}, {@code /projects/:id/time_entries.json} and
 * {@code /time_entries/:id.json} ({@code TimelogController#index} / {@code #show},
 * {@code timelog/index.api.rsb} / {@code show.api.rsb}).
 */
final class RestTimeEntries {

	private RestTimeEntries() {
	}

	static void index(Rest r, String projectKey) throws IOException {
		String key = projectKey != null ? projectKey : r.param("project_id");
		Project project = null;
		if (key != null && !key.isBlank()) {
			project = r.project(key, "view_time_entries");
		} else if (!r.access.allowedToGlobally("view_time_entries")) {
			throw RestStatus.forbidden();
		}
		List<Filter> filters = TimeEntriesApi.filters(r.req);
		if (project != null) {
			filters = filters.stream().filter(f -> !f.field().equals("project_id")).toList();
			if (filters.isEmpty()) {
				filters = TimeEntryService.DEFAULT_FILTERS;
			}
		}
		long[] ol = r.offsetAndLimit();
		QueryContext ctx = QueryContext.of(r.db(), r.app.settings(), r.user, r.app.clock().getZone(), r.app.clock());
		TimeEntryService service = new TimeEntryService(r.db(), r.app.settings(), r.app.clock());
		TimeEntryService.Result result = service.query(project == null ? null : project.id(), filters,
				TimeEntriesApi.sort(r.param("sort")), ol[0], (int) ol[1], r.access, ctx);
		MasterRepository masters = new MasterRepository(r.db());
		List<CustomField> fields = masters.customFields("TimeEntryCustomField");
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (TimeEntryService.Entry e : result.entries()) {
			a.add(entry(r, e.id(), fields, masters));
		}
		JsonObjectBuilder root = Json.createObjectBuilder().add("time_entries", a);
		r.meta(root, result.total(), ol[0], ol[1]);
		r.ok(root.build());
	}

	static void show(Rest r, String id) throws IOException {
		long entryId = RestIssues.id(id);
		TimeEntryService service = new TimeEntryService(r.db(), r.app.settings(), r.app.clock());
		TimeEntryService.Entry e = service.visible(entryId, r.access); // 404 / 403
		if (!r.access.allowedTo("view_time_entries", e.projectId())) {
			throw RestStatus.forbidden();
		}
		show(r, entryId, 200);
	}

	/** {@code show.api.rsb} of an entry; after {@code create} (201) without checking that it may be seen, as Redmine. */
	static void show(Rest r, long entryId, int status) throws IOException {
		MasterRepository masters = new MasterRepository(r.db());
		r.write(status, Json.createObjectBuilder().add("time_entry", entry(r, entryId, masters.customFields("TimeEntryCustomField"), masters))
				.build());
	}

	private record Raw(long id, long projectId, String projectName, Long issueId, long userId, Long activityId, String activityName,
			double hours, String comments, LocalDate spentOn, Instant createdOn, Instant updatedOn) {
	}

	private static JsonObjectBuilder entry(Rest r, long id, List<CustomField> fields, MasterRepository masters) {
		Raw e = r.db().queryOne(PreparedSql.of("select t.id, t.project_id, p.name, t.issue_id, t.user_id, t.activity_id, a.name activity,"
				+ " t.hours, t.comments, t.spent_on, t.created_on, t.updated_on, i.id issue from time_entries t"
				+ " join projects p on p.id = t.project_id left join enumerations a on a.id = t.activity_id"
				+ " left join issues i on i.id = t.issue_id where t.id = ?", id), x -> new Raw(x.getLong("id"), x.getLong("project_id"),
						x.getString("name"), x.getNullableLong("issue"), x.getLong("user_id"),
						x.getString("activity") == null ? null : x.getNullableLong("activity_id"), x.getString("activity"),
						x.getDouble("hours"), x.getString("comments"), x.getLocalDate("spent_on"), x.getInstant("created_on"),
						x.getInstant("updated_on"))).orElseThrow(RestStatus::notFound);
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", e.id()).add("project", Rest.idName(e.projectId(), e.projectName()));
		if (e.issueId() != null) {
			o.add("issue", Json.createObjectBuilder().add("id", e.issueId()));
		}
		r.principal(o, "user", e.userId());
		if (e.activityId() != null) {
			o.add("activity", Rest.idName(e.activityId(), e.activityName()));
		}
		o.add("hours", Rest.rubyFloat(Math.round(e.hours() * 100) / 100.0)); // hours.round(2).to_f
		Rest.text(o, "comments", e.comments());
		Rest.date(o, "spent_on", e.spentOn());
		Rest.time(o, "created_on", e.createdOn());
		Rest.time(o, "updated_on", e.updatedOn());
		r.customFields(o, "TimeEntry", e.id(), fields, cf -> masters.visibleBy(cf, e.projectId(), r.access));
		return o;
	}
}
