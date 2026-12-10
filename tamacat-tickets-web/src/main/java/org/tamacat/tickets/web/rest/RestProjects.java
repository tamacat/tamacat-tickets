/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;

import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectRepository;

/**
 * {@code GET /projects.json} and {@code /projects/:id.json} ({@code ProjectsController},
 * {@code projects/index.api.rsb} / {@code show.api.rsb}, {@code render_api_includes}).
 */
final class RestProjects {

	private RestProjects() {
	}

	private static final String COLUMNS = "projects.id, projects.name, projects.description, projects.homepage, projects.is_public,"
			+ " projects.parent_id, projects.created_on, projects.updated_on, projects.identifier, projects.status, projects.lft,"
			+ " projects.rgt, projects.inherit_members";

	/**
	 * {@code ProjectQuery}: the visible projects, active ones unless the {@code status} parameter
	 * says otherwise ("1|5", "!9", "*"), in tree order.
	 */
	static void index(Rest r) throws IOException {
		SqlFragment where = r.access.projectCondition("view_project");
		String status = r.param("status");
		if (status == null || status.isEmpty()) {
			where = where.and(SqlFragment.of("projects.status = ?", 1));
		} else if (!status.equals("*")) {
			boolean not = status.startsWith("!");
			List<Long> values = Arrays.stream((not ? status.substring(1) : status).split("\\|")).map(String::strip)
					.filter(s -> s.matches("\\d{1,9}")).map(Long::valueOf).toList();
			SqlFragment in = values.isEmpty() ? SqlFragment.of("1=0") : SqlFragment.in("projects.status", values);
			where = where.and(not ? SqlFragment.of("not (" + in.sql() + ")", in.args().toArray()) : in);
		}
		long[] ol = r.offsetAndLimit();
		long total = r.db().queryOne(where.toSql("select count(*) from projects where"), x -> x.getLong(1)).orElse(0L);
		List<Project> projects = r.db().queryList(where.toSql("select " + COLUMNS + " from projects where")
				.append("order by projects.lft limit ? offset ?", ol[1], ol[0]), RestProjects::map);
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (Project p : projects) {
			a.add(project(r, p, false));
		}
		JsonObjectBuilder root = Json.createObjectBuilder().add("projects", a);
		r.meta(root, total, ol[0], ol[1]);
		r.ok(root.build());
	}

	static void show(Rest r, String key) throws IOException {
		Project p = r.project(key, "view_project");
		r.ok(Json.createObjectBuilder().add("project", project(r, p, true)).build());
	}

	private static Project map(org.tamacat.sql.Row x) throws java.sql.SQLException {
		return new Project(x.getLong("id"), x.getString("name"), x.getString("description"), x.getString("homepage"),
				x.getBoolean("is_public"), x.getNullableLong("parent_id"), x.getInstant("created_on"), x.getInstant("updated_on"),
				x.getString("identifier"), x.getInt("status"), x.getInt("lft"), x.getInt("rgt"), x.getBoolean("inherit_members"));
	}

	private static JsonObjectBuilder project(Rest r, Project p, boolean show) {
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", p.id()).add("name", p.name()).add("identifier", p.identifier());
		Rest.text(o, "description", p.description());
		Rest.text(o, "homepage", p.homepage());
		if (p.parentId() != null && r.access.allowedTo("view_project", p.parentId())) {
			new ProjectRepository(r.db()).findById(p.parentId()).ifPresent(parent -> o.add("parent", Rest.idName(parent.id(), parent.name())));
		}
		o.add("status", p.status()).add("is_public", p.isPublic()).add("inherit_members", p.inheritMembers());
		if (show) {
			record D(Long version, Long assignee) {
			}
			D d = r.db().queryOne(PreparedSql.of("select default_version_id, default_assigned_to_id from projects where id = ?", p.id()),
					x -> new D(x.getNullableLong(1), x.getNullableLong(2))).orElseThrow();
			if (d.version() != null) {
				r.db().queryOne(PreparedSql.of("select id, name from versions where id = ?", d.version()),
						x -> Rest.idName(x.getLong(1), x.getString(2))).ifPresent(v -> o.add("default_version", v));
			}
			r.principal(o, "default_assignee", d.assignee());
		}
		MasterRepository masters = new MasterRepository(r.db());
		List<CustomField> fields = masters.customFields("ProjectCustomField");
		r.customFields(o, "Project", p.id(), fields, cf -> masters.visibleBy(cf, p.id(), r.access));
		includes(r, p, o, masters);
		Rest.time(o, "created_on", p.createdOn());
		Rest.time(o, "updated_on", p.updatedOn());
		return o;
	}

