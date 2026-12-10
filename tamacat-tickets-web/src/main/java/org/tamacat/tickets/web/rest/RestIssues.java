/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;

import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.issue.IssueDetailService;
import org.tamacat.tickets.issue.query.IssueQuery;
import org.tamacat.tickets.issue.query.IssueQuery.Filter;
import org.tamacat.tickets.issue.query.IssueQuery.Sort;
import org.tamacat.tickets.issue.query.IssueQueryService;
import org.tamacat.tickets.issue.query.IssueQueryService.Row;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.issue.query.QueryEditService;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.web.api.IssuesApi;

/**
 * {@code GET /issues.json}, {@code /projects/:id/issues.json} and {@code /issues/:id.json}
 * ({@code IssuesController#index} / {@code #show}, {@code issues/index.api.rsb} /
 * {@code show.api.rsb}).
 */
final class RestIssues {

	private RestIssues() {
	}

	/** An id in a path ({@code find}: not a number is not found). */
	static long id(String s) {
		if (s == null || !s.matches("\\d{1,18}")) {
			throw RestStatus.notFound();
		}
		return Long.parseLong(s);
	}

	// ---- index -----------------------------------------------------------------------------

	static void index(Rest r, String projectKey) throws IOException {
		String key = projectKey != null ? projectKey : blankToNull(r.param("project_id"));
		Project project = null;
		if (key != null) {
			project = r.project(key, "view_issues");
		} else if (!r.access.allowedToGlobally("view_issues")) {
			throw RestStatus.forbidden();
		}
		Long projectId = project == null ? null : project.id();
		List<Filter> filters;
		List<Sort> sort = IssuesApi.parseSort(r.param("sort"));
		String queryId = r.param("query_id");
		if (queryId != null && !queryId.isBlank()) {
			var saved = new org.tamacat.tickets.issue.query.SavedQueryRepository(r.db(), r.app.settings());
			var q = saved.visible(r.access, r.user, projectId).stream().filter(x -> String.valueOf(x.id()).equals(queryId.strip()))
					.findFirst().orElseThrow(RestStatus::notFound);
			filters = q.filters();
			if (sort.isEmpty()) {
				sort = q.sort();
			}
		} else {
			filters = IssuesApi.hasFilterParams(r.req) ? IssuesApi.parseFilters(r.req) : IssueQuery.DEFAULT_FILTERS;
			if (project != null && projectKey == null) {
				filters = filters.stream().filter(f -> !f.field().equals("project_id")).toList(); // the project of the request
			}
		}
		Set<String> available = new QueryEditService(r.db(), r.app.settings()).availableFilters(projectId, r.access, r.user);
		filters = filters.stream().filter(f -> available.contains(f.field())).toList();
		IssueQueryService service = new IssueQueryService(r.db(), r.app.settings());
		Map<String, String> invalid = service.validate(filters, projectId, r.access);
		if (!invalid.isEmpty()) {
			JsonArrayBuilder errors = Json.createArrayBuilder();
			invalid.keySet().forEach(f -> errors.add(f + " is invalid"));
			r.write(422, Json.createObjectBuilder().add("errors", errors).build());
			return;
		}
		long[] ol = r.offsetAndLimit();
		QueryContext ctx = QueryContext.of(r.db(), r.app.settings(), r.user, r.app.clock().getZone(), r.app.clock());
		IssueQueryService.Result result = service.run(new IssueQuery(projectId, filters, sort, 1, (int) ol[1]), r.access, ctx, ol[0],
				(int) ol[1]);
		Context c = new Context(r);
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (Row row : result.issues()) {
			JsonObjectBuilder o = issue(c, row, null);
			if (r.include("attachments")) {
				o.add("attachments", r.attachmentArray(r.attachments("Issue", row.id())));
			}
			if (r.include("relations")) {
				o.add("relations", relations(c, row.id()));
			}
			a.add(o);
		}
		JsonObjectBuilder root = Json.createObjectBuilder().add("issues", a);
		r.meta(root, result.total(), ol[0], ol[1]);
		r.ok(root.build());
	}

