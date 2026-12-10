/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

/**
 * A REST API answer without a body ({@code head :status} in Redmine): 401, 403, 404, 412, 422 ...
 */
final class RestStatus extends RuntimeException {

	private static final long serialVersionUID = 1L;

	final int status;

	RestStatus(int status) {
		super(null, null, false, false);
		this.status = status;
	}

	static RestStatus notFound() {
		return new RestStatus(404);
	}

	static RestStatus forbidden() {
		return new RestStatus(403);
	}
}