	/** {@code render_api_includes}. */
	private static void includes(Rest r, Project p, JsonObjectBuilder o, MasterRepository masters) {
		boolean viewIssues = r.access.allowedTo("view_issues", p.id());
		if (r.include("trackers") && viewIssues) {
			// rolled_up_trackers(false).visible
			SqlFragment visible = r.access.trackerVisibleCondition("trackers.id");
			List<Object> args = new ArrayList<>(List.of(p.id(), 9, "issue_tracking"));
			args.addAll(visible.args());
			JsonArrayBuilder a = Json.createArrayBuilder();
			r.db().queryList(PreparedSql.of("select distinct trackers.id, trackers.name, trackers.position from trackers"
					+ " join projects_trackers pt on pt.tracker_id = trackers.id join projects on projects.id = pt.project_id"
					+ " join enabled_modules em on em.project_id = projects.id where projects.id = ? and projects.status <> ?"
					+ " and em.name = ? and " + visible.sql() + " order by trackers.position, trackers.id", args.toArray()),
					x -> a.add(Rest.idName(x.getLong(1), x.getString(2))));
			o.add("trackers", a);
		}
		if (r.include("issue_categories") && viewIssues) {
			JsonArrayBuilder a = Json.createArrayBuilder();
			r.db().queryList(PreparedSql.of("select id, name from issue_categories where project_id = ? order by name, id", p.id()),
					x -> a.add(Rest.idName(x.getLong(1), x.getString(2))));
			o.add("issue_categories", a);
		}
		if (r.include("time_entry_activities") && r.access.allowedTo("view_time_entries", p.id())) {
			JsonArrayBuilder a = Json.createArrayBuilder();
			activities(r, p.id()).forEach(x -> a.add(Rest.idName(x.id(), x.name())));
			o.add("time_entry_activities", a);
		}
		if (r.include("enabled_modules")) {
			JsonArrayBuilder a = Json.createArrayBuilder();
			r.db().queryList(PreparedSql.of("select id, name from enabled_modules where project_id = ? order by id", p.id()),
					x -> a.add(Rest.idName(x.getLong(1), x.getString(2))));
			o.add("enabled_modules", a);
		}
		if (r.include("issue_custom_fields") && viewIssues) {
			JsonArrayBuilder a = Json.createArrayBuilder();
			masters.issueCustomFields(p.id()).forEach(cf -> a.add(Rest.idName(cf.id(), cf.name())));
			o.add("issue_custom_fields", a);
		}
	}

	record Activity(long id, String name) {
	}

	/** {@code Project#activities}: the shared active ones not overridden, and the project's own active ones. */
	static List<Activity> activities(Rest r, long projectId) {
		return r.db().queryList(PreparedSql.of("select id, name from enumerations where type = ? and (project_id is null or project_id = ?)"
				+ " and id not in (select coalesce(o.parent_id, 0) from enumerations o where o.type = ? and o.project_id = ?)"
				+ " and active = ? order by position, id", "TimeEntryActivity", projectId, "TimeEntryActivity", projectId, true),
				x -> new Activity(x.getLong(1), x.getString(2)));
	}
}
