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

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.web.AppContext;
import org.tamacat.tickets.web.WebSession;

/**
 * Attachment downloads at Redmine's URLs (T-108), so links in issue texts keep working:
 * {@code /attachments/download/{id}[/{filename}]} sends the file;
 * {@code /attachments/{id}[/{filename}]} (Redmine's preview page) sends it too for now.
 * Only a PDF is sent inline (Redmine's {@code disposition}); the ETag is the digest.
 */
@WebServlet(urlPatterns = { "/attachments/*" })
public class AttachmentServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String info = req.getPathInfo() == null ? "" : req.getPathInfo();
		String[] seg = info.replaceFirst("^/", "").split("/");
		// /attachments/thumbnail/{id}[/{size}] ({{thumbnail}}): the image itself until thumbnails are made (T-211)
		boolean thumbnail = seg.length > 1 && seg[0].equals("thumbnail");
		String idPart = seg.length > 1 && (seg[0].equals("download") || thumbnail) ? seg[1] : seg[0];
		if (!idPart.matches("\\d{1,18}")) {
			res.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		}
		AppContext app = AppContext.of(getServletContext());
		AttachmentService.Download d;
		try {
			d = app.attachments().download(Long.parseLong(idPart), WebSession.currentUser(req));
		} catch (NotFoundException e) {
			res.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		} catch (ForbiddenException e) {
			res.sendError(HttpServletResponse.SC_FORBIDDEN);
			return;
		}
		if (thumbnail && !d.contentType().startsWith("image/")) {
			d.content().close();
			res.sendError(HttpServletResponse.SC_NOT_FOUND);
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
			String name = d.attachment().filename();
			String ascii = name.replaceAll("[^\\x20-\\x7e]|[\"\\\\]", "_");
			res.setHeader("Content-Disposition", (d.inline() ? "inline" : "attachment") + "; filename=\"" + ascii + "\"; filename*=UTF-8''"
					+ URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"));
			try (OutputStream out = res.getOutputStream()) {
				in.transferTo(out);
			}
		}
	}
}
