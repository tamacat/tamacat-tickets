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

import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.web.WebSession;

/**
 * Session-only APIs (they do not write to Redmine's tables, so they work in read-only mode):
 * <pre>
 * POST /api/logout              signs out, in every browser of the user (T-407: the session key is replaced)
 * PUT  /api/session/locale      {"locale":"ja"} the UI language of this session
 * </pre>
 * Signing in ({@code POST /api/login}) comes with T-009.
 */
@WebServlet(urlPatterns = { "/api/logout", "/api/session/locale" })
public class SessionApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		if (!req.getServletPath().equals("/api/logout")) {
			res.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
			return;
		}
		// a public path: the user of a valid session token (AuthFilter does not run)
		Long userId = WebSession.userId(req);
		if (userId != null) {
			org.tamacat.tickets.audit.AuditEvents.add(org.tamacat.tickets.audit.AuditLog.AUTH, "logout", "user", userId, null);
			// every token of the user stops being valid, on every node (not without the extension tables)
			app().sessions().keys().replace(userId);
		}
		WebSession.logout(req);
		ApiSupport.ok(res, Json.createObjectBuilder().build());
	}

	@Override
	protected void doPut(HttpServletRequest req, HttpServletResponse res) throws IOException {
		if (!req.getServletPath().equals("/api/session/locale")) {
			res.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
			return;
		}
		JsonObject body = ApiSupport.readObject(req);
		String locale = ApiSupport.str(body, "locale");
		if (locale == null || !WebSession.LOCALES.contains(locale)) {
			throw ValidationException.of("locale", "error.locale");
		}
		WebSession.setLocale(req, locale);
		ApiSupport.ok(res, Json.createObjectBuilder().add("locale", locale).build());
	}
}
