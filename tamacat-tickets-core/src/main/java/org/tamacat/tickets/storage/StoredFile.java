/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.storage;

/** A stored file: where it is, its size and SHA-256 (hex, Redmine's {@code digest}). */
public record StoredFile(String diskDirectory, String diskFilename, long size, String sha256) {
}
