/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.project;

import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.Row;
import org.tamacat.tickets.permission.AccessControl;

/** Reads {@code projects}. */
public final class ProjectRepository {

	static final String COLUMNS = "projects.id, projects.name, projects.description, projects.homepage, projects.is_public,"
			+ " projects.parent_id, projects.created_on, projects.updated_on, projects.identifier, projects.status, projects.lft,"
			+ " projects.rgt, projects.inherit_members";

	private final Database db;

	public ProjectRepository(Database db) {
		this.db = Objects.requireNonNull(db, "db");
	}

	/** By identifier, or by id when the key is a number (Redmine accepts both in URLs). */
	public Optional<Project> find(String key) {
		if (key == null || key.isEmpty()) {
			return Optional.empty();
		}
		Optional<Project> byIdentifier = db.queryOne(PreparedSql.of("select " + COLUMNS + " from projects where identifier = ?", key),
				ProjectRepository::map);
		if (byIdentifier.isPresent() || !key.matches("\\d{1,18}")) {
			return byIdentifier;
		}
		return findById(Long.parseLong(key));
	}

	public Optional<Project> findById(long id) {
		return db.queryOne(PreparedSql.of("select " + COLUMNS + " from projects where id = ?", id), ProjectRepository::map);
	}

	/**
	 * The projects the user may see ({@code Project.visible}), in tree order. Redmine's project
	 * list shows active projects by default ({@code status = 1}); {@code includeClosed} adds closed ones.
	 */
	public List<Project> visible(AccessControl access, boolean includeClosed) {
		PreparedSql sql = access.projectCondition("view_project").toSql("select " + COLUMNS + " from projects where");
		if (!includeClosed) {
			sql = sql.append("and projects.status = ?", AccessControl.PROJECT_ACTIVE);
		}
		return db.queryList(sql.append("order by projects.lft"), ProjectRepository::map);
	}

	/** Visible direct subprojects ({@code children.visible}), in tree order. */
	public List<Project> visibleChildren(Project parent, AccessControl access) {
		return db.queryList(access.projectCondition("view_project").toSql("select " + COLUMNS + " from projects where")
				.append("and projects.parent_id = ? order by projects.lft", parent.id()), ProjectRepository::map);
	}

	/** Ancestors, from the root down (for breadcrumbs). */
	public List<Project> ancestors(Project project) {
		return db.queryList(PreparedSql.of("select " + COLUMNS + " from projects where lft < ? and rgt > ? order by lft",
				project.lft(), project.rgt()), ProjectRepository::map);
	}

	static Project map(Row r) throws SQLException {
		return new Project(r.getLong("id"), r.getString("name"), r.getString("description"), r.getString("homepage"),
				r.getBoolean("is_public"), r.getNullableLong("parent_id"), r.getInstant("created_on"), r.getInstant("updated_on"),
				r.getString("identifier"), r.getInt("status"), r.getInt("lft"), r.getInt("rgt"), r.getBoolean("inherit_members"));
	}
}
