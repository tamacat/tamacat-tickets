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
		String contextPath, WikiPageRef wikiPage, String locale) {

	/** An attachment of the object being rendered. */
	public record AttachmentRef(long id, String filename, String description, Instant createdOn) {
	}

	/**
	 * The wiki page whose text is rendered ({@code obj} is a WikiContent / WikiContentVersion):
	 * links to its own sections are anchors, and links to missing pages of the current version
	 * get {@code ?parent=} (the new page goes under this one).
	 */
	public record WikiPageRef(long id, String title, boolean currentVersion) {
	}

	public FormatContext {
		attachments = attachments == null ? List.of() : List.copyOf(attachments);
		contextPath = contextPath == null ? "" : contextPath;
		locale = locale == null || locale.isBlank() ? "en" : locale;
	}

	public FormatContext(AccessControl access, UserAccount user, Long projectId, List<AttachmentRef> attachments, String contextPath,
			WikiPageRef wikiPage) {
		this(access, user, projectId, attachments, contextPath, wikiPage, null);
	}

	/** The same context in the viewer's language (macro labels and errors). */
	public FormatContext withLocale(String l) {
		return new FormatContext(access, user, projectId, attachments, contextPath, wikiPage, l);
	}

	/** The same context for another object's text (include: another wiki page and its attachments). */
	public FormatContext forObject(List<AttachmentRef> otherAttachments, WikiPageRef otherPage) {
		return new FormatContext(access, user, projectId, otherAttachments, contextPath, otherPage, locale);
	}

	public FormatContext(AccessControl access, UserAccount user, Long projectId, List<AttachmentRef> attachments, String contextPath) {
		this(access, user, projectId, attachments, contextPath, null, null);
	}
}
