/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.edit;

import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Row;
import org.tamacat.sql.SqlOperations;

/**
 * One {@code issues} row, mutable while an issue is being saved. Field names follow the columns;
 * {@code estimatedHours} is a Double because the column is a MySQL {@code float} that Redmine
 * reads as a Ruby Float.
 */
final class IssueRecord {

	Long id;
	Long trackerId;
	Long projectId;
	String subject = "";
	String description;
	LocalDate dueDate;
	Long categoryId;
	Long statusId;
	Long assignedToId;
	Long priorityId;
	Long fixedVersionId;
	Long authorId;
	int lockVersion;
	Instant createdOn;
	Instant updatedOn;
	LocalDate startDate;
	Integer doneRatio = 0;
	Double estimatedHours;
	Long parentId;
	Long rootId;
	Integer lft;
	Integer rgt;
	boolean isPrivate;
	Instant closedOn;

	/**
	 * The journalized columns in {@code Issue.column_names} order (the table's column order) minus
	 * id, root_id, lft, rgt, lock_version, created_on, updated_on and closed_on.
	 */
	static final List<String> JOURNALIZED = List.of("tracker_id", "project_id", "subject", "description", "due_date", "category_id",
			"status_id", "assigned_to_id", "priority_id", "fixed_version_id", "author_id", "start_date", "done_ratio",
			"estimated_hours", "parent_id", "is_private");

	static final String COLUMNS = "id, tracker_id, project_id, subject, description, due_date, category_id, status_id, assigned_to_id,"
			+ " priority_id, fixed_version_id, author_id, lock_version, created_on, updated_on, start_date, done_ratio, estimated_hours,"
			+ " parent_id, root_id, lft, rgt, is_private, closed_on";

	static Optional<IssueRecord> load(SqlOperations db, long id) {
		return db.queryOne(PreparedSql.of("select " + COLUMNS + " from issues where id = ?", id), IssueRecord::map);
	}

	static IssueRecord map(Row r) throws SQLException {
		IssueRecord i = new IssueRecord();
		i.id = r.getLong("id");
		i.trackerId = r.getNullableLong("tracker_id");
		i.projectId = r.getNullableLong("project_id");
		i.subject = r.getString("subject");
		i.description = r.getString("description");
		i.dueDate = r.getLocalDate("due_date");
		i.categoryId = r.getNullableLong("category_id");
		i.statusId = r.getNullableLong("status_id");
		i.assignedToId = r.getNullableLong("assigned_to_id");
		i.priorityId = r.getNullableLong("priority_id");
		i.fixedVersionId = r.getNullableLong("fixed_version_id");
		i.authorId = r.getNullableLong("author_id");
		i.lockVersion = r.getInt("lock_version");
		i.createdOn = r.getInstant("created_on");
		i.updatedOn = r.getInstant("updated_on");
		i.startDate = r.getLocalDate("start_date");
		i.doneRatio = r.getNullableInt("done_ratio");
		Object eh = r.resultSet().getObject("estimated_hours");
		i.estimatedHours = eh == null ? null : roundFloat(((Number) eh).doubleValue());
		i.parentId = r.getNullableLong("parent_id");
		i.rootId = r.getNullableLong("root_id");
		i.lft = r.getNullableInt("lft");
		i.rgt = r.getNullableInt("rgt");
		i.isPrivate = r.getBoolean("is_private");
		i.closedOn = r.getInstant("closed_on");
		return i;
	}

	/** A single-precision value as mysql2 gives it to Ruby (the shortest decimal of the float). */
	static Double roundFloat(double d) {
		return Double.valueOf(Float.toString((float) d));
	}

	IssueRecord copy() {
		IssueRecord c = new IssueRecord();
		c.id = id;
		c.trackerId = trackerId;
		c.projectId = projectId;
		c.subject = subject;
		c.description = description;
		c.dueDate = dueDate;
		c.categoryId = categoryId;
		c.statusId = statusId;
		c.assignedToId = assignedToId;
		c.priorityId = priorityId;
		c.fixedVersionId = fixedVersionId;
		c.authorId = authorId;
		c.lockVersion = lockVersion;
		c.createdOn = createdOn;
		c.updatedOn = updatedOn;
		c.startDate = startDate;
		c.doneRatio = doneRatio;
		c.estimatedHours = estimatedHours;
		c.parentId = parentId;
		c.rootId = rootId;
		c.lft = lft;
		c.rgt = rgt;
		c.isPrivate = isPrivate;
		c.closedOn = closedOn;
		return c;
	}

	boolean isNew() {
		return id == null;
	}

	boolean leaf() {
		return lft == null || rgt == null || rgt - lft == 1;
	}

	/** A journalized attribute's value (Ruby object semantics: Long, String, LocalDate, Double, Boolean). */
	Object get(String column) {
		return switch (column) {
		case "tracker_id" -> trackerId;
		case "project_id" -> projectId;
		case "subject" -> subject;
		case "description" -> description;
		case "due_date" -> dueDate;
		case "category_id" -> categoryId;
		case "status_id" -> statusId;
		case "assigned_to_id" -> assignedToId;
		case "priority_id" -> priorityId;
		case "fixed_version_id" -> fixedVersionId;
		case "author_id" -> authorId;
		case "start_date" -> startDate;
		case "done_ratio" -> doneRatio == null ? null : Long.valueOf(doneRatio);
		case "estimated_hours" -> estimatedHours;
		case "parent_id" -> parentId;
		case "is_private" -> isPrivate;
		default -> throw new IllegalArgumentException(column);
		};
	}

	/** The columns whose values differ (Rails' {@code changed}), in column order. */
	List<String> changedColumns(IssueRecord before) {
		List<String> changed = new ArrayList<>();
		for (String c : JOURNALIZED) {
			if (!Objects.equals(get(c), before.get(c))) {
				changed.add(c);
			}
		}
		return changed;
	}

	/** Rails' {@code changed?} for the columns a form or a callback can change. */
	boolean changed(IssueRecord before) {
		return !changedColumns(before).isEmpty() || !Objects.equals(closedOn, before.closedOn)
				|| !Objects.equals(updatedOn, before.updatedOn);
	}

	/** Ruby's {@code to_s} of a journalized value, as JournalDetail stores it. */
	static String journalValue(Object v) {
		if (v == null) {
			return null;
		}
		if (v instanceof Boolean b) {
			return b ? "1" : "0";
		}
		if (v instanceof Double d) {
			return rubyFloat(d);
		}
		return v.toString();
	}

	/** Ruby's {@code Float#to_s}. */
	static String rubyFloat(double d) {
		if (d == Math.rint(d) && Math.abs(d) < 1e16) {
			return String.format("%.1f", d);
		}
		String s = Double.toString(d);
		if (s.contains("E")) {
			// Ruby: 1.0e-05, 1.0e+16
			String[] p = s.split("E");
			String mant = p[0].contains(".") ? p[0] : p[0] + ".0";
			int exp = Integer.parseInt(p[1]);
			return mant + "e" + (exp < 0 ? "-" : "+") + String.format("%02d", Math.abs(exp));
		}
		return s;
	}

	/** Ruby's {@code blank?} for a journalized value. */
	static boolean blank(Object v) {
		return v == null || (v instanceof String s && s.isBlank()) || Boolean.FALSE.equals(v);
	}
}
