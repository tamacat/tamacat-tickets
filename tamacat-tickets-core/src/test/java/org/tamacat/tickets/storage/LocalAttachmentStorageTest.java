/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Redmine's file layout ({@code Attachment.create_diskfile}). */
class LocalAttachmentStorageTest {

	@TempDir
	Path dir;

	private static InputStream bytes(String s) {
		return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
	}

	@Test
	void namesAndDigest() throws IOException {
		LocalAttachmentStorage s = new LocalAttachmentStorage(dir);
		LocalDateTime t = LocalDateTime.of(2026, 11, 28, 4, 5, 6);
		StoredFile a = s.store("report.txt", t, bytes("hello"));
		assertEquals("2026/11", a.diskDirectory());
		assertEquals("261128040506_report.txt", a.diskFilename());
		assertEquals(5, a.size());
		assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", a.sha256());
		// the same name in the same second: the time stamp moves on
		assertEquals("261128040507_report.txt", s.store("report.txt", t, bytes("x")).diskFilename());
		// not ASCII: MD5 of the name (as Redmine's ActiveSupport::Digest) and the extension
		assertEquals("261128040506_cda6df5222fc7a0041d97df0dc757ada.txt", s.store("テスト.txt", t, bytes("y")).diskFilename());
		try (InputStream in = s.open(a.diskDirectory(), a.diskFilename())) {
			assertEquals("hello", new String(in.readAllBytes(), StandardCharsets.UTF_8));
		}
		s.delete(a.diskDirectory(), a.diskFilename());
		assertFalse(s.exists(a.diskDirectory(), a.diskFilename()));
		assertThrows(IOException.class, () -> s.open("../..", "etc"));
	}

	@Test
	void succ() {
		assertEquals("261128235960", LocalAttachmentStorage.succ("261128235959"));
		assertEquals("000000000001", LocalAttachmentStorage.succ("000000000000"));
		assertTrue(LocalAttachmentStorage.asciiName("a b.txt").endsWith(".txt"));
	}
}
