/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;

import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.master.Masters.IssueStatus;
import org.tamacat.tickets.master.Masters.Tracker;

/**
 * Statuses, trackers, enumerations, custom fields and roles ({@code IssueStatusesController},
 * {@code TrackersController}, {@code EnumerationsController}, {@code CustomFieldsController},
 * {@code RolesController}: {@code index.api.rsb} / {@code show.api.rsb}).
 */
final class RestMasters {

	private RestMasters() {
	}

	/** {@code IssueStatus.sorted}. */
	static void statuses(Rest r) throws IOException {
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (IssueStatus s : new MasterRepository(r.db()).statuses()) {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", s.id()).add("name", s.name()).add("is_closed", s.isClosed());
			Rest.text(o, "description", s.description());
			a.add(o);
		}
		r.ok(Json.createObjectBuilder().add("issue_statuses", a).build());
	}

	/** {@code Tracker.sorted}: the default status and the enabled standard fields. */
	static void trackers(Rest r) throws IOException {
		MasterRepository masters = new MasterRepository(r.db());
		Map<Long, String> statusNames = new java.util.HashMap<>();
		masters.statuses().forEach(s -> statusNames.put(s.id(), s.name()));
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (Tracker t : masters.trackers()) {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", t.id()).add("name", t.name());
			if (t.defaultStatusId() != null && statusNames.containsKey(t.defaultStatusId())) {
				o.add("default_status", Rest.idName(t.defaultStatusId(), statusNames.get(t.defaultStatusId())));
			}
			Rest.text(o, "description", t.description());
			JsonArrayBuilder fields = Json.createArrayBuilder();
			t.coreFields().forEach(fields::add);
			o.add("enabled_standard_fields", fields);
			a.add(o);
		}
		r.ok(Json.createObjectBuilder().add("trackers", a).build());
	}

	private static final Map<String, String> ENUMERATIONS = Map.of("issue_priorities", "IssuePriority", "time_entry_activities",
			"TimeEntryActivity", "document_categories", "DocumentCategory");

	/** {@code @klass.shared.sorted}: the values for all projects, with their custom fields. */
	static void enumerations(Rest r, String type) throws IOException {
		String klass = ENUMERATIONS.get(type);
		if (klass == null) {
			throw RestStatus.notFound(); // Redmine: render_404 for an unknown type
		}
		record E(long id, String name, boolean isDefault, boolean active) {
		}
		List<E> values = r.db().queryList(PreparedSql.of("select id, name, is_default, active from enumerations where type = ?"
				+ " and project_id is null order by position, id", klass), x -> new E(x.getLong("id"), x.getString("name"),
						x.getBoolean("is_default"), x.getBoolean("active")));
		List<CustomField> fields = new MasterRepository(r.db()).customFields(klass + "CustomField");
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (E e : values) {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", e.id()).add("name", e.name()).add("is_default", e.isDefault())
					.add("active", e.active());
			r.customFields(o, "Enumeration", e.id(), fields, CustomField::visible);
			a.add(o);
		}
		r.ok(Json.createObjectBuilder().add(type, a).build());
	}

	/** Redmine's {@code customized_class} of each custom field class, underscored. */
	private static final Map<String, String> CUSTOMIZED = Map.ofEntries(Map.entry("IssueCustomField", "issue"),
			Map.entry("TimeEntryCustomField", "time_entry"), Map.entry("ProjectCustomField", "project"),
			Map.entry("VersionCustomField", "version"), Map.entry("UserCustomField", "user"), Map.entry("GroupCustomField", "group"),
			Map.entry("DocumentCustomField", "document"), Map.entry("IssuePriorityCustomField", "issue_priority"),
			Map.entry("TimeEntryActivityCustomField", "time_entry_activity"),
			Map.entry("DocumentCategoryCustomField", "document_category"));

