/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.admin;

import java.util.List;
import java.util.Objects;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;

/** Choices of the administration forms (all projects, in tree order). */
public final class Lookups {

	/** A project of the selection trees: {@code depth} counts its ancestors. */
	public record ProjectRef(long id, String name, String identifier, int status, int depth) {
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
}
