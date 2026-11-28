/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.issue.edit.JournalService;

/**
 * Editing notes (T-107): {@code PUT /api/journals/{id}} {"notes": "...", "privateNotes": true}.
 * A value left out is unchanged. 404 when the journal is not visible, 403 when not editable.
 */
@WebServlet(urlPatterns = { "/api/journals/*" })
public class JournalsApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	/** Notes may be long: 1 MiB of JSON. */
	private static final long MAX_BODY = 1024 * 1024;

	@Override
	protected void doPut(HttpServletRequest req, HttpServletResponse res) throws IOException {
		var user = user(req);
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getPathInfo());
		}
		long id = id(seg[0]);
		JsonObject body = ApiSupport.readObject(req, MAX_BODY);
		String notes = body.containsKey("notes") && !body.isNull("notes") ? body.getString("notes") : null;
		Boolean privateNotes = body.containsKey("privateNotes") && !body.isNull("privateNotes") ? body.getBoolean("privateNotes") : null;
		new JournalService(app().db(), app().clock()).update(id, user, notes, privateNotes);
		ApiSupport.ok(res, Json.createObjectBuilder().add("id", id).build());
	}
}
