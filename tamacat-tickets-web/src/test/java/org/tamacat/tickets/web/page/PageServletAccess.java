/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.page;

/** Test access to package-private helpers. */
public final class PageServletAccess {
	private PageServletAccess() {
	}

	public static String scriptSafe(String json) {
		return PageServlet.scriptSafe(json);
	}
}
