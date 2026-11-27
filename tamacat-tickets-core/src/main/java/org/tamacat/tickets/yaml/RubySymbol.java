/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.yaml;

import java.util.Objects;

/** A Ruby symbol, written {@code :name} in YAML ({@code :view_issues}, {@code :operator}). */
public record RubySymbol(String name) {

	public RubySymbol {
		Objects.requireNonNull(name, "name");
	}

	public static RubySymbol of(String name) {
		return new RubySymbol(name);
	}

	@Override
	public String toString() {
		return ":" + name;
	}
}
