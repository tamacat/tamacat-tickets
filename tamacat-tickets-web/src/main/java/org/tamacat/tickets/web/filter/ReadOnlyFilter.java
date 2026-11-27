/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.filter;

import java.io.IOException;
import java.util.Set;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.web.AppContext;
import org.tamacat.tickets.web.api.ApiSupport;

/**
 * Read-only mode (DESIGN.md 4.2): when the database has migrations unknown to Redmine 7.0.3,
 * state-changing requests are answered 503 {@code error.readOnly}. Signing in and out and the
 * language choice change only the session, so they stay available. The services check again
 * ({@code RedmineDatabase#requireWritable}), and on MySQL the connections are read-only too.
 */
public class ReadOnlyFilter extends HttpFilter {

	private static final long serialVersionUID = 1L;

	/** Requests that do not write to the database. */
	static final Set<String> SESSION_ONLY = Set.of("/api/login", "/api/logout", "/api/session/locale");

	@Override
	protected void doFilter(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
			throws IOException, ServletException {
		if (!Paths.SAFE_METHODS.contains(req.getMethod()) && !SESSION_ONLY.contains(Paths.path(req))
				&& !AppContext.of(getServletContext()).redmine().writable()) {
			ApiSupport.error(res, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "error.readOnly");
			return;
		}
		chain.doFilter(req, res);
	}
}
