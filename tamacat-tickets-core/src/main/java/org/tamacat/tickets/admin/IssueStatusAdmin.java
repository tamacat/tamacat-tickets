/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.admin;

import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.master.Masters.IssueStatus;
import org.tamacat.tickets.setting.SettingsRepository;

/**
 * Issue statuses (T-301, Redmine's {@code IssueStatusesController} and {@code IssueStatus}):
 * name (required, unique, 30 characters), description (255), closed, default % done (0-100),
 * position. A status that becomes closed sets {@code closed_on} of its open issues; one used by
 * issues or as a tracker's default cannot be deleted; deleting removes its workflow rules.
 */
public final class IssueStatusAdmin {

	private static final Positioned POSITIONED = new Positioned("issue_statuses");

	private final Database db;
	private final SettingsRepository settings;

	public IssueStatusAdmin(Database db, SettingsRepository settings) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
	}

	public List<IssueStatus> list() {
		return db.queryList(PreparedSql.of("select id, name, description, is_closed, position, default_done_ratio from issue_statuses"
				+ " order by position, id"), IssueStatusAdmin::map);
	}

	public IssueStatus find(long id) {
		return db.queryOne(PreparedSql.of("select id, name, description, is_closed, position, default_done_ratio from issue_statuses"
				+ " where id = ?", id), IssueStatusAdmin::map).orElseThrow(() -> new NotFoundException("issue status " + id));
	}

	private static IssueStatus map(org.tamacat.sql.Row r) throws java.sql.SQLException {
		return new IssueStatus(r.getLong("id"), r.getString("name"), r.getString("description"), r.getBoolean("is_closed"),
				r.getInt("position"), r.getNullableInt("default_done_ratio"));
	}

	/** {@code POST /issue_statuses}: the new status's id. */
	public long create(Map<String, ?> params) {
		return db.inTransaction(tx -> save(tx, null, new Attrs(params)));
	}

	/** {@code PUT /issue_statuses/{id}}. */
	public void update(long id, Map<String, ?> params) {
		find(id);
		db.inTransaction(tx -> save(tx, id, new Attrs(params)));
	}

	private long save(SqlOperations tx, Long id, Attrs p) {
		IssueStatus old = id == null ? null : find(id);
		String name = p.has("name") ? p.string("name") : old == null ? null : old.name();
		String description = p.has("description") ? p.string("description") : old == null ? null : old.description();
		Boolean closed = p.has("is_closed") ? Attrs.asBool(p.raw("is_closed")) : old == null ? Boolean.FALSE : old.isClosed();
		Integer ratio = p.has("default_done_ratio") ? p.integer("default_done_ratio") : old == null ? null : old.defaultDoneRatio();
		Integer position = p.has("position") ? p.integer("position") : old == null ? null : old.position();
		Checks c = new Checks();
		c.presence("name", name).unique(tx, "name", "issue_statuses", "name", name, id, null).maxLength("name", name, 30)
				.maxLength("description", description, 255);
		if (ratio != null && (ratio < 0 || ratio > 100)) {
			c.add("default_done_ratio", "error.inclusion");
		}
		c.throwIfAny();
		if (position == null) {
			position = POSITIONED.defaultPosition(tx, Map.of(), id == null);
		}
		long sid;
		Object desc = description == null ? BindValue.ofNull(Types.VARCHAR) : description;
		Object dr = ratio == null ? BindValue.ofNull(Types.INTEGER) : ratio;
		// is_closed is NOT NULL: a nil from the form is stored as false (MySQL's implicit default)
		boolean isClosed = closed != null && closed;
		if (id == null) {
			sid = tx.insertAndGetKey(PreparedSql.of("insert into issue_statuses (name, is_closed, position, default_done_ratio, description)"
					+ " values (?, ?, ?, ?, ?)", name, isClosed, position, dr, desc));
		} else {
			sid = id;
			tx.update(PreparedSql.of("update issue_statuses set name = ?, is_closed = ?, position = ?, default_done_ratio = ?, description = ?"
					+ " where id = ?", name, isClosed, position, dr, desc, id));
		}
		POSITIONED.afterSave(tx, sid, id == null, Map.of(), Map.of(), old == null ? null : old.position(), position);
		if (old != null && !old.isClosed() && isClosed) {
			handleIsClosedChange(tx, sid);
		}
		return sid;
	}

	/** handle_is_closed_change: closed_on of the open issues in the status, from the journal that set it or the creation. */
	private static void handleIsClosedChange(SqlOperations tx, long statusId) {
		tx.update(PreparedSql.of("update issues set closed_on = (select max(journals.created_on) from journals"
				+ " inner join journal_details on journal_details.journal_id = journals.id where journals.journalized_type = 'Issue'"
				+ " and journalized_id = issues.id and journal_details.property = 'attr' and journal_details.prop_key = 'status_id'"
				+ " and journal_details.value = ?) where issues.status_id = ? and issues.closed_on is null", String.valueOf(statusId), statusId));
		tx.update(PreparedSql.of("update issues set closed_on = created_on where status_id = ? and closed_on is null", statusId));
	}

	/** {@code DELETE /issue_statuses/{id}}: refused while issues or trackers use it. */
	public void delete(long id) {
		IssueStatus s = find(id);
		db.inTransaction(tx -> {
			if (tx.queryOne(PreparedSql.of("select count(*) from issues where status_id = ?", id), r -> r.getLong(1)).orElse(0L) > 0) {
				throw ValidationException.of("base", "error.status.usedByIssues");
			}
			if (tx.queryOne(PreparedSql.of("select count(*) from trackers where default_status_id = ?", id), r -> r.getLong(1)).orElse(0L) > 0) {
				throw ValidationException.of("base", "error.status.usedByTrackers");
			}
			tx.update(PreparedSql.of("delete from workflows where old_status_id = ?", id));
			tx.update(PreparedSql.of("delete from workflows where new_status_id = ?", id));
			tx.update(PreparedSql.of("delete from issue_statuses where id = ?", id));
			POSITIONED.afterDestroy(tx, id, Map.of(), s.position());
			return null;
		});
	}

	/**
	 * {@code POST /issue_statuses/update_issue_done_ratio}: the issues take their status's
	 * default % done; false when % done is not by status ({@code issue_done_ratio}).
	 */
	public boolean updateIssueDoneRatios() {
		if (!"issue_status".equals(settings.raw("issue_done_ratio").orElse("issue_field"))) {
			return false;
		}
		db.inTransaction(tx -> {
			for (IssueStatus s : list()) {
				if (s.defaultDoneRatio() != null && s.defaultDoneRatio() >= 0) {
					tx.update(PreparedSql.of("update issues set done_ratio = ?, lock_version = lock_version + 1 where status_id = ?", s.defaultDoneRatio(), s.id()));
				}
			}
			return null;
		});
		return true;
	}
}
