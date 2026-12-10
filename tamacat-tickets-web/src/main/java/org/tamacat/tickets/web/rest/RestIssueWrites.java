/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonNumber;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;

import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.issue.IssueDetailService;
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.issue.edit.WatcherService;
import org.tamacat.tickets.project.ProjectRepository;

/**
 * Issues, their watchers and relations: {@code IssuesController#create / #update / #destroy},
 * {@code WatchersController#create / #destroy} and {@code IssueRelationsController}.
 */
final class RestIssueWrites {

	private RestIssueWrites() {
	}

	/**
	 * {@code POST /issues.json} and {@code /projects/:id/issues.json}: 201 with the issue
	 * ({@code show.api.rsb}) and its {@code Location}.
	 */
	static void create(Rest r, String projectKey) throws IOException {
		Map<String, Object> attrs = issueAttributes(r);
		Long pathProject = null;
		if (projectKey != null) {
			// find_optional_project: 404 for an unknown project; issue[project_id] may still move it
			pathProject = new ProjectRepository(r.db()).find(projectKey).orElseThrow(RestStatus::notFound).id();
			attrs.putIfAbsent("project_id", String.valueOf(pathProject));
		}
		Object target = attrs.get("project_id");
		Long targetId = target == null || String.valueOf(target).isBlank() ? null
				: new ProjectRepository(r.db()).find(String.valueOf(target)).map(p -> p.id()).orElse(null);
		if (targetId == null || !r.access.allowedTo("add_issues", targetId)) {
			if (pathProject != null && targetId != null && targetId.equals(pathProject)) {
				// no tracker allowed for new issues in the project (error_no_tracker_allowed_for_new_issue_in_project)
				throw RestStatus.forbidden();
			}
			// issue[project_id] not among allowed_target_projects: an issue without project
			Map<String, String> errors = new LinkedHashMap<>();
			Object subject = attrs.get("subject");
			if (subject == null || String.valueOf(subject).isBlank()) {
				errors.put("subject", "error.blank");
			}
			errors.put("project_id", "error.blank");
			errors.put("tracker_id", "error.blank");
			errors.put("status_id", "error.blank");
			r.validationErrors(errors);
			return;
		}
		IssueEditService service = r.app.issueEdit();
		IssueEditService.Saved saved;
		String copyFrom = r.value("copy_from");
		if (copyFrom != null && !copyFrom.isBlank()) {
			Map<String, String> options = new LinkedHashMap<>();
			for (String k : List.of("link_copy", "copy_attachments", "copy_subtasks")) {
				String v = r.value(k);
				if (v != null) {
					options.put(k, v);
				}
			}
			saved = service.copy(r.user, RestIssues.id(copyFrom), attrs, options);
		} else {
			saved = service.create(r.user, attrs);
		}
		r.location("/issues/" + saved.issueId());
		// show.api.rsb checks view_time_entries on @project: the project of the path, none for /issues.json
		RestIssues.show(r, String.valueOf(saved.issueId()), 201, pathProject == null ? 0L : pathProject);
	}

	/** {@code PUT /issues/:id.json}: 204. A stale {@code lock_version} is a 422 without messages, as Redmine. */
	static void update(Rest r, String id) throws IOException {
		long issueId = RestIssues.id(id);
		new IssueDetailService(r.db(), r.app.settings()).visibleIssue(issueId, r.access); // find_issue: 404 / 403
		Map<String, Object> attrs = issueAttributes(r);
		try {
			r.app.issueEdit().update(issueId, r.user, attrs);
		} catch (ConflictException e) {
			// StaleObjectError: @conflict, and render_validation_errors of an issue without errors
			r.validationErrors(Map.of());
			return;
		}
		r.noContent();
	}

	/** {@code DELETE /issues/:id.json}: 204. Without {@code todo}, the time entries are deleted with the issue. */
	static void destroy(Rest r, String id) throws IOException {
		long issueId = RestIssues.id(id);
		new IssueDetailService(r.db(), r.app.settings()).visibleIssue(issueId, r.access);
		String todo = r.value("todo");
		r.app.issueEdit().destroy(List.of(issueId), r.user, todo == null || todo.isBlank() ? "destroy" : todo,
				r.value("reassign_to_id"));
		r.noContent();
	}

	private static Map<String, Object> issueAttributes(Rest r) throws IOException {
		return r.attributes("issue");
	}

	private static String scalar(JsonValue v) {
		return v instanceof JsonString s ? s.getString() : v instanceof JsonNumber n ? n.toString() : String.valueOf(v);
	}

	// ---- watchers --------------------------------------------------------------------------

