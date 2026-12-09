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

import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.web.AppContext;
import org.tamacat.tickets.web.WebSession;
import org.tamacat.tickets.web.api.ApiSupport;

/**
 * Authentication. Every request except the public paths needs a signed-in, active user. The
 * user is read again from Redmine's {@code users} table on each request (a user locked in
 * Redmine is signed out at once) and stored as a request attribute.
 * <p>
 * A user who must change the password ({@code must_change_passwd}, or older than
 * {@code password_max_age}) can reach only the password page and its API (signing out and the
 * language are public). Anonymous access to public projects comes with the permission model (T-101).
 */
public class AuthFilter extends HttpFilter {

	private static final long serialVersionUID = 1L;

	static final Set<String> PASSWORD_CHANGE_ALLOWED = Set.of("/my/password", "/api/my/password");
	/** check_twofa_activation: only setting up two-factor authentication (T-305) */
	static final Set<String> TWOFA_ACTIVATION_ALLOWED = Set.of("/my/twofa", "/api/my/twofa", "/api/my/twofa/activate/init",
			"/api/my/twofa/activate");

	@Override
	protected void doFilter(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
			throws IOException, ServletException {
		String path = Paths.path(req);
		if (Paths.isPublic(path)) {
			chain.doFilter(req, res);
			return;
		}
		Long userId = WebSession.userId(req.getSession(false));
		UserAccount user = null;
		if (userId != null) {
			user = AppContext.of(getServletContext()).users().findById(userId).filter(UserAccount::active)
					.filter(u -> !WebSession.credentialsChanged(req, u)).orElse(null);
			if (user == null) {
				WebSession.logout(req);
			}
		}
		if (user == null) {
			deny(req, res, path, HttpServletResponse.SC_UNAUTHORIZED, "error.unauthenticated", loginWithBackUrl(req, path));
			return;
		}
		req.setAttribute(WebSession.CURRENT_USER, user);
		if (AppContext.of(getServletContext()).passwords().mustChange(user) && !PASSWORD_CHANGE_ALLOWED.contains(path)) {
			deny(req, res, path, HttpServletResponse.SC_FORBIDDEN, "error.passwordChangeRequired", "/my/password");
			return;
		}
		if (WebSession.mustActivateTwofa(req)) {
			if (!AppContext.of(getServletContext()).twofa().mustActivate(user)) {
				WebSession.setMustActivateTwofa(req, false); // done (or no longer required)
			} else if (!TWOFA_ACTIVATION_ALLOWED.contains(path)) {
				deny(req, res, path, HttpServletResponse.SC_FORBIDDEN, "error.twofaActivationRequired", "/my/twofa");
				return;
			}
		}
		chain.doFilter(req, res);
	}

	/**
	 * The sign-in page, with Redmine's {@code back_url} for a page asked for with GET: after
	 * signing in, the page is shown (the sign-in page accepts only a path of this application).
	 */
	static String loginWithBackUrl(HttpServletRequest req, String path) {
		if (!"GET".equals(req.getMethod()) || path.isEmpty() || path.equals("/")) {
			return "/login";
		}
		String back = req.getContextPath() + path + (req.getQueryString() == null ? "" : "?" + req.getQueryString());
		return "/login?back_url=" + java.net.URLEncoder.encode(back, java.nio.charset.StandardCharsets.UTF_8);
	}

	private static void deny(HttpServletRequest req, HttpServletResponse res, String path, int status, String key,
			String redirect) throws IOException {
		if (Paths.isApi(path)) {
			ApiSupport.error(res, status, key);
		} else {
			res.sendRedirect(req.getContextPath() + redirect);
		}
	}
}