	/** All custom fields (administrators only). */
	static void customFields(Rest r) throws IOException {
		if (!r.access.admin()) {
			throw RestStatus.forbidden();
		}
		List<CustomField> all = r.db().queryList(PreparedSql.of("select id, type from custom_fields order by id"), x -> x.getLong("id"))
				.stream().map(id -> field(r, id)).toList();
		String lang = language(r);
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (CustomField f : all) {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", f.id()).add("name", f.name());
			Rest.text(o, "description", f.description());
			if (CUSTOMIZED.containsKey(f.type())) {
				o.add("customized_type", CUSTOMIZED.get(f.type()));
			}
			o.add("field_format", f.fieldFormat());
			Rest.text(o, "regexp", f.regexp());
			Rest.integer(o, "min_length", f.minLength());
			Rest.integer(o, "max_length", f.maxLength());
			o.add("is_required", f.isRequired()).add("is_for_all", f.isForAll()).add("is_filter", f.isFilter())
					.add("searchable", f.searchable()).add("multiple", f.multiple());
			Rest.text(o, "default_value", f.defaultValue());
			if ("date".equals(f.fieldFormat())) {
				Object mode = f.formatStore().get("default_value_mode");
				o.add("default_value_mode", mode == null || String.valueOf(mode).isBlank() ? "fixed_date" : String.valueOf(mode));
			}
			o.add("visible", f.visible()).add("editable", f.editable());
			List<String[]> values = possibleValues(r, f, lang);
			if (!values.isEmpty()) {
				JsonArrayBuilder pv = Json.createArrayBuilder();
				values.forEach(v -> pv.add(Json.createObjectBuilder().add("value", v[1]).add("label", v[0])));
				o.add("possible_values", pv);
			}
			if ("IssueCustomField".equals(f.type())) {
				o.add("projects", idNames(r, "select p.id, p.name from custom_fields_projects c join projects p on p.id = c.project_id"
						+ " where c.custom_field_id = ? order by p.id", f.id()));
				o.add("trackers", idNames(r, "select t.id, t.name from custom_fields_trackers c join trackers t on t.id = c.tracker_id"
						+ " where c.custom_field_id = ? order by t.id", f.id()));
			}
			if (List.of("IssueCustomField", "TimeEntryCustomField", "ProjectCustomField", "VersionCustomField").contains(f.type())) {
				o.add("roles", idNames(r, "select x.id, x.name from custom_fields_roles c join roles x on x.id = c.role_id"
						+ " where c.custom_field_id = ? order by x.id", f.id()));
			}
			a.add(o);
		}
		r.ok(Json.createObjectBuilder().add("custom_fields", a).build());
	}

	private static CustomField field(Rest r, long id) {
		String type = r.db().queryOne(PreparedSql.of("select type from custom_fields where id = ?", id), x -> x.getString(1)).orElseThrow();
		return new MasterRepository(r.db()).customFields(type).stream().filter(f -> f.id() == id).findFirst().orElseThrow();
	}

	/** {@code possible_values_options} without an object: [label, value]. */
	private static List<String[]> possibleValues(Rest r, CustomField f, String lang) {
		List<String[]> out = new ArrayList<>();
		switch (f.fieldFormat()) {
		case "list" -> f.possibleValues().forEach(v -> out.add(new String[] { v, v }));
		case "bool" -> {
			boolean ja = "ja".equals(lang);
			out.add(new String[] { ja ? "はい" : "Yes", "1" });
			out.add(new String[] { ja ? "いいえ" : "No", "0" });
		}
		case "enumeration" -> r.db().queryList(PreparedSql.of("select id, name from custom_field_enumerations where custom_field_id = ?"
				+ " and active = ? order by position, id", f.id(), true), x -> out.add(new String[] { x.getString("name"),
						String.valueOf(x.getLong("id")) }));
		default -> {
			// user / version lists need an object; the other formats have no values
		}
		}
		return out;
	}

	/** {@code set_localization} for an API request: the user's language, else the default one. */
	static String language(Rest r) {
		String l = r.user.language();
		if (l == null || l.isBlank()) {
			l = r.app.settings().raw("default_language").map(String::strip).orElse("en");
		}
		return l;
	}

	private static JsonArrayBuilder idNames(Rest r, String sql, long id) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		r.db().queryList(PreparedSql.of(sql, id), x -> a.add(Rest.idName(x.getLong(1), x.getString(2))));
		return a;
	}

	/** {@code Role.givable}: the roles that can be given to members, by position. */
	static void roles(Rest r) throws IOException {
		JsonArrayBuilder a = Json.createArrayBuilder();
		r.db().queryList(PreparedSql.of("select id, name from roles where builtin = 0 order by position, id"),
				x -> a.add(Rest.idName(x.getLong(1), x.getString(2))));
		r.ok(Json.createObjectBuilder().add("roles", a).build());
	}

	private static final Pattern SYMBOL = Pattern.compile(":([a-z0-9_]+)");

	/** A role with its permissions, in their stored order. */
	static void role(Rest r, String id) throws IOException {
		long roleId = RestIssues.id(id);
		record R(long id, String name, boolean assignable, String issues, String timeEntries, String users, String permissions) {
		}
		R role = r.db().queryOne(PreparedSql.of("select id, name, assignable, issues_visibility, time_entries_visibility, users_visibility,"
				+ " permissions from roles where id = ?", roleId), x -> new R(x.getLong("id"), x.getString("name"), x.getBoolean("assignable"),
						x.getString("issues_visibility"), x.getString("time_entries_visibility"), x.getString("users_visibility"),
						x.getString("permissions"))).orElseThrow(RestStatus::notFound);
		JsonArrayBuilder permissions = Json.createArrayBuilder();
		if (role.permissions() != null) {
			Matcher m = SYMBOL.matcher(role.permissions());
			while (m.find()) {
				permissions.add(m.group(1));
			}
		}
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", role.id()).add("name", role.name()).add("assignable", role.assignable());
		Rest.text(o, "issues_visibility", role.issues());
		Rest.text(o, "time_entries_visibility", role.timeEntries());
		Rest.text(o, "users_visibility", role.users());
		o.add("permissions", permissions);
		r.ok(Json.createObjectBuilder().add("role", o).build());
	}
}
