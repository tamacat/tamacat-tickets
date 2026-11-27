/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.yaml;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A hash of a Ruby subclass of Hash, written with a tag:
 * {@code !ruby/hash:ActiveSupport::HashWithIndifferentAccess}. A plain Hash is a
 * {@link LinkedHashMap}. The class name is kept so that the value is written back the same way.
 */
public final class RubyHash extends LinkedHashMap<Object, Object> {

	private static final long serialVersionUID = 1L;

	public static final String HASH_WITH_INDIFFERENT_ACCESS = "ActiveSupport::HashWithIndifferentAccess";

	private final String className;

	public RubyHash(String className) {
		this.className = Objects.requireNonNull(className, "className");
	}

	public RubyHash(String className, Map<?, ?> entries) {
		this(className);
		putAll(entries);
	}

	public String className() {
		return className;
	}

	@Override
	public boolean equals(Object o) {
		return o instanceof RubyHash h && h.className.equals(className) && super.equals(o);
	}

	@Override
	public int hashCode() {
		return 31 * className.hashCode() + super.hashCode();
	}
}
