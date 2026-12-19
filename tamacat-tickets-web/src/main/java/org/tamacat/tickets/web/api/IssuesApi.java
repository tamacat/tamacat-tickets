/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.format.FormatContext;
import org.tamacat.tickets.format.TextFormatter;
import org.tamacat.tickets.issue.CustomFieldValues;
import org.tamacat.tickets.issue.IssueDetailService;
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.issue.query.IssueQuery;
import org.tamacat.tickets.issue.query.IssueQuery.Filter;
import org.tamacat.tickets.issue.query.IssueQuery.Sort;
import org.tamacat.tickets.issue.query.IssueQueryService;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.issue.query.SavedQueryRepository;
import org.tamacat.tickets.issue.query.SavedQueryRepository.SavedQuery;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;

/**
 * The issue list (T-104), with Redmine's URL parameters so that Redmine links keep working.
 * <pre>
 * GET /api/issues?project=demo&amp;query_id=3
 * GET /api/issues?set_filter=1&amp;f[]=status_id&amp;op[status_id]=o&amp;f[]=tracker_id&amp;op[tracker_id]==&amp;v[tracker_id][]=1
 *                &amp;sort=priority:desc,id&amp;page=2&amp;per_page=50
 * GET /api/issues?tracker_id=1&amp;assigned_to_id=me        (short form: "=" values, or o / c / * / !*)
 * GET /api/issues/options?project=demo                  values for the filter form
 * </pre>
 * Without filter parameters the default query applies ({@code IssueQuery.default}), else the
 * built-in default (open issues). A filter not supported yet answers 400 {@code error.query.unsupported}.
 */