	private static String blankToNull(String s) {
		return s == null || s.isBlank() ? null : s;
	}

	// ---- show ------------------------------------------------------------------------------

	static void show(Rest r, String idParam) throws IOException {
		show(r, idParam, 200, null);
	}

	/**
	 * {@code show.api.rsb} with a status: 201 after {@code create}. {@code spentProject}: the
	 * project ({@code @project}) where {@code view_time_entries} shows the spent hours, null for
	 * the issue's, 0 for none.
	 */
	static void show(Rest r, String idParam, int status, Long spentProject) throws IOException {
		long id = id(idParam);
		IssueDetailService details = new IssueDetailService(r.db(), r.app.settings());
		Row row = details.visibleIssue(id, r.access); // 404 / 403
		if (!r.access.allowedTo("view_issues", row.projectId())) {
			throw RestStatus.forbidden();
		}
		Context c = new Context(r);
		c.spentProject = spentProject;
		boolean reverse = details.commentsInReverseOrder(r.user);
		String description = r.db().queryOne(PreparedSql.of("select description from issues where id = ?", id), x -> x.getString(1))
				.orElse(null);
		JsonObjectBuilder o = issue(c, row, Optional.ofNullable(description));
		if (r.include("children")) {
			Nested n = c.nested(id);
			if (n.rgt() - n.lft() > 1) {
				o.add("children", children(c, id));
			}
		}
		if (r.include("attachments")) {
			o.add("attachments", r.attachmentArray(r.attachments("Issue", id)));
		}
		if (r.include("relations")) {
			JsonArrayBuilder rel = relations(c, id);
			jakarta.json.JsonArray built = rel.build();
			if (!built.isEmpty()) { // @relations.present?
				o.add("relations", built);
			}
		}
		if (r.include("changesets")) {
			o.add("changesets", changesets(r, id, reverse));
		}
		if (r.include("journals")) {
			o.add("journals", journals(c, row, reverse));
		}
		if (r.include("watchers") && r.access.allowedTo("view_issue_watchers", row.projectId())) {
			JsonArrayBuilder w = Json.createArrayBuilder();
			r.db().queryList(PreparedSql.of("select user_id from watchers where watchable_type = ? and watchable_id = ? order by id", "Issue",
					id), x -> x.getLong(1)).forEach(uid -> {
						String name = r.name(uid);
						if (name != null) {
							w.add(Rest.idName(uid, name));
						}
					});
			o.add("watchers", w);
		}
		if (r.include("allowed_statuses")) {
			JsonArrayBuilder s = Json.createArrayBuilder();
			r.app.issueEdit().allowedStatuses(id, r.user).forEach(st -> s.add(Json.createObjectBuilder().add("id", st.id())
					.add("name", st.name()).add("is_closed", st.isClosed())));
			o.add("allowed_statuses", s);
		}
		r.write(status, Json.createObjectBuilder().add("issue", o).build());
	}

	// ---- the issue -------------------------------------------------------------------------

	private record Nested(long rootId, int lft, int rgt) {
	}

	/** What the issues of one answer share: the custom fields, the permissions by project. */
	private static final class Context {
		final Rest r;
		final MasterRepository masters;
		final Map<Long, Boolean> viewTime = new HashMap<>();
		final Map<String, List<CustomField>> fields = new HashMap<>();
		final Map<Long, Boolean> cfVisible = new HashMap<>();

		Context(Rest r) {
			this.r = r;
			this.masters = new MasterRepository(r.db());
		}

		/** {@code @project} of the view when it is not the issue's (null: the issue's, 0: none). */
		Long spentProject;

