/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.storage;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * Where attachment contents live (DESIGN.md 5.6). Files are addressed as Redmine does:
 * {@code attachments.disk_directory} ("YYYY/MM") and {@code disk_filename}
 * ("yyMMddHHmmss_name"), so Redmine and tamacat-tickets can share the same files.
 * Implementations are found with {@link java.util.ServiceLoader} through {@link AttachmentStorageProvider}.
 */
public interface AttachmentStorage {

	/** "local", "s3", ... */
	String id();

	/**
	 * Stores a new file under a name nobody uses yet; {@code localNow} is the server's local time
	 * (Redmine names files with {@code DateTime.now}).
	 */
	StoredFile store(String filename, LocalDateTime localNow, InputStream in) throws IOException;

	InputStream open(String diskDirectory, String diskFilename) throws IOException;

	void delete(String diskDirectory, String diskFilename) throws IOException;

	boolean exists(String diskDirectory, String diskFilename);

	/** Where the files are and whether they can be written, for the administrator's status page (T-307). */
	record Status(String location, boolean writable, String error) {
	}

	/** The status of the storage (a write test where it is cheap). */
	default Status status() {
		return new Status(id(), true, null);
	}

	/**
	 * A URL the client may download from directly, when the storage offers one (and is set up to):
	 * the answer has {@code contentType} and {@code contentDisposition}. The application checks the
	 * permissions first; the URL is valid for a short time.
	 */
	default Optional<URI> presignedDownload(String diskDirectory, String diskFilename, String contentType, String contentDisposition) {
		return Optional.empty();
	}
}
