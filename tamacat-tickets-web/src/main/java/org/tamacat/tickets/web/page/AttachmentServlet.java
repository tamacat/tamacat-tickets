/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.page;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.attachment.AttachmentPreviewService;
import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.web.AppContext;
import org.tamacat.tickets.web.WebSession;

/**
 * Attachments at Redmine's URLs, so links in issue texts keep working:
 * {@code /attachments/download/{id}[/{filename}]} sends the file (T-108; only a PDF inline, as
 * Redmine's {@code disposition}; the ETag is the digest), {@code /attachments/{id}[/{filename}]}
 * is the preview page and {@code /attachments/thumbnail/{id}[/{size}]} the thumbnail (T-211).
 */
@WebServlet(urlPatterns = { "/attachments/*" })
public class AttachmentServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String info = req.getPathInfo() == null ? "" : req.getPathInfo();
		String[] seg = info.replaceFirst("^/", "").split("/");
		boolean thumbnail = seg.length > 1 && seg[0].equals("thumbnail");
		boolean download = seg.length > 1 && seg[0].equals("download");
		String idPart = download || thumbnail ? seg[1] : seg[0];
		// Redmine's routes: thumbnail/{id}(/{size}) where size is \d*|full
		if (!idPart.matches("\\d{1,18}") || (thumbnail && (seg.length > 3 || (seg.length == 3 && !seg[2].matches("\\d*|full"))))) {
			res.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		}
		AppContext app = AppContext.of(getServletContext());
		long id = Long.parseLong(idPart);
		if (!download && !thumbnail) {
			preview(req, res, app, id);
			return;
		}
		AttachmentService.Download d;
		try {
			if (download) {
				// the s3 storage may send the file itself: a presigned URL, after the same checks
				java.util.Optional<java.net.URI> location = app.attachments().downloadLocation(id, WebSession.currentUser(req),
						AttachmentServlet::disposition);
				app.attachments().countDownload(id); // after the checks
				if (location.isPresent()) {
					res.setHeader("Cache-Control", "no-store");
					res.sendRedirect(location.get().toString());
					return;
				}
			}
			d = app.attachments().download(id, WebSession.currentUser(req));
		} catch (NotFoundException e) {
			res.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		} catch (ForbiddenException e) {
			res.sendError(HttpServletResponse.SC_FORBIDDEN);
			return;
		}
		if (thumbnail) {
			d.content().close();
			thumbnail(req, res, app, d.attachment(), seg.length == 3 ? seg[2] : null);
			return;
		}
		try (InputStream in = d.content()) {
			String etag = "\"" + d.attachment().digest() + "\"";
			res.setHeader("ETag", etag);
			res.setHeader("Cache-Control", "private");
			if (etag.equals(req.getHeader("If-None-Match"))) {
				res.setStatus(HttpServletResponse.SC_NOT_MODIFIED);
				return;
			}
			res.setContentType(d.contentType());
			res.setContentLengthLong(d.attachment().filesize());
			res.setHeader("X-Content-Type-Options", "nosniff");
			res.setHeader("Content-Disposition", disposition(d.inline() ? "inline" : "attachment", d.attachment().filename()));
			try (OutputStream out = res.getOutputStream()) {
				in.transferTo(out);
			}
		}
	}

	private static String disposition(String type, String name) {
		String ascii = name.replaceAll("[^\\x20-\\x7e]|[\"\\\\]", "_");
		return type + "; filename=\"" + ascii + "\"; filename*=UTF-8''" + URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
	}

	/** The preview page: 404 / 403 as Redmine's show, else the page shell titled with the file name. */
	private void preview(HttpServletRequest req, HttpServletResponse res, AppContext app, long id) throws IOException {
		String title;
		try {
			title = new AttachmentPreviewService(app.db(), app.settings(), app.attachments()).preview(id, WebSession.currentUser(req))
					.attachment().filename();
		} catch (NotFoundException e) {
			res.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		} catch (ForbiddenException e) {
			res.sendError(HttpServletResponse.SC_FORBIDDEN);
			return;
		}
		try {
			PageServlet.render(req, res, getServletContext(), "/attachments/*", title);
		} catch (ServletException e) {
			throw new IOException(e);
		}
	}

	/**
	 * AttachmentsController#thumbnail: 404 when no thumbnail can be made; sent as an attachment
	 * with the file's name, like Redmine (an {@code <img>} shows it all the same).
	 */
	private static void thumbnail(HttpServletRequest req, HttpServletResponse res, AppContext app, AttachmentService.Attachment a, String size)
			throws IOException {
		var t = app.attachments().thumbnails().thumbnail(a, size);
		if (t.isEmpty()) {
			res.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		}
		String etag = "\"" + t.get().file().getFileName() + "\"";
		res.setHeader("ETag", etag);
		res.setHeader("Cache-Control", "private");
		if (etag.equals(req.getHeader("If-None-Match"))) {
			res.setStatus(HttpServletResponse.SC_NOT_MODIFIED);
			return;
		}
		res.setContentType(t.get().contentType());
		res.setContentLengthLong(Files.size(t.get().file()));
		res.setHeader("X-Content-Type-Options", "nosniff");
		res.setHeader("Content-Disposition", disposition("attachment", a.filename()));
		try (OutputStream out = res.getOutputStream()) {
			Files.copy(t.get().file(), out);
		}
	}
}