		boolean viewTimeEntries(long projectId) {
			if (spentProject != null) {
				return spentProject != 0 && r.access.allowedTo("view_time_entries", spentProject);
			}
			return viewTime.computeIfAbsent(projectId, p -> r.access.allowedTo("view_time_entries", p));
		}

		List<CustomField> available(long projectId, long trackerId) {
			return fields.computeIfAbsent(projectId + ":" + trackerId, k -> masters.availableCustomFields(projectId, trackerId));
		}

		boolean visible(CustomField cf, long projectId) {
			return cfVisible.computeIfAbsent(cf.id() * 1_000_003L + projectId, k -> masters.visibleBy(cf, projectId, r.access));
		}

		Nested nested(long id) {
			return r.db().queryOne(PreparedSql.of("select root_id, lft, rgt from issues where id = ?", id), x -> new Nested(
					x.getNullableLong("root_id") == null ? id : x.getLong("root_id"), x.getNullableInt("lft") == null ? 1 : x.getInt("lft"),
					x.getNullableInt("rgt") == null ? 2 : x.getInt("rgt"))).orElseThrow(RestStatus::notFound);
		}
	}

	/** The attributes of {@code index.api.rsb} / {@code show.api.rsb} up to {@code closed_on}. */
	private static JsonObjectBuilder issue(Context c, Row i, Optional<String> description) {
		Rest r = c.r;
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", i.id());
		o.add("project", Rest.idName(i.projectId(), i.projectName()));
		if (i.trackerName() != null) {
			o.add("tracker", Rest.idName(i.trackerId(), i.trackerName()));
		}
		o.add("status", Rest.idName(i.statusId(), i.statusName()).add("is_closed", i.statusClosed()));
		if (i.priorityName() != null) {
			o.add("priority", Rest.idName(i.priorityId(), i.priorityName()));
		}
		r.principal(o, "author", i.authorId());
		r.principal(o, "assigned_to", i.assignedToId());
		if (i.categoryId() != null && i.categoryName() != null) {
			o.add("category", Rest.idName(i.categoryId(), i.categoryName()));
		}
		if (i.fixedVersionId() != null && i.fixedVersionName() != null) {
			o.add("fixed_version", Rest.idName(i.fixedVersionId(), i.fixedVersionName()));
		}
		if (i.parentId() != null) {
			o.add("parent", Json.createObjectBuilder().add("id", i.parentId()));
		}
		o.add("subject", i.subject());
		Rest.text(o, "description", description != null ? description.orElse(null)
				: r.db().queryOne(PreparedSql.of("select description from issues where id = ?", i.id()), x -> x.getString(1)).orElse(null));
		Rest.date(o, "start_date", i.startDate());
		Rest.date(o, "due_date", i.dueDate());
		Rest.integer(o, "done_ratio", i.doneRatio());
		o.add("is_private", i.isPrivate());
		Double estimated = i.estimatedHours() == null ? null : i.estimatedHours().doubleValue();
		Rest.decimal(o, "estimated_hours", estimated);
		Nested n = c.nested(i.id());
		boolean leaf = n.rgt() - n.lft() == 1;
		Rest.decimal(o, "total_estimated_hours", leaf ? estimated : Double.valueOf(totalEstimated(r, n)));
		if (c.viewTimeEntries(i.projectId())) {
			o.add("spent_hours", Rest.rubyFloat(spent(r, i.id())));
			o.add("total_spent_hours", Rest.rubyFloat(totalSpent(r, n)));
		}
		List<CustomField> fields = c.available(i.projectId(), i.trackerId());
		r.customFields(o, "Issue", i.id(), fields, cf -> c.visible(cf, i.projectId()));
		Rest.time(o, "created_on", i.createdOn());
		Rest.time(o, "updated_on", i.updatedOn());
		Rest.time(o, "closed_on", i.closedOn());
		return o;
	}

