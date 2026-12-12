/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

import jakarta.json.Json;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.common.NotFoundException;

/**
 * Attachments (T-108), Redmine's two steps:
 * <pre>
 * POST   /api/uploads?filename=a.txt&amp;content_type=text/plain   (body: application/octet-stream)
 *        201 {"id", "token"}: give the token in issue[uploads] when saving the issue
 * GET    /api/attachments/{id}       the preview page (T-211): the view, the text, the container and its files
 * DELETE /api/attachments/{id}
 * </pre>
 * Downloads are {@code /attachments/download/{id}/{filename}}, thumbnails
 * {@code /attachments/thumbnail/{id}/{size}} (AttachmentServlet).
 */
@WebServlet(urlPatterns = { "/api/uploads", "/api/attachments/*" })
public class AttachmentsApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		var user = user(req);
		if (!req.getServletPath().equals("/api/uploads") || segments(req).length > 0) {
			throw new NotFoundException(req.getRequestURI());
		}
		String ct = req.getContentType();
		if (ct == null || !ct.toLowerCase(Locale.ROOT).startsWith("application/octet-stream")) {
			// Redmine answers 406 so that clients set this type (no form parsing of the body)
			res.sendError(HttpServletResponse.SC_NOT_ACCEPTABLE);
			return;
		}
		AttachmentService attachments = app().attachments();
		long max = attachments.maxSizeBytes();
		if (req.getContentLengthLong() > max) {
			throw org.tamacat.tickets.common.ValidationException.of("base", "error.attachment.tooBig");
		}
		AttachmentService.Attachment a;
		try (InputStream in = new Limited(req.getInputStream(), max + 1)) {
			a = attachments.upload(user, req.getParameter("filename"), req.getParameter("content_type"), in);
		}
		ApiSupport.write(res, HttpServletResponse.SC_CREATED, Json.createObjectBuilder().add("id", a.id()).add("token", a.token())
				.add("filename", a.filename()).add("filesize", a.filesize()).build());
	}

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		var user = user(req);
		String[] seg = segments(req);
		if (!req.getServletPath().equals("/api/attachments") || seg.length != 1) {
			throw new NotFoundException(req.getRequestURI());
		}
		var preview = new org.tamacat.tickets.attachment.AttachmentPreviewService(app().db(), app().settings(), app().attachments())
				.preview(id(seg[0]), user);
		var a = preview.attachment();
		var o = Json.createObjectBuilder().add("id", a.id()).add("filename", a.filename()).add("filesize", a.filesize());
		ApiSupport.addNullable(o, "contentType", a.contentType());
		ApiSupport.addNullable(o, "description", a.description());
		ApiSupport.addNullable(o, "author", preview.authorName());
		o.add("authorId", a.authorId());
		ApiSupport.addInstant(o, "createdOn", a.createdOn());
		var b = Json.createObjectBuilder().add("attachment", o).add("view", preview.view().id()).add("thumbnail", preview.thumbnailable());
		if (preview.text() != null) {
			b.add("text", preview.text());
			String name = a.filename();
			boolean md = org.tamacat.tickets.attachment.AttachmentKinds.markdown(name);
			if (preview.view() == org.tamacat.tickets.attachment.AttachmentKinds.View.TEXT
					&& (md || org.tamacat.tickets.attachment.AttachmentKinds.textile(name))) {
				// render_file_content: Markdown and Textile files are shown formatted
				var c = preview.container();
				var fctx = new org.tamacat.tickets.format.FormatContext(app().access(user), user, c == null ? null : c.projectId(),
						java.util.List.of(), req.getContextPath()).withLocale(org.tamacat.tickets.web.WebSession.locale(req));
				b.add("html", new org.tamacat.tickets.format.TextFormatter(app().db(), app().settings())
						.markupOnly(md ? "common_mark" : "textile", preview.text(), fctx));
			}
		}
		var c = preview.container();
		if (c != null) {
			String path = c.type().equals("Issue") ? "/issues/" + c.id() : c.type().equals("News") ? "/news/" + c.id()
					: c.type().equals("Message") || c.type().equals("Document") || c.type().equals("Project") || c.type().equals("Version")
							? c.wikiTitle()
					: "/projects/" + c.projectIdentifier() + "/wiki/" + java.net.URLEncoder.encode(c.wikiTitle(), java.nio.charset.StandardCharsets.UTF_8)
							.replace("+", "%20");
			b.add("container", Json.createObjectBuilder().add("type", c.type()).add("id", c.id()).add("label", c.label()).add("path", path));
		} else {
			b.addNull("container");
		}
		var siblings = Json.createArrayBuilder();
		preview.siblings().forEach(s -> siblings.add(Json.createObjectBuilder().add("id", s.id()).add("filename", s.filename())));
		b.add("siblings", siblings);
		ApiSupport.ok(res, b.build());
	}

	@Override
	protected void doDelete(HttpServletRequest req, HttpServletResponse res) throws IOException {
		var user = user(req);
		String[] seg = segments(req);
		if (!req.getServletPath().equals("/api/attachments") || seg.length != 1) {
			throw new NotFoundException(req.getRequestURI());
		}
		long id = id(seg[0]);
		var a = app().attachments().find(id).orElseThrow(() -> new NotFoundException("attachment " + id));
		if (("Project".equals(a.containerType()) || "Version".equals(a.containerType())) && a.containerId() != null) {
			new org.tamacat.tickets.file.FileService(app().db(), app().attachments()).deleteAttachment(id, user, app().access(user));
		} else if ("Document".equals(a.containerType()) && a.containerId() != null) {
			new org.tamacat.tickets.document.DocumentService(app().db(), app().clock(), app().attachments()).deleteAttachment(id, user,
					app().access(user));
		} else if ("Message".equals(a.containerType()) && a.containerId() != null) {
			new org.tamacat.tickets.board.MessageService(app().db(), app().clock(), app().attachments()).deleteAttachment(id, user,
					app().access(user));
		} else if ("News".equals(a.containerType()) && a.containerId() != null) {
			new org.tamacat.tickets.news.NewsService(app().db(), app().clock(), app().attachments()).deleteAttachment(id, user, app().access(user));
		} else if ("WikiPage".equals(a.containerType()) && a.containerId() != null) {
			new org.tamacat.tickets.wiki.WikiEditService(app().db(), app().settings(), app().clock(), app().attachments())
					.deleteAttachment(id, user);
		} else {
			app().issueEdit().deleteAttachment(id, user);
		}
		ApiSupport.ok(res, Json.createObjectBuilder().add("id", id(seg[0])).build());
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
		public int read(byte[] b, int off, int len) throws IOException {
			if (left <= 0) {
				return -1;
			}
			int n = super.read(b, off, (int) Math.min(len, left));
			if (n > 0) {
				left -= n;
			}
			return n;
		}
	}
}
