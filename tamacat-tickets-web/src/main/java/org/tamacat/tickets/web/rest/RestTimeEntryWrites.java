/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import org.tamacat.tickets.issue.IssueDetailService;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.timelog.TimeEntryService;

/** {@code TimelogController#create / #update / #destroy}. */
final class RestTimeEntryWrites {

	private RestTimeEntryWrites() {
	}

	private static TimeEntryService service(Rest r) {
		return new TimeEntryService(r.db(), r.app.settings(), r.app.clock());
	}

	/**
	 * {@code POST /time_entries.json}, {@code /projects/:id/time_entries.json},
	 * {@code /issues/:id/time_entries.json} {@code {"time_entry": {"issue_id" or "project_id",
	 * "spent_on", "hours", "activity_id", "comments", "user_id", "custom_fields"}}}: 201 with the entry.
	 */
	static void create(Rest r, String projectKey, String issueParam) throws IOException {
		Map<String, Object> attrs = r.attributes("time_entry");
		Long projectId = null;
		if (issueParam != null) {
			// find_optional_issue: the issue's project, log_time there
			long issueId = RestIssues.id(issueParam);
			var issue = new IssueDetailService(r.db(), r.app.settings()).visibleIssue(issueId, r.access);
			if (!r.access.allowedTo("log_time", issue.projectId())) {
				throw RestStatus.forbidden();
			}
			attrs.putIfAbsent("issue_id", String.valueOf(issueId));
		} else if (projectKey != null) {
			projectId = new ProjectRepository(r.db()).find(projectKey).orElseThrow(RestStatus::notFound).id();
			if (!r.access.allowedTo("log_time", projectId)) {
				throw RestStatus.forbidden();
			}
		} else if (!r.access.allowedToGlobally("log_time")) {
			throw RestStatus.forbidden();
		}
		long id = service(r).create(r.user, projectId, attrs);
		r.location("/time_entries/" + id);
		RestTimeEntries.show(r, id, 201);
	}

	/** {@code PUT /time_entries/:id.json}: 204; 404 when unknown, 403 unless editable. */
	static void update(Rest r, String id) throws IOException {
		long entryId = RestIssues.id(id);
		TimeEntryService service = service(r);
		service.visible(entryId, r.access); // find_time_entry: 404 / 403
		service.update(entryId, r.user, r.attributes("time_entry"));
		r.noContent();
	}

	/** {@code DELETE /time_entries/:id.json}: 204. */
	static void destroy(Rest r, String id) throws IOException {
		long entryId = RestIssues.id(id);
		TimeEntryService service = service(r);
		service.visible(entryId, r.access);
		service.delete(List.of(entryId), r.user);
		r.noContent();
	}
}
