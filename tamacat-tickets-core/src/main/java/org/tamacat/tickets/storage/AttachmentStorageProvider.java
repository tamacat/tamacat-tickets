/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.storage;

import java.util.ServiceLoader;

import org.tamacat.tickets.config.AppConfig;

/**
 * Creates a storage from the configuration ({@code attachment.storage}, env
 * {@code TTKT_ATTACHMENT_STORAGE}, default "local"). Listed in
 * {@code META-INF/services/org.tamacat.tickets.storage.AttachmentStorageProvider}.
 */
public interface AttachmentStorageProvider {

	String id();

	AttachmentStorage create(AppConfig config);

	/** The configured storage. */
	static AttachmentStorage load(AppConfig config) {
		String id = config.get("attachment.storage", "local").strip();
		for (AttachmentStorageProvider p : ServiceLoader.load(AttachmentStorageProvider.class)) {
			if (p.id().equalsIgnoreCase(id)) {
				return p.create(config);
			}
		}
		throw new IllegalStateException("Unknown attachment storage: " + id);
	}
}