	/** {@code POST /issues/:id/watchers.json} {@code {"user_id": 3}} (or {@code watcher[user_ids]}): 204. */
	static void addWatcher(Rest r, String id) throws IOException {
		long issueId = RestIssues.id(id);
		List<Long> ids = new ArrayList<>();
		JsonValue watcher = r.body().get("watcher");
		if (watcher instanceof JsonObject w) {
			collectIds(w.containsKey("user_ids") ? w.get("user_ids") : w.get("user_id"), ids);
		} else {
			JsonValue v = r.body().get("user_id");
			if (v == null && r.param("user_id") != null) {
				v = Json.createValue(r.param("user_id"));
			}
			collectIds(v, ids);
		}
		new WatcherService(r.db()).add(issueId, r.user, ids);
		r.noContent();
	}

	private static void collectIds(JsonValue v, List<Long> ids) {
		if (v instanceof JsonArray a) {
			a.forEach(x -> collectIds(x, ids));
		} else if (v != null && v != JsonValue.NULL) {
			String s = scalar(v).strip();
			if (s.matches("\\d+")) {
				ids.add(Long.parseLong(s));
			}
		}
	}

	/** {@code DELETE /issues/:id/watchers/:user_id.json}: 204; 404 for an unknown principal. */
	static void removeWatcher(Rest r, String id, String userId) throws IOException {
		long issueId = RestIssues.id(id);
		new WatcherService(r.db()).remove(issueId, r.user, RestIssues.id(userId));
		r.noContent();
	}

	// ---- relations -------------------------------------------------------------------------

	/** {@code GET /issues/:id/relations.json}: the relations whose other issue is visible. */
	static void relations(Rest r, String id) throws IOException {
		long issueId = RestIssues.id(id);
		var row = new IssueDetailService(r.db(), r.app.settings()).visibleIssue(issueId, r.access);
		if (!r.access.allowedTo("view_issues", row.projectId())) {
			throw RestStatus.forbidden();
		}
		r.ok(Json.createObjectBuilder().add("relations", RestIssues.relations(r, issueId)).build());
	}

	private record Relation(long id, long from, long to, String type, Integer delay) {
	}

	private static Relation findRelation(Rest r, long id) {
		return r.db().queryOne(PreparedSql.of("select id, issue_from_id, issue_to_id, relation_type, delay from issue_relations where id = ?",
				id), x -> new Relation(x.getLong(1), x.getLong(2), x.getLong(3), x.getString(4), x.getNullableInt("delay")))
				.orElseThrow(RestStatus::notFound);
	}

	private static JsonObjectBuilder relation(Relation x) {
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", x.id()).add("issue_id", x.from()).add("issue_to_id", x.to())
				.add("relation_type", x.type());
		Rest.integer(o, "delay", x.delay());
		return o;
	}

	/** {@code GET /relations/:id.json}: 403 unless both issues are visible ({@code IssueRelation#visible?}). */
	static void relation(Rest r, String id) throws IOException {
		Relation x = findRelation(r, RestIssues.id(id));
		if (!RestIssues.visibleIssues(r, List.of(x.from(), x.to())).containsAll(List.of(x.from(), x.to()))) {
			throw RestStatus.forbidden();
		}
		r.ok(Json.createObjectBuilder().add("relation", relation(x)).build());
	}

	/**
	 * {@code POST /issues/:id/relations.json} {@code {"relation": {"issue_to_id", "relation_type", "delay"}}}:
	 * one relation per id; 201 with the last one when it was saved, else 422 with its errors.
	 */
	static void createRelation(Rest r, String id) throws IOException {
		long issueId = RestIssues.id(id);
		new IssueDetailService(r.db(), r.app.settings()).visibleIssue(issueId, r.access); // find_issue: 404 / 403
		JsonValue p = r.body().get("relation");
		JsonObject rel = p instanceof JsonObject o ? o : JsonValue.EMPTY_JSON_OBJECT;
		String to = rel.containsKey("issue_to_id") && rel.get("issue_to_id") != JsonValue.NULL ? scalar(rel.get("issue_to_id")) : "";
		String type = rel.get("relation_type") instanceof JsonString s ? s.getString() : null;
		String delay = rel.containsKey("delay") && rel.get("delay") != JsonValue.NULL ? scalar(rel.get("delay")) : null;
		List<IssueEditService.RelationResult> results;
		try {
			results = r.app.issueEdit().addRelations(issueId, r.user, type, to, delay);
		} catch (ForbiddenException e) {
			throw RestStatus.forbidden();
		}
		IssueEditService.RelationResult last = results.isEmpty() ? null : results.get(results.size() - 1);
		if (last == null || last.relationId() == null) {
			r.validationErrors(last == null ? Map.of("issue_to_id", "error.blank") : last.errors());
			return;
		}
		r.location("/relations/" + last.relationId());
		r.write(201, Json.createObjectBuilder().add("relation", relation(findRelation(r, last.relationId()))).build());
	}

	/** {@code DELETE /relations/:id.json}: 204. */
	static void destroyRelation(Rest r, String id) throws IOException {
		long relationId = RestIssues.id(id);
		findRelation(r, relationId);
		r.app.issueEdit().deleteRelation(relationId, r.user);
		r.noContent();
	}
}