	/** {@code self_and_descendants.visible.sum(:estimated_hours)} (0.0 when none). */
	private static double totalEstimated(Rest r, Nested n) {
		SqlFragment visible = r.access.issueVisibleCondition();
		List<Object> args = new ArrayList<>(visible.args());
		args.addAll(List.of(n.rootId(), n.lft(), n.rgt()));
		String sum = r.db().queryOne(PreparedSql.of("select sum(issues.estimated_hours) from issues join projects on projects.id = issues.project_id"
				+ " where " + visible.sql() + " and issues.root_id = ? and issues.lft >= ? and issues.rgt <= ?", args.toArray()),
				x -> x.getString(1)).orElse(null);
		return sum == null ? 0.0 : Double.parseDouble(sum);
	}

	/** {@code load_visible_spent_hours}: the visible time entries of the issue (0.0 when none). */
	private static double spent(Rest r, long issueId) {
		SqlFragment visible = r.access.timeEntryVisibleCondition();
		List<Object> args = new ArrayList<>(visible.args());
		args.add(issueId);
		String sum = r.db().queryOne(PreparedSql.of("select sum(time_entries.hours) from time_entries join projects"
				+ " on projects.id = time_entries.project_id where " + visible.sql() + " and time_entries.issue_id = ?", args.toArray()),
				x -> x.getString(1)).orElse(null);
		return sum == null ? 0.0 : Double.parseDouble(sum);
	}

	/** {@code load_visible_total_spent_hours}: the visible time entries of the issue and its descendants. */
	private static double totalSpent(Rest r, Nested n) {
		SqlFragment visible = r.access.timeEntryVisibleCondition();
		List<Object> args = new ArrayList<>(visible.args());
		args.addAll(List.of(n.rootId(), n.lft(), n.rgt()));
		String sum = r.db().queryOne(PreparedSql.of("select sum(time_entries.hours) from time_entries join projects"
				+ " on projects.id = time_entries.project_id join issues on issues.id = time_entries.issue_id where " + visible.sql()
				+ " and issues.root_id = ? and issues.lft >= ? and issues.rgt <= ?", args.toArray()), x -> x.getString(1)).orElse(null);
		return sum == null ? 0.0 : Double.parseDouble(sum);
	}

	/** {@code render_api_issue_children}: the visible children (by lft), each with its own. */
	private static JsonArrayBuilder children(Context c, long parentId) {
		Rest r = c.r;
		SqlFragment visible = r.access.issueVisibleCondition();
		List<Object> args = new ArrayList<>(visible.args());
		args.add(parentId);
		record Child(long id, long trackerId, String trackerName, String subject, int lft, int rgt) {
		}
		List<Child> list = r.db().queryList(PreparedSql.of("select issues.id, issues.tracker_id, trackers.name, issues.subject, issues.lft,"
				+ " issues.rgt from issues join projects on projects.id = issues.project_id left join trackers on trackers.id = issues.tracker_id"
				+ " where " + visible.sql() + " and issues.parent_id = ? order by issues.lft", args.toArray()), x -> new Child(x.getLong(1),
						x.getLong(2), x.getString(3), x.getString(4), x.getInt(5) == 0 ? 0 : x.getInt(5), x.getInt(6)));
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (Child ch : list) {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", ch.id());
			if (ch.trackerName() != null) {
				o.add("tracker", Rest.idName(ch.trackerId(), ch.trackerName()));
			}
			o.add("subject", ch.subject());
			if (ch.rgt() - ch.lft() > 1) {
				o.add("children", children(c, ch.id()));
			}
			a.add(o);
		}
		return a;
	}

	/** Relation types in Redmine's order ({@code IssueRelation#<=>}). */
	private static final List<String> RELATION_ORDER = List.of("relates", "duplicates", "duplicated", "blocks", "blocked", "precedes",
			"follows", "copied_to", "copied_from");

