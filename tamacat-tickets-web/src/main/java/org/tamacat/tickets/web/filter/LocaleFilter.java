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

import org.tamacat.tickets.web.WebSession;

/**
 * Decides the UI language of the request ({@link WebSession#resolveLocale}) and keeps it as a
 * request attribute. Runs after AuthFilter, so the user's {@code users.language} is known.
 */
public class LocaleFilter extends HttpFilter {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doFilter(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
			throws IOException, ServletException {
		req.setAttribute(WebSession.REQUEST_LOCALE, WebSession.resolveLocale(req));
		chain.doFilter(req, res);
	}
}
