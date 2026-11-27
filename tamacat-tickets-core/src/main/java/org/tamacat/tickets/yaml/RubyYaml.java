/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.yaml;

import java.util.Objects;

/**
 * Reads and writes the YAML that Redmine (Ruby's Psych) stores in serialized columns
 * ({@code roles.permissions}, {@code queries.filters}, {@code user_preferences.others},
 * {@code settings.value}, ...; DESIGN.md 4.3, COMPATIBILITY.md 4).
 * <p>
 * Values: {@code String}, {@code Long} ({@code Integer} is accepted when writing),
 * {@code Boolean}, {@code null}, {@link RubySymbol}, {@code List} and {@code Map} (insertion
 * order kept; {@link RubyHash} for a tagged Hash subclass such as HashWithIndifferentAccess).
 * <p>
 * {@link #dump(Object)} writes the same text as {@code Psych.dump}, so Redmine reads it and the
 * golden comparison with Redmine shows no difference. {@link #load(String)} gives Psych's
 * meaning of the text. Anything outside the subset raises {@link UnsupportedYamlException};
 * then keep the stored text and do not write the row.
 */
public final class RubyYaml {

	private RubyYaml() {
	}

	public static Object load(String yaml) {
		return YamlParser.parse(Objects.requireNonNull(yaml, "yaml"));
	}

	public static String dump(Object value) {
		return YamlEmitter.dump(value);
	}
}
