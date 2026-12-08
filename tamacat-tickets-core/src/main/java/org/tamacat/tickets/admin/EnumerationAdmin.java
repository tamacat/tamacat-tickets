/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.admin;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;

/**
 * Enumerations (T-301, Redmine's {@code EnumerationsController} and {@code Enumeration}): issue
 * priorities, time entry activities and document categories. Name (required, unique by type and
 * project, 30), active, default (one per type), position (by type, project and parent; project
 * overrides follow their parent's position and name). Priorities recompute their
 * {@code position_name}. One in use can be deleted only by moving its objects to another.
 */
public final class EnumerationAdmin {

	public static final List<String> TYPES = List.of("IssuePriority", "TimeEntryActivity", "DocumentCategory");
	private static final Positioned POSITIONED = new Positioned("enumerations", "type", "project_id", "parent_id");

	/** A row of {@code enumerations}. */
	public record Enumeration(long id, String name, Integer position, boolean isDefault, String type, boolean active, Long projectId,
			Long parentId, String positionName) {
	}

	private final Database db;

	public EnumerationAdmin(Database db) {
		this.db = Objects.requireNonNull(db, "db");
	}

	/** The shared (system) enumerations of a type, by position. */
	public List<Enumeration> list(String type) {
		return db.queryList(PreparedSql.of("select * from enumerations where type = ? and project_id is null order by position", type),
				EnumerationAdmin::map);
	}

	public Enumeration find(long id) {
		return find(db, id).orElseThrow(() -> new NotFoundException("enumeration " + id));
	}

	private static java.util.Optional<Enumeration> find(SqlOperations db, long id) {
		return db.queryOne(PreparedSql.of("select * from enumerations where id = ?", id), EnumerationAdmin::map);
	}

	private static Enumeration map(org.tamacat.sql.Row r) throws java.sql.SQLException {
		return new Enumeration(r.getLong("id"), r.getString("name"), r.getNullableInt("position"), r.getBoolean("is_default"),
				r.getString("type"), r.getBoolean("active"), r.getNullableLong("project_id"), r.getNullableLong("parent_id"),
				r.getString("position_name"));
	}

	/** {@code POST /enumerations}: {@code type} is one of {@link #TYPES} (else not found). */
	public long create(String type, Map<String, ?> params) {
		if (!TYPES.contains(type)) {
			throw new NotFoundException("enumeration type " + type);
		}
		return db.inTransaction(tx -> save(tx, null, type, new Attrs(params)));
	}

	public void update(long id, Map<String, ?> params) {
		Enumeration e = find(id);
		db.inTransaction(tx -> save(tx, e, e.type(), new Attrs(params)));
	}

	private long save(SqlOperations tx, Enumeration old, String type, Attrs p) {
		Long id = old == null ? null : old.id();
		String name = p.has("name") ? p.string("name") : old == null ? "" : old.name();
		Boolean active = p.has("active") ? Attrs.asBool(p.raw("active")) : old == null ? Boolean.TRUE : old.active();
		Boolean isDefault = p.has("is_default") ? Attrs.asBool(p.raw("is_default")) : old == null ? Boolean.FALSE : old.isDefault();
		Integer position = p.has("position") ? p.integer("position") : old == null ? null : old.position();
		Long projectId = old == null ? null : old.projectId();
		Long parentId = old == null ? null : old.parentId();
		Checks c = new Checks();
		c.presence("name", name)
				.unique(tx, "name", "enumerations", "name", name, id, "type = ? and " + (projectId == null ? "project_id is null" : "project_id = "
						+ projectId), type)
				.maxLength("name", name, 30);
		c.throwIfAny();
		boolean def = isDefault != null && isDefault;
		boolean act = active != null && active; // NOT NULL columns: nil is stored as false
		// check_default
		if (def && (old == null || !old.isDefault())) {
			tx.update(PreparedSql.of("update enumerations set is_default = 0 where type = ?", type));
		}
		Map<String, Object> scope = POSITIONED.scope(type, projectId, parentId);
		if (position == null) {
			if (parentId != null) {
				position = find(tx, parentId).map(Enumeration::position).orElse(null);
			}
			if (position == null) {
				position = POSITIONED.defaultPosition(tx, scope, old == null);
			}
		}
		long eid;
		if (old == null) {
			eid = tx.insertAndGetKey(PreparedSql.of("insert into enumerations (name, position, is_default, type, active) values (?, ?, ?, ?, ?)",
					name, position, def, type, act));
		} else {
			eid = id;
			tx.update(PreparedSql.of("update enumerations set name = ?, position = ?, is_default = ?, active = ? where id = ?", name, position, def,
					act, id));
		}
		boolean positionChanged = old == null || !Objects.equals(old.position(), position);
		POSITIONED.afterSave(tx, eid, old == null, scope, scope, old == null ? null : old.position(), position);
		if (positionChanged && parentId == null) {
			// the project overrides take their parent's position
			tx.update(PreparedSql.of("update enumerations set position = coalesce((select position from (select id, position from enumerations)"
					+ " as parent where parent_id = parent.id), 1) where type = ? and parent_id is not null", type));
		}
		// update_children_name
		if (old != null && parentId == null && !Objects.equals(old.name(), name)) {
			tx.update(PreparedSql.of("update enumerations set name = ? where type = ? and name = ? and parent_id = ?", name, type, old.name(), id));
		}
		boolean activeChanged = old == null ? !act : old.active() != act;
		boolean defaultChanged = old == null ? def : old.isDefault() != def;
		if ("IssuePriority".equals(type) && (positionChanged || activeChanged || defaultChanged)) {
			computePositionNames(tx);
		}
		return eid;
	}

