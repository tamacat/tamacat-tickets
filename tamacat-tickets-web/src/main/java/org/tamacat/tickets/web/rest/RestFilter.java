/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.tickets.user.LoginService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.web.AppContext;
import org.tamacat.tickets.web.WebSession;

/**
 * The Redmine-compatible REST API (DESIGN.md 5.9): requests whose path is one of the API's
 * resources with the {@code .json} format ({@code /issues.json}, {@code /issues/1.json}, ...).
 * <p>
 * As Redmine's {@code find_current_user} for an API request, the session cookie is not used:
 * the user is the one of the API key ({@code X-Redmine-API-Key} or the {@code key} parameter),
 * or of HTTP Basic (login and password, or the API key as the login), and an administrator may
 * act as another user with {@code X-Redmine-Switch-User}. Nothing is read from or written to the
 * session, so these requests need no CSRF token (the filter comes before CsrfFilter).
 * <ul>
 * <li>{@code rest_api_enabled} off: 403</li>
 * <li>no user: 401 ({@code WWW-Authenticate: Basic realm="Redmine API"} when no key was given)</li>
 * <li>Basic with the password of a user with two-factor authentication: 401</li>
 * <li>Basic for a user who must change the password: 403</li>
 * <li>an unknown or inactive user in {@code X-Redmine-Switch-User}: 412</li>
 * </ul>
 * Anonymous access ({@code login_required} off) is not supported, as on the screens.
 */
public class RestFilter extends HttpFilter {

	private static final long serialVersionUID = 1L;
	private static final Logger LOG = LoggerFactory.getLogger(RestFilter.class);

	@Override
	protected void doFilter(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
			throws IOException, ServletException {
		String path = req.getRequestURI().substring(req.getContextPath().length());
		RestApi.Route route = RestApi.match(req.getMethod(), path);
		if (route == null) {
			chain.doFilter(req, res);
			return;
		}
		if (route == RestApi.NO_ROUTE) {
			res.setStatus(HttpServletResponse.SC_NOT_FOUND);
			return;
		}
		AppContext app = AppContext.of(getServletContext());
		res.setHeader("Cache-Control", "no-store");
		if (app.settings().getInt("rest_api_enabled", 0) != 1) {
			res.setStatus(HttpServletResponse.SC_FORBIDDEN);
			return;
		}
		UserAccount user;
		try {
			user = authenticate(req, app);
		} catch (RestStatus s) {
			res.setStatus(s.status);
			return;
		}
		if (user == null) {
			res.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
			if (apiKey(req) == null) {
				res.setHeader("WWW-Authenticate", "Basic realm=\"Redmine API\"");
			}
			return;
		}
		req.setAttribute(WebSession.CURRENT_USER, user);
		RestApi.handle(route, new Rest(req, res, app, user));
	}

	/** {@code api_key_from_request}: the {@code key} parameter, else the header. */
	static String apiKey(HttpServletRequest req) {
		String key = req.getParameter("key");
		if (key != null && !key.isBlank()) {
			return key;
		}
		String header = req.getHeader("X-Redmine-API-Key");
		return header != null && !header.isBlank() ? header : null;
	}

	static UserAccount authenticate(HttpServletRequest req, AppContext app) {
		UserAccount user = null;
		String key = apiKey(req);
		String authorization = req.getHeader("Authorization");
		if (key != null) {
			user = app.users().findByApiKey(key).orElse(null);
		} else if (authorization != null && authorization.regionMatches(true, 0, "Basic ", 0, 6)) {
			user = basic(req, app, authorization.substring(6).strip());
		}
		String switchTo = req.getHeader("X-Redmine-Switch-User");
		if (user != null && user.admin() && switchTo != null && !switchTo.isEmpty()) {
			Optional<UserAccount> su = app.users().findByLogin(switchTo).filter(UserAccount::active);
			if (su.isEmpty()) {
				throw new RestStatus(HttpServletResponse.SC_PRECONDITION_FAILED);
			}
			LOG.info("User switched by: {} (id={})", user.login(), user.id());
			user = su.get();
		}
		return user;
	}

	/** HTTP Basic: the login and password, else the API key as the login (any password). */
	private static UserAccount basic(HttpServletRequest req, AppContext app, String encoded) {
		String decoded;
		try {
			decoded = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
		} catch (IllegalArgumentException e) {
			return null;
		}
		int colon = decoded.indexOf(':');
		String login = colon < 0 ? decoded : decoded.substring(0, colon);
		String password = colon < 0 ? "" : decoded.substring(colon + 1);
		UserAccount user = null;
		LoginService.Result result = app.login().authenticate(login, password, WebSession.clientIp(req));
		if (result instanceof LoginService.Result.TwofaRequired) {
			// "HTTP Basic authentication is not allowed. Use API key instead"
			throw new RestStatus(HttpServletResponse.SC_UNAUTHORIZED);
		}
		if (result instanceof LoginService.Result.Success s) {
			user = s.user();
		}
		if (user == null) {
			user = app.users().findByApiKey(login).orElse(null);
		}
		if (user != null && app.passwords().mustChange(user)) {
			throw new RestStatus(HttpServletResponse.SC_FORBIDDEN); // "You must change your password"
		}
		return user;
	}
}