@WebServlet(urlPatterns = { "/api/issues", "/api/issues/*" })
public class IssuesApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		String[] path = segments(req);
		if (path.length == 1 && path[0].equals("context_menu")) {
			contextMenu(req, res, user);
			return;
		}
		if (path.length == 1 && path[0].matches("\\d+")) {
			detail(req, res, Long.parseLong(path[0]), access, user);
			return;
		}
		Project project = null;
		String key = req.getParameter("project");
		if (key != null && !key.isBlank()) {
			project = new ProjectOverviewService(app().db(), app().settings()).visibleProject(key, access);
		}
		// Redmine: authorize (project) / authorize_global (all projects) for view_issues
		if (project != null ? !access.allowedTo("view_issues", project.id()) : !access.allowedToGlobally("view_issues")) {
			throw new org.tamacat.tickets.common.ForbiddenException();
		}
		String[] seg = segments(req);
		if (seg.length == 1 && seg[0].equals("options")) {
			options(res, project, access);
			return;
		}
		// GET /api/issues/csv (T-210): the same query as CSV
		boolean csv = seg.length == 1 && seg[0].equals("csv");
		if (seg.length > 0 && !csv) {
			throw new NotFoundException(req.getPathInfo());
		}
		Long projectId = project == null ? null : project.id();
		SavedQueryRepository saved = new SavedQueryRepository(app().db(), app().settings());
		List<SavedQuery> savedQueries = saved.visible(access, user, projectId);

		SavedQuery selected = selectedQuery(req, saved, savedQueries, access, user, projectId);
		List<Filter> filters;
		List<String> columns = IssueQueryService.DEFAULT_COLUMNS;
		List<Sort> sort = parseSort(req.getParameter("sort"));
		String groupBy = req.getParameter("group_by");
		List<String> totals = req.getParameterValues("t[]") == null ? null : List.of(req.getParameterValues("t[]"));
		if (selected != null && !hasFilterParams(req)) {
			filters = selected.filters();
			if (sort.isEmpty()) {
				sort = selected.sort();
			}
			if (!selected.columns().isEmpty()) {
				columns = selected.columns();
			}
			if (groupBy == null) {
				groupBy = selected.groupBy();
			}
			if (totals == null) {
				totals = selected.totals();
			}
		} else {
			filters = hasFilterParams(req) ? parseFilters(req) : IssueQuery.DEFAULT_FILTERS;
		}
		if (totals == null) {
			totals = saved.defaultTotals();
		}
		// build_from_params: only the available filters and totals
		java.util.Set<String> available = new org.tamacat.tickets.issue.query.QueryEditService(app().db(), app().settings())
				.availableFilters(projectId, access, user);
		filters = filters.stream().filter(f -> available.contains(f.field())).toList();
		IssueQueryService service = new IssueQueryService(app().db(), app().settings());
		List<String> availableTotals = service.availableTotals(projectId, access);
		List<String> requested = totals;
		totals = availableTotals.stream().filter(requested::contains).toList();
		if (groupBy != null && !IssueQueryService.groupable(groupBy)) {
			groupBy = null;
		}
		Map<String, String> invalid = service.validate(filters, projectId, access);
		if (!invalid.isEmpty()) {
			ApiSupport.write(res, HttpServletResponse.SC_BAD_REQUEST, Json.createObjectBuilder().add("error", "error.query.invalid")
					.add("fields", ApiSupport.fieldErrors(invalid).getJsonObject("fields")).build());
			return;
		}
		if (csv) {
			// c[]: the columns of the export dialog, else the query's
			String[] c = req.getParameterValues("c[]");
			List<String> csvColumns = c != null ? List.of(c) : selected != null && !selected.columns().isEmpty() ? selected.columns() : null;
			QueryContext cctx = QueryContext.of(app().db(), app().settings(), user, app().clock().getZone(), app().clock());
			String lang = org.tamacat.tickets.web.WebSession.locale(req);
			String encoding = req.getParameter("encoding");
			byte[] body = new org.tamacat.tickets.issue.query.CsvExport(app().db(), app().settings()).issues(
					new IssueQuery(projectId, filters, sort, 1, 1000, groupBy, totals), csvColumns, lang, encoding, req.getParameter("field_separator"),
					access, cctx);
			ApiSupport.csv(res, body, selected == null ? null : selected.name(), "issues", org.tamacat.tickets.issue.query.CsvWriter.charset(
					encoding == null || encoding.isBlank() ? org.tamacat.tickets.issue.query.CsvLocale.of(lang).encoding() : encoding));
			return;
		}
		int page = parseInt(req.getParameter("page"), 1);
		int perPage = parseInt(req.getParameter("per_page"), IssueQuery.PER_PAGE_OPTIONS.get(0));
		if (!IssueQuery.PER_PAGE_OPTIONS.contains(perPage)) {
			perPage = IssueQuery.PER_PAGE_OPTIONS.get(0);
		}
		IssueQuery query = new IssueQuery(projectId, filters, sort, page, perPage, groupBy, totals);
		QueryContext ctx = QueryContext.of(app().db(), app().settings(), user, app().clock().getZone(), app().clock());
		IssueQueryService.Result result;
		List<IssueQueryService.Group> groups;
		Map<String, Number> totalValues;
		Map<Long, Object> rowGroups;
		try {
			result = service.run(query, access, ctx);
			groups = service.groups(query, access, ctx);
			totalValues = service.totals(query, access, ctx);
			rowGroups = service.groupValues(query, result.issues().stream().map(IssueQueryService.Row::id).toList(), ctx);
		} catch (IssueQueryService.UnsupportedFilterException e) {
			ApiSupport.write(res, HttpServletResponse.SC_BAD_REQUEST, Json.createObjectBuilder()
					.add("error", "error.query.unsupported").add("detail", e.getMessage()).build());
			return;
		}

		JsonArrayBuilder issues = Json.createArrayBuilder();
		boolean grouped = query.groupBy() != null;
		result.issues().forEach(r -> {
			JsonObjectBuilder b = row(r);
			if (grouped) {
				b.add("group", groupKey(rowGroups.get(r.id())));
			}
			issues.add(b);
		});
		Map<Object, String> labels = service.groupLabels(query.groupBy(), groups.stream().map(IssueQueryService.Group::value).toList());
		JsonArrayBuilder groupsJson = Json.createArrayBuilder();
		for (IssueQueryService.Group g : groups) {
			JsonObjectBuilder o = Json.createObjectBuilder().add("key", groupKey(g.value())).add("count", g.count());
			if (g.value() == null) {
				o.addNull("label");
			} else {
				o.add("label", g.value() instanceof Boolean bo ? (bo ? "1" : "0") : labels.getOrDefault(g.value(), String.valueOf(g.value())));
			}
			o.add("totals", numbers(g.totals()));
			groupsJson.add(o);
		}
		JsonArrayBuilder savedJson = Json.createArrayBuilder();
		savedQueries.forEach(q -> savedJson.add(Json.createObjectBuilder().add("id", q.id()).add("name", q.name())
				.add("global", q.projectId() == null)));
		JsonObjectBuilder q = Json.createObjectBuilder()
				.add("filters", filtersJson(query.filters()))
				.add("sort", sortJson(query.sort()))
				.add("columns", strings(columns))
				.add("totals", strings(query.totals()));
		if (query.groupBy() == null) {
			q.addNull("groupBy");
		} else {
			q.add("groupBy", query.groupBy());
		}
		if (selected != null) {
			q.add("id", selected.id()).add("name", selected.name())
					.add("editable", org.tamacat.tickets.issue.query.QueryEditService.editableBy(selected, user, access));
		}
		JsonObjectBuilder top = Json.createObjectBuilder();
		if (project != null) {
			top.add("project", Json.createObjectBuilder().add("id", project.id()).add("identifier", project.identifier())
					.add("name", project.name()));
			top.add("canAddIssues", access.allowedTo("add_issues", project.id()));
		}
		// the "Import" link (T-502): import_issues and add_issues in the project, or in some project
		top.add("canImportIssues", project != null
				? access.allowedTo("import_issues", project.id()) && access.allowedTo("add_issues", project.id())
				: org.tamacat.tickets.imports.IssueImportService.authorized(access));
		ApiSupport.ok(res, top
				.add("query", q)
				.add("savedQueries", savedJson)
				.add("total", result.total())
				.add("page", result.page())
				.add("perPage", result.perPage())
				.add("perPageOptions", ints(IssueQuery.PER_PAGE_OPTIONS))
				.add("issues", issues)
				.add("groups", groupsJson)
				.add("totals", numbers(totalValues))
				.add("availableTotals", strings(availableTotals))
				.add("canSaveQuery", projectId != null ? access.allowedTo("save_queries", projectId) : access.allowedToGlobally("save_queries"))
				.build());
	}

	/** A group value as the page keys it ("" for none, "1" / "0" for booleans). */
	private static String groupKey(Object v) {
		return v == null ? "" : v instanceof Boolean b ? (b ? "1" : "0") : String.valueOf(v);
	}

	private static JsonObjectBuilder numbers(Map<String, Number> m) {
		JsonObjectBuilder o = Json.createObjectBuilder();
		m.forEach((k, v) -> {
			if (v instanceof Long l) {
				o.add(k, l);
			} else {
				o.add(k, v.doubleValue());
			}
		});
		return o;
	}

	// ---- parameters (Redmine's names) ------------------------------------------------------

	/**
	 * {@code retrieve_query}: the saved query of {@code query_id} (404 when not visible), else
	 * without filter parameters the default query ({@code IssueQuery.default}), else none.
	 */
	public static SavedQuery selectedQuery(HttpServletRequest req, SavedQueryRepository saved, List<SavedQuery> visible, AccessControl access,
			UserAccount user, Long projectId) {
		String queryId = req.getParameter("query_id");
		if (queryId != null && queryId.matches("\\d+")) {
			return visible.stream().filter(q -> q.id() == Long.parseLong(queryId)).findFirst()
					.orElseThrow(() -> new NotFoundException("query " + queryId));
		}
		return hasFilterParams(req) ? null : saved.defaultQuery(access, user, projectId).orElse(null);
	}

	/**
	 * The filters of a query: the saved query's when one is selected and no filter parameters are
	 * given, else the parameters' (or the built-in open issues), keeping only the available ones.
	 */
	public static List<Filter> queryFilters(HttpServletRequest req, SavedQuery selected, java.util.Set<String> available) {
		List<Filter> filters = selected != null && !hasFilterParams(req) ? selected.filters()
				: hasFilterParams(req) ? parseFilters(req) : IssueQuery.DEFAULT_FILTERS;
		return filters.stream().filter(f -> available.contains(f.field())).toList();
	}

	/** The filters as JSON ({field, operator, values}). */
	public static JsonArrayBuilder filtersArray(List<Filter> filters) {
		return filtersJson(filters);
	}

	public static boolean hasFilterParams(HttpServletRequest req) {
		if (req.getParameter("set_filter") != null || req.getParameterValues("f[]") != null) {
			return true;
		}
		for (String name : req.getParameterMap().keySet()) {
			if (IssueQueryService.filterable(name)) {
				return true;
			}
		}
		return false;
	}

	/** {@code f[] / op[field] / v[field][]}, or the short form {@code field=value}. */
	public static List<Filter> parseFilters(HttpServletRequest req) {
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
			return filters;
		}
		// short form: status_id=o, tracker_id=1|2, assigned_to_id=me, due_date=!*
		for (Map.Entry<String, String[]> e : new LinkedHashMap<>(req.getParameterMap()).entrySet()) {
			if (!IssueQueryService.filterable(e.getKey()) || e.getValue().length == 0) {
				continue;
			}
			String v = e.getValue()[0];
			if (List.of("o", "c", "*", "!*").contains(v)) {
				filters.add(new Filter(e.getKey(), v, List.of("")));
			} else if (v.startsWith("!")) {
				filters.add(new Filter(e.getKey(), "!", List.of(v.substring(1).split("\\|"))));
			} else {
				filters.add(new Filter(e.getKey(), "=", List.of(v.split("\\|"))));
			}
		}
		if (filters.stream().noneMatch(f -> f.field().equals("status_id"))) {
			filters.add(0, IssueQuery.DEFAULT_FILTERS.get(0)); // Redmine keeps "open" unless the status is given
		}
		return filters;
	}

	/** {@code sort=priority:desc,id} (Redmine's sort parameter). */
	public static List<Sort> parseSort(String param) {
		List<Sort> sort = new ArrayList<>();
		if (param == null || param.isBlank()) {
			return sort;
		}
		for (String part : param.split(",")) {
			String[] cd = part.strip().split(":");
			if (!cd[0].isEmpty() && IssueQueryService.sortable(cd[0])) {
				sort.add(new Sort(cd[0], cd.length > 1 && cd[1].equalsIgnoreCase("desc")));
			}
			if (sort.size() == 3) {
				break; // Redmine keeps three criteria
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

	// ---- create, update and the form (T-106) ------------------------------------------------

	/** Issue texts (descriptions) may be long: 1 MiB of JSON. */
	private static final long MAX_ISSUE_BODY = 1024 * 1024;

	/**
	 * {@code POST /api/issues} {"issue": {"project_id": "demo", ...}}: 201 {"id"}.
	 * {@code POST /api/issues/form} {"issueId": 12 (or none), "issue": {...}}: the form for these values.
 * With {@code "copy_from": "12"} (and {@code link_copy}, {@code copy_attachments}, {@code copy_subtasks}): a copy (T-209).
	 */
	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		String[] seg = segments(req);
		jakarta.json.JsonObject body = ApiSupport.readObject(req, MAX_ISSUE_BODY);
		Map<String, Object> params = params(body.getJsonObject("issue"));
		IssueEditService service = app().issueEdit();
		if (seg.length == 1 && seg[0].equals("form")) {
			Long issueId = body.containsKey("issueId") && !body.isNull("issueId") ? body.getJsonNumber("issueId").longValue() : null;
			if (str(body, "copy_from") != null) {
				params.put("copy_from", str(body, "copy_from"));
			}
			ApiSupport.ok(res, formJson(service.form(user, issueId, params), IssueDetailService.minutesFormat(app().settings())).build());
			return;
		}
		if (seg.length == 1 && seg[0].equals("bulk_update")) {
			// {"ids": [1, 2], "issue": {"status_id": "3", "assigned_to_id": "none", ...}, "notes": "..."}
			IssueEditService.BulkResult r = service.bulkUpdate(ids(body), user, params, str(body, "notes"));
			JsonArrayBuilder unsaved = Json.createArrayBuilder();
			r.unsaved().forEach((id, errors) -> unsaved.add(Json.createObjectBuilder().add("id", id)
					.add("fields", ApiSupport.fieldErrors(errors).getJsonObject("fields"))));
			ApiSupport.ok(res, Json.createObjectBuilder().add("saved", Json.createArrayBuilder(r.saved())).add("unsaved", unsaved).build());
			return;
		}
		if (seg.length == 1 && seg[0].equals("destroy")) {
			// {"ids": [1, 2], "todo": "destroy" | "nullify" | "reassign", "reassign_to_id": "12"}: 409 error.issue.timeEntries
			service.destroy(ids(body), user, str(body, "todo"), str(body, "reassign_to_id"));
			ApiSupport.ok(res, Json.createObjectBuilder().add("deleted", true).build());
			return;
		}
		if (seg.length == 1 && seg[0].equals("watch")) {
			// {"ids": [1, 2], "watch": true}: the user watches (or stops watching) the issues
			var watchers = new org.tamacat.tickets.issue.edit.WatcherService(app().db());
			boolean watch = ApiSupport.bool(body, "watch", true);
			for (long id : ids(body)) {
				if (watch) {
					watchers.watch(id, user);
				} else {
					watchers.unwatch(id, user);
				}
			}
			ApiSupport.ok(res, Json.createObjectBuilder().add("watching", watch).build());
			return;
		}
		if (seg.length == 2 && seg[0].matches("\\d+")) {
			long issueId = id(seg[0]);
			switch (seg[1]) {
			case "relations" -> {
				// {"relation_type": "blocks", "issue_to_id": "12, 13", "delay": "2"}
				var results = service.addRelations(issueId, user, body.containsKey("relation_type") && !body.isNull("relation_type")
						? body.getString("relation_type") : null, str(body, "issue_to_id"), str(body, "delay"));
				JsonArrayBuilder a = Json.createArrayBuilder();
				results.forEach(r -> {
					JsonObjectBuilder o = Json.createObjectBuilder().add("issueTo", r.issueTo());
					if (r.relationId() == null) {
						o.addNull("id");
					} else {
						o.add("id", r.relationId());
					}
					JsonObjectBuilder errs = Json.createObjectBuilder();
					r.errors().forEach(errs::add);
					a.add(o.add("errors", errs));
				});
				ApiSupport.ok(res, Json.createObjectBuilder().add("results", a).build());
				return;
			}
			case "watchers" -> {
				List<Long> ids = new ArrayList<>();
				if (body.containsKey("user_ids")) {
					body.getJsonArray("user_ids").forEach(v -> ids.add(Long.parseLong(v.toString().replace("\"", ""))));
				}
				new org.tamacat.tickets.issue.edit.WatcherService(app().db()).add(issueId, user, ids);
				ApiSupport.ok(res, Json.createObjectBuilder().add("id", issueId).build());
				return;
			}
			case "watch" -> {
				new org.tamacat.tickets.issue.edit.WatcherService(app().db()).watch(issueId, user);
				ApiSupport.ok(res, Json.createObjectBuilder().add("id", issueId).build());
				return;
			}
			default -> throw new NotFoundException(req.getPathInfo());
			}
		}
		if (seg.length > 0) {
			throw new NotFoundException(req.getPathInfo());
		}
		// copy_from (T-209): the copy of an issue, with link_copy / copy_attachments / copy_subtasks
		String copyFrom = str(body, "copy_from");
		IssueEditService.Saved saved;
		if (copyFrom != null && !copyFrom.isBlank()) {
			Map<String, String> options = new java.util.HashMap<>();
			for (String k : List.of("link_copy", "copy_attachments", "copy_subtasks")) {
				if (str(body, k) != null) {
					options.put(k, str(body, k));
				}
			}
			saved = service.copy(user, id(copyFrom), params, options);
		} else {
			saved = service.create(user, params);
		}
		ApiSupport.write(res, HttpServletResponse.SC_CREATED, Json.createObjectBuilder().add("id", saved.issueId())
				.add("lockVersion", saved.lockVersion()).build());
	}

	/**
	 * {@code DELETE /api/issues/{id}/watch} (stop watching), {@code DELETE /api/issues/{id}/watchers/{userId}},
	 * {@code DELETE /api/issues/{id}/relations/{relationId}}.
	 */
	@Override
	protected void doDelete(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		String[] seg = segments(req);
		if (seg.length >= 2 && seg[0].matches("\\d+")) {
			long issueId = id(seg[0]);
			var watchers = new org.tamacat.tickets.issue.edit.WatcherService(app().db());
			if (seg.length == 2 && seg[1].equals("watch")) {
				watchers.unwatch(issueId, user);
				ApiSupport.ok(res, Json.createObjectBuilder().add("id", issueId).build());
				return;
			}
			if (seg.length == 3 && seg[1].equals("watchers")) {
				watchers.remove(issueId, user, id(seg[2]));
				ApiSupport.ok(res, Json.createObjectBuilder().add("id", issueId).build());
				return;
			}
			if (seg.length == 3 && seg[1].equals("relations")) {
				app().issueEdit().deleteRelation(id(seg[2]), user);
				ApiSupport.ok(res, Json.createObjectBuilder().add("id", issueId).build());
				return;
			}
		}
		throw new NotFoundException(req.getPathInfo());
	}

	/** The "ids" of a body: numbers or strings. */
	private static List<Long> ids(jakarta.json.JsonObject body) {
		List<Long> ids = new ArrayList<>();
		if (body.containsKey("ids") && !body.isNull("ids")) {
			body.getJsonArray("ids").forEach(v -> {
				String s = v.toString().replace("\"", "").strip();
				if (!s.matches("\\d+")) {
					throw new BadRequestException("ids");
				}
				ids.add(Long.parseLong(s));
			});
		}
		if (ids.isEmpty()) {
			throw new NotFoundException("issues");
		}
		return ids;
	}

	/** {@code GET /api/issues/context_menu?ids[]=1&ids[]=2}: what the selected issues allow (Redmine's context menu). */
	private void contextMenu(HttpServletRequest req, HttpServletResponse res, UserAccount user) throws IOException {
		String[] values = req.getParameterValues("ids[]");
		List<Long> ids = new ArrayList<>();
		if (values != null) {
			for (String v : values) {
				for (String part : v.split(",")) {
					if (part.strip().matches("\\d+")) {
						ids.add(Long.parseLong(part.strip()));
					}
				}
			}
		}
		if (ids.isEmpty()) {
			throw new NotFoundException("issues");
		}
		IssueEditService.ContextMenu m = app().issueEdit().contextMenu(ids, user);
		JsonObjectBuilder can = Json.createObjectBuilder().add("edit", m.canEdit()).add("delete", m.canDelete()).add("logTime", m.canLogTime()).add("copy", m.canCopy());
		JsonArrayBuilder versions = Json.createArrayBuilder();
		m.versions().forEach(v -> {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", String.valueOf(v.id())).add("name", v.name());
			ApiSupport.addNullable(o, "project", v.projectName());
			versions.add(o);
		});
		JsonArrayBuilder fields = Json.createArrayBuilder();
		m.customFields().forEach(f -> fields.add(Json.createObjectBuilder().add("id", f.id()).add("name", f.name())
				.add("required", f.required()).add("options", options(f.options()))));
		JsonObjectBuilder selected = Json.createObjectBuilder();
		m.selected().forEach((k, v) -> ApiSupport.addNullable(selected, k, v));
		JsonObjectBuilder b = Json.createObjectBuilder().add("ids", Json.createArrayBuilder(m.ids())).add("can", can)
				.add("watched", m.watched()).add("statuses", options(m.statuses())).add("trackers", options(m.trackers()))
				.add("priorities", options(m.priorities())).add("priorityDerived", m.priorityDerived()).add("versions", versions)
				.add("assignables", options(m.assignables())).add("assignableMe", m.assignableMe())
				.add("categories", options(m.categories())).add("doneRatios", Json.createArrayBuilder(m.doneRatios()))
				.add("doneRatioDerived", m.doneRatioDerived()).add("customFields", fields).add("descendants", m.descendants())
				.add("hours", m.hours());
		if (!m.selected().isEmpty()) {
			b.add("selected", selected);
		}
		if (m.projectId() == null) {
			b.addNull("projectId");
		} else {
			b.add("projectId", m.projectId());
		}
		if (user != null) {
			b.add("me", user.id());
		}
		ApiSupport.ok(res, b.build());
	}

	private static String str(jakarta.json.JsonObject o, String key) {
		if (!o.containsKey(key) || o.isNull(key)) {
			return null;
		}
		jakarta.json.JsonValue v = o.get(key);
		return v instanceof jakarta.json.JsonString s ? s.getString() : v.toString();
	}

	/** {@code PUT /api/issues/{id}} {"issue": {..., "notes", "lock_version"}}: 409 when someone saved it meanwhile. */
	@Override
	protected void doPut(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getPathInfo());
		}
		long id = id(seg[0]);
		jakarta.json.JsonObject body = ApiSupport.readObject(req, MAX_ISSUE_BODY);
		IssueEditService.Saved saved = app().issueEdit()
				.update(id, user, params(body.getJsonObject("issue")));
		JsonObjectBuilder b = Json.createObjectBuilder().add("id", saved.issueId()).add("lockVersion", saved.lockVersion());
		if (saved.journalId() == null) {
			b.addNull("journalId");
		} else {
			b.add("journalId", saved.journalId());
		}
		ApiSupport.ok(res, b.build());
	}

	/** Redmine's issue[...] parameters from JSON: strings, lists of strings, maps (custom_field_values). */
	public static Map<String, Object> params(jakarta.json.JsonObject o) {
		Map<String, Object> m = new LinkedHashMap<>();
		if (o == null) {
			return m;
		}
		o.forEach((k, v) -> m.put(k, param(v)));
		return m;
	}

	private static Object param(jakarta.json.JsonValue v) {
		return switch (v.getValueType()) {
		case NULL -> "";
		case STRING -> ((jakarta.json.JsonString) v).getString();
		case TRUE -> "1";
		case FALSE -> "0";
		case NUMBER -> v.toString();
		case ARRAY -> {
			List<Object> l = new ArrayList<>();
			v.asJsonArray().forEach(x -> l.add(param(x)));
			yield l;
		}
		case OBJECT -> params(v.asJsonObject());
		};
	}

	private static JsonObjectBuilder formJson(IssueEditService.Form f, boolean minutes) {
		JsonObjectBuilder values = Json.createObjectBuilder();
		f.values().forEach((k, v) -> {
			if (v == null) {
				values.addNull(k);
			} else if (v instanceof Boolean bo) {
				values.add(k, bo);
			} else if (v instanceof Double d) {
				values.add(k, IssueDetailService.formatHours(d, minutes));
			} else {
				values.add(k, String.valueOf(v));
			}
		});
		JsonArrayBuilder fields = Json.createArrayBuilder();
		f.customFields().forEach(cf -> {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", cf.id()).add("name", cf.name()).add("format", nz(cf.format()))
					.add("multiple", cf.multiple()).add("required", cf.required()).add("fullWidth", cf.fullWidth())
					.add("options", options(cf.options()));
			nullable(o, "description", cf.description());
			if (cf.value() instanceof List<?> l) {
				JsonArrayBuilder a = Json.createArrayBuilder();
				l.forEach(x -> {
					if (x != null && !String.valueOf(x).isEmpty()) {
						a.add(String.valueOf(x));
					}
				});
				o.add("value", a);
			} else {
				nullable(o, "value", cf.value() == null ? null : String.valueOf(cf.value()));
			}
			fields.add(o);
		});
		JsonObjectBuilder b = Json.createObjectBuilder()
				.add("projectId", f.projectId())
				.add("lockVersion", f.lockVersion())
				.add("values", values)
				.add("safe", strings(new ArrayList<>(f.safe())))
				.add("required", strings(new ArrayList<>(f.required())))
				.add("trackers", options(f.trackers()))
				.add("statuses", options(f.statuses()))
				.add("priorities", options(f.priorities()))
				.add("assignees", options(f.assignees()))
				.add("categories", options(f.categories()))
				.add("versions", options(f.versions()))
				.add("customFields", fields)
				.add("notes", f.notes())
				.add("privateNotes", f.privateNotes())
				.add("watchers", options(f.watchers())).add("projects", options(f.projects()));
		if (f.issueId() == null) {
			b.addNull("issueId");
		} else {
			b.add("issueId", f.issueId());
		}
		return b;
	}

	private static JsonArrayBuilder options(List<IssueEditService.Option> list) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		list.forEach(o -> a.add(Json.createObjectBuilder().add("id", o.id()).add("name", nz(o.name()))));
		return a;
	}

	// ---- one issue (T-105) ------------------------------------------------------------------

	/** {@code GET /api/issues/{id}}: 404 when it does not exist, 403 when the user may not see it. */
	private void detail(HttpServletRequest req, HttpServletResponse res, long id, AccessControl access, UserAccount user)
			throws IOException {
		IssueDetailService.IssueDetail d = new IssueDetailService(app().db(), app().settings()).detail(id, access, user);
		long pid = d.issue().projectId();
		boolean minutes = IssueDetailService.minutesFormat(app().settings());
		JsonObjectBuilder b = Json.createObjectBuilder()
				.add("issue", row(d.issue()))
				.add("lockVersion", d.lockVersion())
				.add("disabledCoreFields", strings(d.disabledCoreFields()))
				.add("showCategory", d.showCategory())
				.add("showFixedVersion", d.showFixedVersion())
				.add("leaf", d.leaf())
				.add("commentsInReverseOrder", d.commentsInReverseOrder())
				// what the user may do here (the server checks again on each change)
				.add("canEdit", access.allowedTo("edit_issues", pid) || access.allowedTo("add_issue_notes", pid)
						|| (access.allowedTo("edit_own_issues", pid) && Objects.equals(d.issue().authorId(), user.id())))
				.add("watching", app().db().queryOne(org.tamacat.dao.PreparedSql.of("select count(*) from watchers where watchable_type = ?"
						+ " and watchable_id = ? and user_id = ?", "Issue", id, user.id()), r -> r.getLong(1)).orElse(0L) > 0)
				.add("canAddWatchers", access.allowedTo("add_issue_watchers", pid))
				.add("canDeleteWatchers", access.allowedTo("delete_issue_watchers", pid))
				.add("canManageRelations", access.allowedTo("manage_issue_relations", pid))
				.add("canEditAttributes", access.allowedTo("edit_issues", pid)
						|| (access.allowedTo("edit_own_issues", pid) && Objects.equals(d.issue().authorId(), user.id())))
				.add("canSetNotesPrivate", access.allowedTo("set_notes_private", pid))
				.add("canLogTime", access.allowedTo("log_time", pid))
				.add("canViewTime", access.allowedTo("view_time_entries", pid));
		nullable(b, "description", d.description());
		// T-109: the texts as Redmine shows them (sanitized HTML), for this user
		TextFormatter formatter = new TextFormatter(app().db(), app().settings());
		FormatContext fctx = new FormatContext(access, user, pid, d.attachments().stream().map(a -> new FormatContext.AttachmentRef(a.id(),
				a.filename(), a.description(), a.createdOn())).toList(), req.getContextPath()).withLocale(org.tamacat.tickets.web.WebSession.locale(req));
		b.add("descriptionHtml", formatter.toHtml(d.description(), fctx));
		b.add("textFormatting", formatter.formatting());
		nullable(b, "estimatedHoursText", d.issue().estimatedHours() == null ? null
				: IssueDetailService.formatHours(d.issue().estimatedHours().doubleValue(), minutes));
		nullable(b, "totalEstimatedHoursText", d.totalEstimatedHours() == null ? null
				: IssueDetailService.formatHours(d.totalEstimatedHours().doubleValue(), minutes));
		JsonArrayBuilder cfs = Json.createArrayBuilder();
		d.customFields().forEach(f -> cfs.add(Json.createObjectBuilder().add("id", f.id()).add("name", f.name())
				.add("format", nz(f.format())).add("multiple", f.multiple()).add("fullWidth", f.fullWidth())
				.add("values", values(f.values()))));
		b.add("customFields", cfs);
		JsonArrayBuilder atts = Json.createArrayBuilder();
		d.attachments().forEach(a -> {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", a.id()).add("filename", a.filename()).add("filesize", a.filesize());
			nullable(o, "contentType", a.contentType());
			nullable(o, "description", a.description());
			ref(o, "author", a.authorId(), a.authorName());
			ApiSupport.addInstant(o, "createdOn", a.createdOn());
			o.add("thumbnail", org.tamacat.tickets.attachment.Thumbnails.thumbnailable(a.filename()));
			atts.add(o);
		});
		b.add("attachments", atts);
		b.add("thumbnails", ApiSupport.thumbnails(app().attachments().thumbnails()));
		JsonArrayBuilder children = Json.createArrayBuilder();
		d.children().forEach(c -> children.add(Json.createObjectBuilder().add("level", c.level()).add("issue", row(c.issue()))));
		b.add("children", children);
		JsonArrayBuilder relations = Json.createArrayBuilder();
		d.relations().forEach(r -> {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", r.id()).add("type", r.type()).add("issue", row(r.other()));
			if (r.delay() == null) {
				o.addNull("delay");
			} else {
				o.add("delay", r.delay());
			}
			relations.add(o);
		});
		b.add("relations", relations);
		// who may be added as a watcher: active users and groups of the project (Redmine's users_for_new_watcher)
		if (access.allowedTo("add_issue_watchers", pid)) {
			UserNames names = UserNames.of(app().db());
			JsonArrayBuilder cand = Json.createArrayBuilder();
			app().db().queryList(org.tamacat.dao.PreparedSql.of("select distinct u.id, u.type, u.firstname, u.lastname, u.login from members m"
					+ " join users u on u.id = m.user_id where m.project_id = ? and u.status = 1 and u.type in ('User', 'Group')"
					+ " and u.id not in (select w.user_id from watchers w where w.watchable_type = 'Issue' and w.watchable_id = ?)"
					+ " order by " + names.principalOrder("u"), pid, id),
					r -> Json.createObjectBuilder().add("id", r.getLong("id")).add("name", names.principal(r.getString("type"),
							r.getString("firstname"), r.getString("lastname"), r.getString("login")))
							.add("group", !"User".equals(r.getString("type"))))
					.forEach(cand::add);
			b.add("watcherCandidates", cand);
		}
		if (d.watchers() == null) {
			b.addNull("watchers");
		} else {
			JsonArrayBuilder w = Json.createArrayBuilder();
			d.watchers().forEach(x -> w.add(Json.createObjectBuilder().add("id", x.id()).add("name", nz(x.name())).add("group", x.group())));
			b.add("watchers", w);
		}
		// reactions (T-501): only when reactions_enabled
		org.tamacat.tickets.reaction.ReactionService reactions = ReactionsApi.service(app());
		boolean reactionsOn = reactions.enabled();
		java.util.Map<Long, org.tamacat.tickets.reaction.ReactionService.Detail> journalReactions = !reactionsOn ? java.util.Map.of()
				: reactions.details(access, user, org.tamacat.tickets.reaction.ReactionService.JOURNAL,
						d.journals().stream().map(IssueDetailService.JournalView::id).toList());
		boolean reactionEditable = reactionsOn && reactions.editable(access, user, org.tamacat.tickets.reaction.ReactionService.ISSUE, id);
		if (reactionsOn) {
			b.add("reaction", ReactionsApi.json(reactions.detail(access, user, org.tamacat.tickets.reaction.ReactionService.ISSUE, id),
					reactionEditable));
		}
		JsonArrayBuilder journals = Json.createArrayBuilder();
		for (IssueDetailService.JournalView j : d.journals()) {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", j.id()).add("indice", j.indice()).add("privateNotes", j.privateNotes());
			if (reactionsOn) {
				// the journals listed are visible to the user: editable as the issue (its project active)
				o.add("reaction", ReactionsApi.json(journalReactions.getOrDefault(j.id(),
						org.tamacat.tickets.reaction.ReactionService.Detail.EMPTY), reactionEditable));
			}
			o.add("editable", j.userId() != null && org.tamacat.tickets.issue.edit.JournalService.editableBy(access, user, pid, j.userId()));
			ref(o, "user", j.userId(), j.userName());
			ref(o, "updatedBy", j.updatedById(), j.updatedByName());
			nullable(o, "notes", j.notes());
			o.add("notesHtml", formatter.toHtml(j.notes(), fctx));
			ApiSupport.addInstant(o, "createdOn", j.createdOn());
			ApiSupport.addInstant(o, "updatedOn", j.updatedOn());
			JsonArrayBuilder details = Json.createArrayBuilder();
			j.details().forEach(x -> {
				JsonObjectBuilder dd = Json.createObjectBuilder().add("id", x.id()).add("property", x.property())
						.add("propKey", x.propKey()).add("mode", x.mode());
				nullable(dd, "labelKey", x.labelKey());
				nullable(dd, "label", x.label());
				value(dd, "old", x.oldValue());
				value(dd, "new", x.newValue());
				details.add(dd);
			});
			o.add("details", details);
			journals.add(o);
		}
		b.add("journals", journals);
		// T-607: the associated revisions (issue.changesets.visible; the newest first when comments are in reverse order)
		List<org.tamacat.tickets.repository.RepositoryService.IssueChangeset> changesets = new org.tamacat.tickets.repository.RepositoryService(
				app().db()).issueChangesets(d.issue().id(), access);
		if (d.commentsInReverseOrder()) {
			changesets = new java.util.ArrayList<>(changesets);
			java.util.Collections.reverse(changesets);
		}
		JsonArrayBuilder cs = Json.createArrayBuilder();
		for (org.tamacat.tickets.repository.RepositoryService.IssueChangeset c : changesets) {
			cs.add(RepositoryApi.changesetJson(c.repository(), c.changeset())
					.add("repository", RepositoryApi.repoJson(c.repository()))
					.add("project", Json.createObjectBuilder().add("id", c.projectId()).add("identifier", c.projectIdentifier()).add("name", c.projectName()))
					.add("diff", c.hasChanges() && c.browse())
					.add("html", RepositoryApi.comments(app(), req, access, user, c.projectId(), c.changeset().comments())));
		}
		b.add("changesets", cs);
		ApiSupport.ok(res, b.build());
	}

	private static void nullable(JsonObjectBuilder b, String key, String value) {
		if (value == null) {
			b.addNull(key);
		} else {
			b.add(key, value);
		}
	}

	private static JsonObjectBuilder valueJson(CustomFieldValues.Value v) {
		JsonObjectBuilder o = Json.createObjectBuilder().add("type", v.type()).add("text", nz(v.text()));
		if (v.id() != null) {
			o.add("id", v.id());
		}
		return o;
	}

	private static void value(JsonObjectBuilder b, String key, CustomFieldValues.Value v) {
		if (v == null) {
			b.addNull(key);
		} else {
			b.add(key, valueJson(v));
		}
	}

	private static JsonArrayBuilder values(List<CustomFieldValues.Value> list) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		list.forEach(v -> a.add(valueJson(v)));
		return a;
	}

	// ---- options for the filter form --------------------------------------------------------

	private void options(HttpServletResponse res, Project project, AccessControl access) throws IOException {
		MasterRepository m = new MasterRepository(app().db());
		JsonArrayBuilder statuses = Json.createArrayBuilder();
		m.statuses().forEach(s -> statuses.add(Json.createObjectBuilder().add("id", s.id()).add("name", s.name()).add("closed", s.isClosed())));
		JsonArrayBuilder trackers = Json.createArrayBuilder();
		(project == null ? m.trackers() : m.trackers(project.id())).forEach(t -> trackers.add(idName(t.id(), t.name())));
		JsonArrayBuilder priorities = Json.createArrayBuilder();
		// positionName (Redmine's lowest, low2, default, high2, highest...): the colors of the list's rows
		m.priorities().forEach(p -> priorities.add(idName(p.id(), p.name()).add("positionName", nz(p.positionName()))));
		JsonArrayBuilder versions = Json.createArrayBuilder();
		JsonArrayBuilder categories = Json.createArrayBuilder();
		if (project != null) {
			m.sharedVersions(project.id()).forEach(v -> versions.add(idName(v.id(), v.name())));
			m.categories(project.id()).forEach(c -> categories.add(idName(c.id(), c.name())));
		}
		// assignees: active members (users and groups) of the project, or of the projects the user can see issues of
		PreparedSql members = project != null
				? PreparedSql.of("select distinct u.id, u.type, u.firstname, u.lastname, u.login from members m join users u on u.id = m.user_id"
						+ " where m.project_id = ? and u.status = 1 and u.type in ('User', 'Group')", project.id())
				: access.projectCondition("view_issues").toSql("select distinct u.id, u.type, u.firstname, u.lastname, u.login"
						+ " from members m join users u on u.id = m.user_id join projects on projects.id = m.project_id"
						+ " where u.status = 1 and u.type in ('User', 'Group') and");
		UserNames names = UserNames.of(app().db());
		JsonArrayBuilder assignees = Json.createArrayBuilder();
		app().db().queryList(members, r -> {
			boolean group = !"User".equals(r.getString("type"));
			return new Object[] { r.getLong("id"), names.principal(r.getString("type"), r.getString("firstname"),
					r.getString("lastname"), r.getString("login")), group };
		}).stream().sorted(UserNames.byName((Object[] a) -> (Boolean) a[2], a -> (String) a[1]))
				.forEach(a -> assignees.add(Json.createObjectBuilder().add("id", (Long) a[0]).add("name", (String) a[1]).add("group", (Boolean) a[2])));
		// T-205: custom field filters, groups, roles, projects (relations "in project"), grouping and totals
		JsonArrayBuilder cfs = Json.createArrayBuilder();
		new IssueQueryService(app().db(), app().settings()).filterableCustomFields(project == null ? null : project.id(), access)
				.forEach((cf, type) -> {
					JsonObjectBuilder o = Json.createObjectBuilder().add("id", "cf_" + cf.id()).add("name", cf.name()).add("type", type)
							.add("format", cf.fieldFormat());
					JsonArrayBuilder values = Json.createArrayBuilder();
					switch (cf.fieldFormat()) {
						case "list" -> cf.possibleValues().forEach(v -> values.add(Json.createObjectBuilder().add("id", v).add("name", v)));
						case "bool" -> {
							values.add(Json.createObjectBuilder().add("id", "1").add("name", "yes"));
							values.add(Json.createObjectBuilder().add("id", "0").add("name", "no"));
						}
						default -> {
						}
					}
					cfs.add(o.add("values", values));
				});
		JsonArrayBuilder groups = Json.createArrayBuilder();
		app().db().queryList(PreparedSql.of("select id, lastname from users where type = 'Group' order by lastname, id"),
				r -> idName(r.getLong(1), nz(r.getString(2)))).forEach(groups::add);
		JsonArrayBuilder roles = Json.createArrayBuilder();
		app().db().queryList(PreparedSql.of("select id, name from roles where builtin = 0 order by position, id"),
				r -> idName(r.getLong(1), nz(r.getString(2)))).forEach(roles::add);
		JsonArrayBuilder projects = Json.createArrayBuilder();
		new org.tamacat.tickets.project.ProjectRepository(app().db()).visible(access, true)
				.forEach(p -> projects.add(idName(p.id(), p.name())));
		boolean publish = access.admin() || project != null && access.allowedTo("manage_public_queries", project.id());
		ApiSupport.ok(res, Json.createObjectBuilder().add("statuses", statuses).add("trackers", trackers).add("priorities", priorities)
				.add("versions", versions).add("categories", categories).add("assignees", assignees).add("customFields", cfs)
				.add("groups", groups).add("roles", roles).add("projects", projects)
				.add("groupable", strings(List.of("project", "tracker", "status", "priority", "author", "assigned_to", "category",
						"fixed_version", "start_date", "due_date", "done_ratio", "is_private", "updated_on", "created_on", "closed_on")))
				.add("canPublish", publish).build());
	}

	// ---- JSON --------------------------------------------------------------------------------

	private static JsonObjectBuilder idName(long id, String name) {
		return Json.createObjectBuilder().add("id", id).add("name", name);
	}

	private static JsonObjectBuilder row(IssueQueryService.Row r) {
		JsonObjectBuilder b = Json.createObjectBuilder()
				.add("id", r.id())
				.add("project", Json.createObjectBuilder().add("id", r.projectId()).add("name", r.projectName()).add("identifier",
						r.projectIdentifier()))
				.add("tracker", idName(r.trackerId(), nz(r.trackerName())))
				.add("status", idName(r.statusId(), nz(r.statusName())).add("closed", r.statusClosed()))
				.add("priority", idName(r.priorityId(), nz(r.priorityName())))
				.add("subject", nz(r.subject()))
				.add("isPrivate", r.isPrivate());
		ref(b, "assignedTo", r.assignedToId(), r.assignedToName());
		ref(b, "author", r.authorId(), r.authorName());
		ref(b, "fixedVersion", r.fixedVersionId(), r.fixedVersionName());
		ref(b, "category", r.categoryId(), r.categoryName());
		date(b, "startDate", r.startDate());
		date(b, "dueDate", r.dueDate());
		if (r.doneRatio() == null) {
			b.addNull("doneRatio");
		} else {
			b.add("doneRatio", r.doneRatio());
		}
		if (r.estimatedHours() == null) {
			b.addNull("estimatedHours");
		} else {
			b.add("estimatedHours", r.estimatedHours().stripTrailingZeros().max(BigDecimal.ZERO));
		}
		if (r.parentId() == null) {
			b.addNull("parentId");
		} else {
			b.add("parentId", r.parentId());
		}
		ApiSupport.addInstant(b, "createdOn", r.createdOn());
		ApiSupport.addInstant(b, "updatedOn", r.updatedOn());
		ApiSupport.addInstant(b, "closedOn", r.closedOn());
		return b;
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}

	private static void ref(JsonObjectBuilder b, String key, Long id, String name) {
		if (id == null) {
			b.addNull(key);
		} else {
			b.add(key, idName(id, nz(name)));
		}
	}

	private static void date(JsonObjectBuilder b, String key, LocalDate d) {
		if (d == null) {
			b.addNull(key);
		} else {
			b.add(key, d.toString());
		}
	}

	private static JsonArrayBuilder filtersJson(List<Filter> filters) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		filters.forEach(f -> a.add(Json.createObjectBuilder().add("field", f.field()).add("operator", f.operator()).add("values",
				strings(f.values()))));
		return a;
	}

	private static JsonArrayBuilder sortJson(List<Sort> sort) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		sort.forEach(s -> a.add(Json.createObjectBuilder().add("column", s.column()).add("desc", s.desc())));
		return a;
	}

	private static JsonArrayBuilder strings(List<String> list) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		list.forEach(a::add);
		return a;
	}

	private static JsonArrayBuilder ints(List<Integer> list) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		list.forEach(a::add);
		return a;
	}
}
