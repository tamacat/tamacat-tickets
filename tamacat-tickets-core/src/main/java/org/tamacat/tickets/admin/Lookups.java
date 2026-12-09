/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.admin;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;

/** Choices of the administration forms (all projects, in tree order). */
public final class Lookups {

	/** A project of the selection trees: {@code depth} counts its ancestors. */
	public record ProjectRef(long id, String name, String identifier, int status, int depth) {
	}

	/** A row of the administration's project list ({@code depth}: among the listed ancestors). */
	public record ProjectRow(long id, String name, String identifier, boolean isPublic, Instant createdOn, int status, Long parentId,
			int depth) {
	}

	private final Database db;

	public Lookups(Database db) {
		this.db = Objects.requireNonNull(db, "db");
	}

	/** Every project, ordered by the nested set (archived and closed ones included). */
	public List<ProjectRef> projects() {
		return db.queryList(PreparedSql.of("select p.id, p.name, p.identifier, p.status, (select count(*) from projects a where a.lft < p.lft"
				+ " and a.rgt > p.rgt) depth from projects p order by p.lft"), r -> new ProjectRef(r.getLong("id"), r.getString("name"),
						r.getString("identifier"), r.getInt("status"), r.getInt("depth")));
	}

	/**
	 * {@code AdminController#projects} (ProjectAdminQuery): by status (null: any; Redmine's default
	 * filter is active), name or identifier containing {@code name}, in tree order.
	 */
	public List<ProjectRow> adminProjects(Integer status, String name) {
		PreparedSql sql = PreparedSql.of("select id, name, identifier, is_public, created_on, status, parent_id, lft, rgt from projects where 1 = 1");
		if (status != null) {
			sql = sql.append("and status = ?", status);
		}
		if (name != null && !name.isBlank()) {
			String like = "%" + name.strip().toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
			sql = sql.append("and (lower(identifier) like ? or lower(name) like ?)", like, like);
		}
		List<Object[]> rows = db.queryList(sql.append("order by lft"), r -> new Object[] { new ProjectRow(r.getLong("id"), r.getString("name"),
				r.getString("identifier"), r.getBoolean("is_public"), r.getInstant("created_on"), r.getInt("status"),
				r.getNullableLong("parent_id"), 0), r.getInt("lft"), r.getInt("rgt") });
		List<ProjectRow> out = new ArrayList<>();
		List<int[]> open = new ArrayList<>();
		for (Object[] row : rows) {
			int lft = (Integer) row[1];
			int rgt = (Integer) row[2];
			open.removeIf(a -> !(a[0] < lft && a[1] > rgt));
			ProjectRow p = (ProjectRow) row[0];
			out.add(new ProjectRow(p.id(), p.name(), p.identifier(), p.isPublic(), p.createdOn(), p.status(), p.parentId(), open.size()));
			open.add(new int[] { lft, rgt });
		}
		return out;
	}
}
