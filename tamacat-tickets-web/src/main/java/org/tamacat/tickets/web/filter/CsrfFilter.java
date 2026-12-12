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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.tickets.common.LogText;
import org.tamacat.tickets.web.WebSession;
import org.tamacat.tickets.web.api.ApiSupport;

/**
 * CSRF protection (synchronizer token, DESIGN.md 6): every state-changing request must send the
 * session's token in the {@code X-CSRF-Token} header, including the sign-in request (login CSRF;
 * the login page gets a token in its anonymous session). The session cookie is SameSite=Lax,
 * which keeps it off cross-site POSTs as a second line of defense.
 * <p>
 * The Redmine-compatible REST API ({@code .json}, RestFilter) comes before this filter: it never
 * uses the session cookie (API key or HTTP Basic only), as Redmine, so it needs no token.
 */
public class CsrfFilter extends HttpFilter {

	private static final long serialVersionUID = 1L;
	private static final Logger LOG = LoggerFactory.getLogger(CsrfFilter.class);
	public static final String HEADER = "X-CSRF-Token";

	@Override
	protected void doFilter(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
			throws IOException, ServletException {
		if (!Paths.SAFE_METHODS.contains(req.getMethod()) && !WebSession.csrfMatches(req, req.getHeader(HEADER))) {
			LOG.warn("CSRF token mismatch: {} {} from {}", LogText.of(req.getMethod()), LogText.of(req.getRequestURI()), LogText.of(WebSession.clientIp(req)));
			ApiSupport.error(res, HttpServletResponse.SC_FORBIDDEN, "error.csrf");
			return;
		}
		chain.doFilter(req, res);
	}
}
