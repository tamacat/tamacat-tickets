/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.project;

import java.time.Instant;

/**
 * A row of {@code projects}. {@code lft} / {@code rgt} are the nested set of the project tree;
 * {@code status}: 1 active, 5 closed, 9 archived, 10 scheduled for deletion.
 */
public record Project(long id, String name, String description, String homepage, boolean isPublic, Long parentId,
		Instant createdOn, Instant updatedOn, String identifier, int status, int lft, int rgt, boolean inheritMembers) {

	public boolean active() {
		return status == 1;
	}

	public boolean closed() {
		return status == 5;
	}

	public boolean archived() {
		return status == 9;
	}

	/** Whether {@code other} is in this project's subtree (this project included). */
	public boolean contains(Project other) {
		return other.lft >= lft && other.rgt <= rgt;
	}
}
