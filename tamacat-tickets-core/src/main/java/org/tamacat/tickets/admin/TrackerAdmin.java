/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.admin;

import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.master.Masters.Tracker;

/**
 * Trackers (T-301, Redmine's {@code TrackersController} and {@code Tracker}): name (required,
 * unique, 30), default status (required), roadmap, private by default, the standard fields it
 * uses ({@code fields_bits}), its custom fields and projects, description (255), position. The
 * custom fields and projects of an existing tracker are written at once, as Rails does for
 * {@code *_ids=}, even when the rest is invalid. A new tracker may copy another's workflow; one
 * with issues cannot be deleted.
 */
public final class TrackerAdmin {

	private static final Positioned POSITIONED = new Positioned("trackers");
	private static final String COLUMNS = "id, name, description, position, is_in_roadmap, fields_bits, default_status_id, private_by_default";

	/** A tracker with its custom fields and projects. */
	public record Detail(Tracker tracker, List<Long> customFieldIds, List<Long> projectIds) {
	}

	private final Database db;

	public TrackerAdmin(Database db) {
		this.db = Objects.requireNonNull(db, "db");
	}

	public List<Tracker> list() {
		return db.queryList(PreparedSql.of("select " + COLUMNS + " from trackers order by position, id"), TrackerAdmin::map);
	}

	public Tracker find(long id) {
		return db.queryOne(PreparedSql.of("select " + COLUMNS + " from trackers where id = ?", id), TrackerAdmin::map)
				.orElseThrow(() -> new NotFoundException("tracker " + id));
	}

	public Detail detail(long id) {
		return new Detail(find(id), customFieldIds(db, id), projectIds(db, id));
	}

	static Tracker map(org.tamacat.sql.Row r) throws java.sql.SQLException {
		return new Tracker(r.getLong("id"), r.getString("name"), r.getString("description"), r.getNullableInt("position") == null ? 0
				: r.getInt("position"), r.getBoolean("is_in_roadmap"), r.getNullableInt("fields_bits") == null ? 0 : r.getInt("fields_bits"),
				r.getNullableLong("default_status_id"), r.getBoolean("private_by_default"));
	}

	private static List<Long> customFieldIds(SqlOperations db, long id) {
		return db.queryList(PreparedSql.of("select custom_field_id from custom_fields_trackers where tracker_id = ?", id), r -> r.getLong(1));
	}

	private static List<Long> projectIds(SqlOperations db, long id) {
		return db.queryList(PreparedSql.of("select project_id from projects_trackers where tracker_id = ?", id), r -> r.getLong(1));
	}

	/** {@code GET /trackers/new[?copy=id]}: the form of a new tracker (the first status, or a copy without name and position). */
	public Detail newTracker(Long copyFrom) {
		Long firstStatus = db.queryOne(PreparedSql.of("select id from issue_statuses order by position, id limit 1"), r -> r.getLong(1)).orElse(null);
		if (copyFrom != null) {
			var src = db.queryOne(PreparedSql.of("select " + COLUMNS + " from trackers where id = ?", copyFrom), TrackerAdmin::map);
			if (src.isPresent()) {
				Tracker t = src.get();
				return new Detail(new Tracker(0, null, t.description(), 0, t.isInRoadmap(), t.fieldsBits(), t.defaultStatusId(),
						t.privateByDefault()), customFieldIds(db, t.id()), projectIds(db, t.id()));
			}
		}
		return new Detail(new Tracker(0, null, null, 0, true, 0, firstStatus, false), List.of(), List.of());
	}

	/** {@code POST /trackers}: with {@code copy_workflow_from}, the workflow of that tracker is copied. */
	public long create(Map<String, ?> params, Long copyWorkflowFrom) {
		return db.inTransaction(tx -> {
			long id = save(tx, null, new Attrs(params));
			if (copyWorkflowFrom != null && tx.queryOne(PreparedSql.of("select id from trackers where id = ?", copyWorkflowFrom),
					r -> r.getLong(1)).isPresent()) {
				WorkflowAdmin.copy(tx, copyWorkflowFrom, null, List.of(id), List.of());
			}
			return id;
		});
	}