	/** IssuePriority.compute_position_names: lowest, low2.., default, ..high2, highest by the default (or middle) active priority. */
	static void computePositionNames(SqlOperations tx) {
		List<Enumeration> active = tx.queryList(PreparedSql.of("select * from enumerations where type = 'IssuePriority' and active = 1"
				+ " order by position"), EnumerationAdmin::map);
		if (active.isEmpty()) {
			return;
		}
		Enumeration d = tx.queryOne(PreparedSql.of("select * from enumerations where type = 'IssuePriority' and is_default = 1 order by position"),
				EnumerationAdmin::map).orElse(active.get((active.size() - 1) / 2));
		Integer dp = d.position();
		for (int i = 0; i < active.size(); i++) {
			Enumeration e = active.get(i);
			String name;
			if (Objects.equals(e.position(), dp)) {
				name = "default";
			} else if (cmp(e.position(), dp) < 0) {
				name = i == 0 ? "lowest" : "low" + (i + 1);
			} else {
				name = i == active.size() - 1 ? "highest" : "high" + (active.size() - i);
			}
			tx.update(PreparedSql.of("update enumerations set position_name = ? where id = ?", name, e.id()));
		}
	}

	private static int cmp(Integer a, Integer b) {
		return Integer.compare(a == null ? 0 : a, b == null ? 0 : b);
	}

	/** objects_count: issues of a priority, time entries of an activity (and its overrides), documents of a category. */
	public long objectsCount(long id) {
		Enumeration e = find(id);
		return switch (e.type()) {
			case "IssuePriority" -> count("select count(*) from issues where priority_id = ?", id);
			case "TimeEntryActivity" -> count("select count(*) from time_entries where activity_id = ? or activity_id in"
					+ " (select id from enumerations where parent_id = ?)", id, id);
			case "DocumentCategory" -> count("select count(*) from documents where category_id = ?", id);
			default -> 0;
		};
	}

	private long count(String sql, Object... binds) {
		return db.queryOne(PreparedSql.of(sql, binds), r -> r.getLong(1)).orElse(0L);
	}

	/**
	 * {@code DELETE /enumerations/{id}[?reassign_to_id=]}: one in use needs another of its type to
	 * take its objects (else "error.enumeration.inUse"); its project overrides go with it.
	 */
	public void delete(long id, Long reassignTo) {
		Enumeration e = find(id);
		long used = objectsCount(id);
		Enumeration to = null;
		if (used != 0) {
			to = reassignTo == null ? null : find(db, reassignTo).filter(x -> x.type().equals(e.type())).orElse(null);
			if (to == null) {
				throw ValidationException.of("base", "error.enumeration.inUse");
			}
		}
		Enumeration target = to;
		db.inTransaction(tx -> {
			if (target != null) {
				switch (e.type()) {
					case "IssuePriority" -> tx.update(PreparedSql.of("update issues set priority_id = ?, lock_version = lock_version + 1 where priority_id = ?", target.id(), id));
					case "TimeEntryActivity" -> tx.update(PreparedSql.of("update time_entries set activity_id = ? where activity_id = ? or"
							+ " activity_id in (select id from (select id from enumerations where parent_id = ?) c)", target.id(), id, id));
					case "DocumentCategory" -> tx.update(PreparedSql.of("update documents set category_id = ? where category_id = ?", target.id(),
							id));
					default -> {
					}
				}
			}
			destroy(tx, e);
			return null;
		});
	}

	private static void destroy(SqlOperations tx, Enumeration e) {
		// children (dependent: :destroy); an override in use cannot be deleted (check_integrity raises, the whole destroy fails)
		for (Enumeration child : tx.queryList(PreparedSql.of("select * from enumerations where parent_id = ?", e.id()), EnumerationAdmin::map)) {
			destroy(tx, child);
		}
		tx.update(PreparedSql.of("delete from custom_values where customized_type = 'Enumeration' and customized_id = ?", e.id()));
		tx.update(PreparedSql.of("delete from enumerations where id = ?", e.id()));
		if (e.parentId() == null) {
			POSITIONED.afterDestroy(tx, e.id(), POSITIONED.scope(e.type(), e.projectId(), null), e.position());
		}
		if ("IssuePriority".equals(e.type())) {
			computePositionNames(tx);
		}
	}
}
