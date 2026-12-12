/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.common;

/**
 * A value from a request for a log message: control characters (line breaks among them) become
 * "_", so that a value cannot start a forged log line (CWE-117).
 */
public final class LogText {

	private LogText() {
	}

	/** The value with every character outside the printable ones replaced by "_"; null as "null". */
	public static String of(Object value) {
		return String.valueOf(value).replaceAll("[^\\x20-\\x7e\\u00a0-\\uffff\\x{10000}-\\x{10ffff}]", "_");
	}
}