	public void update(long id, Map<String, ?> params) {
		find(id);
		// the ids are written before the validation (and stay when it fails)
		Attrs p = new Attrs(params);
		db.inTransaction(tx -> {
			writeIds(tx, id, p);
			return null;
		});
		db.inTransaction(tx -> save(tx, id, p));
	}

	private static void writeIds(SqlOperations tx, long id, Attrs p) {
		if (p.has("custom_field_ids")) {
			replace(tx, "custom_fields_trackers", "custom_field_id", id, customFieldsExisting(tx, p.ids("custom_field_ids")));
		}
		if (p.has("project_ids")) {
			replace(tx, "projects_trackers", "project_id", id, existing(tx, "projects", p.ids("project_ids")));
		}
	}

	private static List<Long> customFieldsExisting(SqlOperations tx, List<Long> ids) {
		List<Long> out = new ArrayList<>();
		for (Long i : ids) {
			if (tx.queryOne(PreparedSql.of("select id from custom_fields where id = ? and type = 'IssueCustomField'", i), r -> r.getLong(1))
					.isPresent()) {
				out.add(i);
			} else {
				throw new NotFoundException("custom field " + i); // ActiveRecord::RecordNotFound
			}
		}
		return out;
	}

	static List<Long> existing(SqlOperations tx, String table, List<Long> ids) {
		List<Long> out = new ArrayList<>();
		for (Long i : ids) {
			if (tx.queryOne(PreparedSql.of("select id from " + table + " where id = ?", i), r -> r.getLong(1)).isPresent()) {
				out.add(i);
			} else {
				throw new NotFoundException(table + " " + i); // ActiveRecord::RecordNotFound
			}
		}
		return out;
	}

	/** has_and_belongs_to_many ids=: the rows not wanted go, the new ones are added. */
	static void replace(SqlOperations tx, String table, String column, long trackerId, List<Long> ids) {
		List<Long> current = tx.queryList(PreparedSql.of("select " + column + " from " + table + " where tracker_id = ?", trackerId),
				r -> r.getLong(1));
		for (Long c : current) {
			if (!ids.contains(c)) {
				tx.update(PreparedSql.of("delete from " + table + " where tracker_id = ? and " + column + " = ?", trackerId, c));
			}
		}
		for (Long i : ids) {
			if (!current.contains(i)) {
				tx.update(PreparedSql.of("insert into " + table + " (" + column + ", tracker_id) values (?, ?)", i, trackerId));
			}
		}
	}

	/** Tracker#core_fields=: a field not in the list is disabled. */
	static int fieldsBits(List<String> coreFields) {
		int bits = 0;
		for (int i = 0; i < Tracker.CORE_FIELDS.size(); i++) {
			if (!coreFields.contains(Tracker.CORE_FIELDS.get(i))) {
				bits |= 1 << i;
			}
		}
		return bits;
	}

