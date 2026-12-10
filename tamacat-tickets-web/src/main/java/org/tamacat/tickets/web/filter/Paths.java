/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.filter;

import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;

/** Request paths shared by the filters. */
final class Paths {

	/** Reachable without signing in (logout and the language change only touch the session). */
	static final Set<String> PUBLIC = Set.of("/login", "/api/login", "/api/login/twofa", "/api/login/passkey", "/api/login/passkey/options",
			"/api/login/twofa/passkey", "/api/login/twofa/passkey/options", "/api/logout", "/api/session/locale", "/health",
			"/favicon.ico", "/account/lost_password", "/account/register", "/account/activate", "/api/account/lost_password",
			"/api/account/recovery", "/api/account/register", "/api/account/activation_email");

	/** Methods that do not change state. */
	static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

	private Paths() {
	}

	/** The path inside the application ("/tickets/issues/1" gives "/issues/1"). */
	static String path(HttpServletRequest req) {
		return req.getRequestURI().substring(req.getContextPath().length());
	}

	static boolean isPublic(String path) {
		return PUBLIC.contains(path) || path.startsWith("/static/");
	}

	static boolean isApi(String path) {
		return path.startsWith("/api/");
	}
}
