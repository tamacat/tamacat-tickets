/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.filter;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.web.AppContext;
import org.tamacat.tickets.web.WebSession;

/**
 * Binds the request to the stateless session (signed cookies, T-407, see SessionTokens). Runs
 * before the REST, CSRF and authentication filters. The cookies are only read when used, so static
 * files cost nothing.
 */
public class SessionFilter extends HttpFilter {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doFilter(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws IOException, ServletException {
		AppContext app = AppContext.of(getServletContext());
		WebSession.bind(req, res, app.sessions(), app.clock().instant().getEpochSecond());
		chain.doFilter(req, res);
	}
}