	private long save(SqlOperations tx, Long id, Attrs p) {
		Tracker old = id == null ? null : find(id);
		String name = p.has("name") ? p.string("name") : old == null ? null : old.name();
		String description = p.has("description") ? p.string("description") : old == null ? null : old.description();
		Long status = p.has("default_status_id") ? toLong(p.integer("default_status_id")) : old == null ? null : old.defaultStatusId();
		Boolean roadmap = p.has("is_in_roadmap") ? Attrs.asBool(p.raw("is_in_roadmap")) : old == null ? Boolean.TRUE : old.isInRoadmap();
		Boolean priv = p.has("private_by_default") ? Attrs.asBool(p.raw("private_by_default")) : old == null ? Boolean.FALSE : old.privateByDefault();
		int bits = p.has("core_fields") ? fieldsBits(p.list("core_fields")) : old == null ? 0 : old.fieldsBits();
		Integer position = p.has("position") ? p.integer("position") : old == null ? null : old.position();
		Checks c = new Checks();
		if (status == null || tx.queryOne(PreparedSql.of("select id from issue_statuses where id = ?", status), r -> r.getLong(1)).isEmpty()) {
			c.add("default_status", "error.blank");
		}
		c.presence("name", name).unique(tx, "name", "trackers", "name", name, id, null).maxLength("name", name, 30)
				.maxLength("description", description, 255);
		c.throwIfAny();
		if (position == null) {
			position = POSITIONED.defaultPosition(tx, Map.of(), id == null);
		}
		Object desc = description == null ? BindValue.ofNull(Types.VARCHAR) : description;
		long tid;
		if (id == null) {
			tid = tx.insertAndGetKey(PreparedSql.of("insert into trackers (name, position, is_in_roadmap, fields_bits, default_status_id,"
					+ " description, private_by_default) values (?, ?, ?, ?, ?, ?, ?)", name, position, roadmap != null && roadmap, bits, status,
					desc, priv != null && priv));
			writeIds(tx, tid, p);
		} else {
			tid = id;
			tx.update(PreparedSql.of("update trackers set name = ?, position = ?, is_in_roadmap = ?, fields_bits = ?, default_status_id = ?,"
					+ " description = ?, private_by_default = ? where id = ?", name, position, roadmap != null && roadmap, bits, status, desc,
					priv != null && priv, id));
		}
		POSITIONED.afterSave(tx, tid, id == null, Map.of(), Map.of(), old == null ? null : old.position(), position);
		return tid;
	}

	private static Long toLong(Integer i) {
		return i == null ? null : i.longValue();
	}

	/** {@code DELETE /trackers/{id}}: refused with the projects of its issues. */
	public void delete(long id) {
		Tracker t = find(id);
		List<String> projects = db.queryList(PreparedSql.of("select distinct p.name, p.lft from projects p join issues i on i.project_id = p.id"
				+ " where i.tracker_id = ? order by p.lft", id), r -> r.getString(1));
		if (!projects.isEmpty()) {
			throw new ValidationException(Map.of("base", "error.tracker.inUse:" + String.join(", ", projects)));
		}
		db.inTransaction(tx -> {
			tx.update(PreparedSql.of("delete from workflows where tracker_id = ?", id));
			tx.update(PreparedSql.of("delete from custom_fields_trackers where tracker_id = ?", id));
			tx.update(PreparedSql.of("delete from projects_trackers where tracker_id = ?", id));
			tx.update(PreparedSql.of("delete from trackers where id = ?", id));
			POSITIONED.afterDestroy(tx, id, Map.of(), t.position());
			return null;
		});
	}

	/**
	 * {@code POST /trackers/fields}: the standard fields and custom fields of each tracker
	 * ({@code {"1": {"core_fields": [...], "custom_field_ids": [...]}}}); an invalid tracker is skipped.
	 */
	public void updateFields(Map<String, Map<String, ?>> byTracker) {
		Map<Long, Map<String, ?>> m = new LinkedHashMap<>();
		byTracker.forEach((k, v) -> {
			Integer i = Attrs.asInteger(k);
			if (i != null) {
				m.put(i.longValue(), v);
			}
		});
		m.forEach((id, v) -> {
			if (db.queryOne(PreparedSql.of("select id from trackers where id = ?", id), r -> r.getLong(1)).isEmpty()) {
				return;
			}
			Map<String, Object> params = new LinkedHashMap<>();
			params.put("core_fields", v.get("core_fields") == null ? List.of() : v.get("core_fields"));
			params.put("custom_field_ids", v.get("custom_field_ids") == null ? List.of() : v.get("custom_field_ids"));
			try {
				update(id, params);
			} catch (ValidationException e) {
				// tracker.save returns false: the ids are kept, the rest is not saved
			}
		});
	}
}
