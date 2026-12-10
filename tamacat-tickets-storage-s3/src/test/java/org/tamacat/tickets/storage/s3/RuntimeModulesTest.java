/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.storage.s3;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * The runtime of tamacat-httpd 1.7 is a jlink image with java.base, java.xml, java.sql, java.naming,
 * java.desktop and a few more, but not java.net.http: the storage must not use it.
 */
class RuntimeModulesTest {

	@Test
	void noJavaNetHttp() throws Exception {
		List<Path> sources;
		try (Stream<Path> s = Files.walk(Path.of("src/main/java"))) {
			sources = s.filter(p -> p.toString().endsWith(".java")).toList();
		}
		assertTrue(!sources.isEmpty());
		for (Path p : sources) {
			assertTrue(!Files.readString(p).matches("(?s).*import\\s+java\\.net\\.http.*"), p + " uses java.net.http, which the runtime image does not have");
		}
	}
}
