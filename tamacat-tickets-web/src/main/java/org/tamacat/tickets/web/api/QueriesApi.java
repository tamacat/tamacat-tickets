/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.issue.query.IssueQuery.Filter;
import org.tamacat.tickets.issue.query.QueryEditService;
import org.tamacat.tickets.issue.query.SavedQueryRepository;
import org.tamacat.tickets.issue.query.SavedQueryRepository.SavedQuery;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.user.UserAccount;

/**
 * Saved issue queries (T-205), with the parameters of Redmine's query form.
 *
 * <pre>
 * GET    /api/queries/{id}        the query to edit (403 unless editable)
 * POST   /api/queries {"project": "demo" (or null), "f": [...], "op": {...}, "v": {...}, "c": [...], "t": [...],
 *                      "group_by": "status", "sort": "priority:desc,id", "default_columns": false, "query_is_for_all": false,
 *                      "query": {"name", "description", "visibility": "0|1|2", "role_ids": ["3"]}}   201 {"id"}
 * PUT    /api/queries/{id}        (the same body)
 * DELETE /api/queries/{id}
 * </pre>
 */
@WebServlet(urlPatterns = { "/api/queries", "/api/queries/*" })
public class QueriesApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	private QueryEditService service() {
		return new QueryEditService(app().db(), app().settings());
	}

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getRequestURI());
		}
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		SavedQueryRepository repo = new SavedQueryRepository(app().db(), app().settings());
		SavedQuery q = repo.findForEdit(id(seg[0])).orElseThrow(() -> new NotFoundException("query"));
		if (!QueryEditService.editableBy(q, user, access)) {
			throw new ForbiddenException();
		}
		JsonArrayBuilder filters = Json.createArrayBuilder();
		q.filters().forEach(f -> filters.add(Json.createObjectBuilder().add("field", f.field()).add("operator", f.operator())
				.add("values", Json.createArrayBuilder(f.values()))));
		JsonArrayBuilder sort = Json.createArrayBuilder();
		q.sort().forEach(s -> sort.add(Json.createObjectBuilder().add("column", s.column()).add("desc", s.desc())));
		JsonObjectBuilder b = Json.createObjectBuilder().add("id", q.id()).add("name", q.name()).add("visibility", q.visibility())
				.add("roleIds", Json.createArrayBuilder(repo.roleIds(q.id()))).add("filters", filters).add("sort", sort)
				.add("columns", Json.createArrayBuilder(q.columns())).add("totals", Json.createArrayBuilder(q.totals() == null ? List.of()
						: q.totals()));
		ApiSupport.addNullable(b, "description", q.description());
		ApiSupport.addNullable(b, "groupBy", q.groupBy());
		if (q.projectId() == null) {
			b.addNull("projectId");
		} else {
			b.add("projectId", q.projectId());
		}
		ApiSupport.ok(res, b.build());
	}

	private static String str(JsonObject o, String key) {
		if (o == null || !o.containsKey(key) || o.isNull(key)) {
			return null;
		}
		JsonValue v = o.get(key);
		return v instanceof JsonString s ? s.getString() : v.toString();
	}

	private static List<String> list(JsonObject o, String key) {
		if (o == null || !o.containsKey(key) || o.isNull(key)) {
			return null;
		}
		List<String> l = new ArrayList<>();
		JsonArray a = o.getJsonArray(key);
		a.forEach(v -> l.add(v instanceof JsonString s ? s.getString() : v.toString()));
		return l;
	}

	private static boolean flag(JsonObject o, String key) {
		return o.containsKey(key) && !o.isNull(key) && o.get(key) != JsonValue.FALSE && !"".equals(str(o, key));
	}

	/** The body as Redmine's parameters. */
	static QueryEditService.Params params(JsonObject body) {
		List<Filter> filters = null;
		List<String> fields = list(body, "f");
		if (fields != null) {
			JsonObject ops = body.containsKey("op") && !body.isNull("op") ? body.getJsonObject("op") : JsonValue.EMPTY_JSON_OBJECT;
			JsonObject vals = body.containsKey("v") && !body.isNull("v") ? body.getJsonObject("v") : JsonValue.EMPTY_JSON_OBJECT;
			filters = new ArrayList<>();
			for (String field : fields) {
				if (field.isBlank()) {
					continue;
				}
				List<String> v = list(vals, field);
				filters.add(new Filter(field, str(ops, field) == null ? "=" : str(ops, field), v == null ? List.of() : v));
			}
		}
		JsonObject q = body.containsKey("query") && !body.isNull("query") ? body.getJsonObject("query") : JsonValue.EMPTY_JSON_OBJECT;
		return new QueryEditService.Params(filters, list(body, "c"), list(body, "t"), str(body, "group_by"), str(body, "sort"),
				flag(body, "default_columns"), flag(body, "query_is_for_all"), str(q, "name"), str(q, "description"), str(q, "visibility"),
				list(q, "role_ids"));
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		if (segments(req).length != 0) {
			throw new NotFoundException(req.getRequestURI());
		}
		UserAccount user = user(req);
		JsonObject body = ApiSupport.readObject(req);
		String key = ApiSupport.str(body, "project");
		Long projectId = key == null || key.isBlank() ? null
				: new ProjectOverviewService(app().db(), app().settings()).visibleProject(key, app().access(user)).id();
		long id = service().create(projectId, user, params(body));
		ApiSupport.write(res, HttpServletResponse.SC_CREATED, Json.createObjectBuilder().add("id", id).build());
	}

	@Override
	protected void doPut(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getRequestURI());
		}
		service().update(id(seg[0]), user(req), params(ApiSupport.readObject(req)));
		ApiSupport.ok(res, Json.createObjectBuilder().add("id", id(seg[0])).build());
	}

	@Override
	protected void doDelete(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getRequestURI());
		}
		service().destroy(id(seg[0]), user(req));
		ApiSupport.ok(res, Json.createObjectBuilder().add("deleted", true).build());
	}
}
