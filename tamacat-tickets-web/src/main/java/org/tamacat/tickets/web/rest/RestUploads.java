/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

import jakarta.json.Json;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.wiki.WikiEditService;

/** {@code AttachmentsController#upload} and {@code #destroy}. */
final class RestUploads {

	private RestUploads() {
	}

	/**
	 * {@code POST /uploads.json?filename=a.txt} with the file as an {@code application/octet-stream}
	 * body (else 406): 201 {@code {"upload": {"id", "token"}}}. Give the token in
	 * {@code issue[uploads]} / {@code wiki_page[uploads]}.
	 */
	static void upload(Rest r) throws IOException {
		String ct = r.req.getContentType();
		if (ct == null || !ct.toLowerCase(Locale.ROOT).startsWith("application/octet-stream")) {
			r.body(); // a JSON body is parsed first (400 when invalid), as Rails
			throw new RestStatus(HttpServletResponse.SC_NOT_ACCEPTABLE);
		}
		AttachmentService attachments = r.app.attachments();
		long max = attachments.maxSizeBytes();
		if (r.req.getContentLengthLong() > max) {
			throw ValidationException.of("base", "error.attachment.tooBig");
		}
		AttachmentService.Attachment a;
		try (InputStream in = new Limited(r.req.getInputStream(), max + 1)) {
			a = attachments.upload(r.user, r.param("filename"), r.param("content_type"), in);
		}
		r.write(201, Json.createObjectBuilder().add("upload", Json.createObjectBuilder().add("id", a.id()).add("token", a.token()))
				.build());
	}

	/** {@code DELETE /attachments/:id.json}: 204; 404 when unknown, 403 unless deletable. */
	static void destroy(Rest r, String id) throws IOException {
		long attachmentId = RestIssues.id(id);
		AttachmentService.Attachment a = r.app.attachments().find(attachmentId).orElseThrow(RestStatus::notFound);
		if (a.containerId() == null) {
			r.app.attachments().deleteUpload(attachmentId, r.user);
		} else if ("WikiPage".equals(a.containerType())) {
			new WikiEditService(r.db(), r.app.settings(), r.app.clock(), r.app.attachments()).deleteAttachment(attachmentId, r.user);
		} else if ("Issue".equals(a.containerType())) {
			r.app.issueEdit().deleteAttachment(attachmentId, r.user);
		} else if ("Project".equals(a.containerType()) || "Version".equals(a.containerType())) {
			new org.tamacat.tickets.file.FileService(r.db(), r.app.attachments()).deleteAttachment(attachmentId, r.user, r.access);
		} else if ("Document".equals(a.containerType())) {
			new org.tamacat.tickets.document.DocumentService(r.db(), r.app.clock(), r.app.attachments()).deleteAttachment(attachmentId, r.user,
					r.access);
		} else if ("Message".equals(a.containerType())) {
			new org.tamacat.tickets.board.MessageService(r.db(), r.app.clock(), r.app.attachments()).deleteAttachment(attachmentId, r.user,
					r.access);
		} else if ("News".equals(a.containerType())) {
			new org.tamacat.tickets.news.NewsService(r.db(), r.app.clock(), r.app.attachments()).deleteAttachment(attachmentId, r.user,
					r.access);
		} else {
			throw RestStatus.forbidden(); // the containers tamacat-tickets does not manage (news, documents, ...)
		}
		r.noContent();
	}

	/** Reads at most {@code max} bytes: one more than the allowed size is enough to refuse the file. */
	private static final class Limited extends FilterInputStream {
		private long left;

		Limited(InputStream in, long max) {
			super(in);
			this.left = max;
		}

		@Override
		public int read() throws IOException {
			if (left <= 0) {
				return -1;
			}
			int b = super.read();
			if (b >= 0) {
				left--;
			}
			return b;
		}

		@Override
		public int read(byte[] buf, int off, int len) throws IOException {
			if (left <= 0) {
				return -1;
			}
			int n = super.read(buf, off, (int) Math.min(len, left));
			if (n > 0) {
				left -= n;
			}
			return n;
		}
	}
}
