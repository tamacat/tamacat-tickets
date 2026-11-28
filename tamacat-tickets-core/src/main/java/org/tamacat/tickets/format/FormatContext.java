/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.format;

import java.time.Instant;
import java.util.List;

import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.user.UserAccount;

/**
 * What a text is rendered for (Redmine's {@code textilizable} options): the viewer, the project
 * links are resolved in, the attachments of the object ({@code attachment:} links and inline
 * images) and the context path URLs start with.
 */
public record FormatContext(AccessControl access, UserAccount user, Long projectId, List<AttachmentRef> attachments,
		String contextPath) {

	/** An attachment of the object being rendered. */
	public record AttachmentRef(long id, String filename, String description, Instant createdOn) {
	}

	public FormatContext {
		attachments = attachments == null ? List.of() : List.copyOf(attachments);
		contextPath = contextPath == null ? "" : contextPath;
	}
}
