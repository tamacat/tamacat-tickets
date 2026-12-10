/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.authsource;

/** Redmine's AuthSourceException: the LDAP server cannot be reached (or did not answer in time). */
public class AuthSourceException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public AuthSourceException(String message, Throwable cause) {
		super(message, cause);
	}

	public AuthSourceException(String message) {
		super(message);
	}
}
