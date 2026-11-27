/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.yaml;

/**
 * The YAML (or value) is outside the subset that {@link RubyYaml} reads and writes exactly
 * like Psych. Callers keep the stored text and do not update the row (DESIGN.md 4.3).
 */
public class UnsupportedYamlException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public UnsupportedYamlException(String message) {
		super(message);
	}
}