	/** The relations whose other issue is visible, sorted as {@code IssueRelation#<=>}. */
	private static JsonArrayBuilder relations(Context c, long issueId) {
		Rest r = c.r;
		record Rel(long id, long from, long to, String type, Integer delay) {
		}
		List<Rel> rels = new ArrayList<>(r.db().queryList(PreparedSql.of("select id, issue_from_id, issue_to_id, relation_type, delay"
				+ " from issue_relations where issue_from_id = ? or issue_to_id = ?", issueId, issueId), x -> new Rel(x.getLong(1),
						x.getLong(2), x.getLong(3), x.getString(4), x.getNullableInt("delay"))));
		rels.sort((a, b) -> {
			int x = Integer.compare(RELATION_ORDER.indexOf(a.type()), RELATION_ORDER.indexOf(b.type()));
			return x != 0 ? x : Long.compare(a.id(), b.id());
		});
		List<Long> others = rels.stream().map(x -> x.from() == issueId ? x.to() : x.from()).distinct().toList();
		Set<Long> visible = visibleIssues(r, others);
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (Rel x : rels) {
			if (!visible.contains(x.from() == issueId ? x.to() : x.from())) {
				continue;
			}
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", x.id()).add("issue_id", x.from()).add("issue_to_id", x.to())
					.add("relation_type", x.type());
			Rest.integer(o, "delay", x.delay());
			a.add(o);
		}
		return a;
	}

	/** {@code issue_relations/index.api.rsb}'s array: the relations of an issue whose other issue is visible. */
	static JsonArrayBuilder relations(Rest r, long issueId) {
		return relations(new Context(r), issueId);
	}

	static Set<Long> visibleIssues(Rest r, List<Long> ids) {
		if (ids.isEmpty()) {
			return Set.of();
		}
		SqlFragment where = r.access.issueVisibleCondition().and(SqlFragment.in("issues.id", ids));
		return Set.copyOf(r.db().queryList(where.toSql("select issues.id from issues join projects on projects.id = issues.project_id where"),
				x -> x.getLong(1)));
	}

	/** {@code @issue.changesets.visible} (view_changesets in the repository's project). */
	private static JsonArrayBuilder changesets(Rest r, long issueId, boolean reverse) {
		SqlFragment allowed = r.access.projectCondition("view_changesets");
		List<Object> args = new ArrayList<>(List.of(issueId));
		args.addAll(allowed.args());
		record C(String revision, Long userId, String comments, Instant committedOn) {
		}
		List<C> list = new ArrayList<>(r.db().queryList(PreparedSql.of("select c.revision, c.user_id, c.comments, c.committed_on"
				+ " from changesets c join changesets_issues ci on ci.changeset_id = c.id join repositories rp on rp.id = c.repository_id"
				+ " join projects on projects.id = rp.project_id where ci.issue_id = ? and " + allowed.sql()
				+ " order by c.committed_on, c.id", args.toArray()), x -> new C(x.getString(1), x.getNullableLong("user_id"),
						x.getString(3), x.getInstant("committed_on"))));
		if (reverse) {
			Collections.reverse(list);
		}
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (C ch : list) {
			JsonObjectBuilder o = Json.createObjectBuilder().add("revision", ch.revision());
			r.principal(o, "user", ch.userId());
			Rest.text(o, "comments", ch.comments());
			Rest.time(o, "committed_on", ch.committedOn());
			a.add(o);
		}
		return a;
	}

