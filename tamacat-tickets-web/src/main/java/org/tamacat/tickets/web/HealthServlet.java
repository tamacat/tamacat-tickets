/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web;

import java.io.IOException;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.PreparedSql;

/**
 * {@code GET /health} (DESIGN.md 7): 200 {@code {"status":"UP","readOnly":false}} when the
 * database answers, otherwise 503 {@code {"status":"DOWN"}}. Nothing more is exposed without
 * signing in; the schema differences and storage status come on the admin status page (T-307).
 */
@WebServlet(urlPatterns = "/health")
public class HealthServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;
	private static final Logger LOG = LoggerFactory.getLogger(HealthServlet.class);

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		JsonObject body;
		try {
			AppContext app = AppContext.of(getServletContext());
			boolean up = app.db().queryOne(PreparedSql.of("select 1"), r -> r.getInt(1)).orElse(0) == 1;
			body = up ? Json.createObjectBuilder().add("status", "UP").add("readOnly", !app.redmine().writable()).build()
					: null;
		} catch (RuntimeException e) {
			LOG.warn("health check failed: {}", e.toString());
			body = null;
		}
		res.setStatus(body != null ? HttpServletResponse.SC_OK : HttpServletResponse.SC_SERVICE_UNAVAILABLE);
		res.setContentType("application/json");
		res.setCharacterEncoding("UTF-8");
		res.setHeader("Cache-Control", "no-store");
		res.getWriter().write((body != null ? body : Json.createObjectBuilder().add("status", "DOWN").build()).toString());
	}
}