	/** {@code visible_journals_with_index} with their {@code visible_details}. */
	private static JsonArrayBuilder journals(Context c, Row issue, boolean reverse) {
		Rest r = c.r;
		record J(long id, Long userId, String notes, boolean privateNotes, Instant createdOn, Instant updatedOn, Long updatedById) {
		}
		record D(long journalId, String property, String propKey, String oldValue, String value) {
		}
		List<J> all = new ArrayList<>(r.db().queryList(PreparedSql.of("select id, user_id, notes, private_notes, created_on, updated_on,"
				+ " updated_by_id from journals where journalized_type = ? and journalized_id = ? order by created_on, id", "Issue",
				issue.id()), x -> new J(x.getLong("id"), x.getNullableLong("user_id"), x.getString("notes"), x.getBoolean("private_notes"),
						x.getInstant("created_on"), x.getInstant("updated_on"), x.getNullableLong("updated_by_id"))));
		boolean privateNotes = r.access.allowedTo("view_private_notes", issue.projectId());
		all.removeIf(j -> j.privateNotes() && !privateNotes && !Long.valueOf(r.user.id()).equals(j.userId()));
		Map<Long, List<D>> details = new HashMap<>();
		if (!all.isEmpty()) {
			r.db().queryList(SqlFragment.in("journal_id", all.stream().map(J::id).toList()).toSql(
					"select journal_id, property, prop_key, old_value, `value` from journal_details where").append("order by id"),
					x -> new D(x.getLong(1), x.getString(2), x.getString(3), x.getString(4), x.getString(5)))
					.forEach(d -> details.computeIfAbsent(d.journalId(), k -> new ArrayList<>()).add(d));
		}
		// relation details: the other issue must be visible; custom fields: the field must exist and be visible
		List<Long> relationIssues = new ArrayList<>();
		details.values().forEach(list -> list.stream().filter(d -> "relation".equals(d.property())).forEach(d -> {
			String v = d.value() != null ? d.value() : d.oldValue();
			if (v != null && v.matches("\\d{1,18}")) {
				relationIssues.add(Long.parseLong(v));
			}
		}));
		Set<Long> visibleRelated = visibleIssues(r, relationIssues.stream().distinct().toList());
		Map<Long, Optional<CustomField>> cfs = new HashMap<>();
		JsonArrayBuilder a = Json.createArrayBuilder();
		List<JsonObjectBuilder> out = new ArrayList<>();
		for (J j : all) {
			List<D> visible = new ArrayList<>();
			for (D d : details.getOrDefault(j.id(), List.of())) {
				if ("cf".equals(d.property())) {
					Optional<CustomField> cf = d.propKey() == null || !d.propKey().matches("\\d{1,18}") ? Optional.empty()
							: cfs.computeIfAbsent(Long.parseLong(d.propKey()), k -> customField(c, k));
					if (cf.isEmpty() || !c.visible(cf.get(), issue.projectId())) {
						continue;
					}
				} else if ("relation".equals(d.property())) {
					String v = d.value() != null ? d.value() : d.oldValue();
					if (v == null || !v.matches("\\d{1,18}") || !visibleRelated.contains(Long.parseLong(v))) {
						continue;
					}
				}
				visible.add(d);
			}
			if ((j.notes() == null || j.notes().isEmpty()) && visible.isEmpty()) {
				continue;
			}
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", j.id());
			r.principal(o, "user", j.userId());
			Rest.text(o, "notes", j.notes());
			Rest.time(o, "created_on", j.createdOn());
			Rest.time(o, "updated_on", j.updatedOn());
			r.principal(o, "updated_by", j.updatedById());
			o.add("private_notes", j.privateNotes());
			JsonArrayBuilder ds = Json.createArrayBuilder();
			for (D d : visible) {
				JsonObjectBuilder x = Json.createObjectBuilder().add("property", d.property());
				Rest.text(x, "name", d.propKey());
				Rest.text(x, "old_value", d.oldValue());
				Rest.text(x, "new_value", d.value());
				ds.add(x);
			}
			o.add("details", ds);
			out.add(o);
		}
		if (reverse) {
			Collections.reverse(out);
		}
		out.forEach(a::add);
		return a;
	}

	private static Optional<CustomField> customField(Context c, long id) {
		return c.r.db().queryOne(PreparedSql.of("select type from custom_fields where id = ?", id), x -> x.getString(1))
				.flatMap(type -> c.masters.customFields(type).stream().filter(f -> f.id() == id).findFirst());
	}
}
