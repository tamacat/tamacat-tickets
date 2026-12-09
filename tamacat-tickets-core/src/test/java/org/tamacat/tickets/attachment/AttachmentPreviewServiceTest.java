/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.attachment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

class AttachmentPreviewServiceTest {

	@Test
	void toUtf8BySetting() {
		byte[] utf8 = "日本語 😀".getBytes(StandardCharsets.UTF_8);
		assertEquals("日本語 😀", AttachmentPreviewService.toUtf8BySetting(utf8, ""));
		// a listed encoding comes before UTF-8 (Redmine::CodesetUtil): ISO-8859-1 takes any bytes
		assertEquals(new String(utf8, StandardCharsets.ISO_8859_1), AttachmentPreviewService.toUtf8BySetting(utf8, "ISO-8859-1"));
		assertEquals("日本語①", AttachmentPreviewService.toUtf8BySetting("日本語①".getBytes(Charset.forName("windows-31j")), "EUC-JP,CP932"));
		assertEquals("a?b?", AttachmentPreviewService.toUtf8BySetting(new byte[] { 'a', (byte) 0xFF, 'b', (byte) 0xFE }, ""));
		assertEquals("plain\r\n", AttachmentPreviewService.toUtf8BySetting("plain\r\n".getBytes(StandardCharsets.US_ASCII), "CP932"));
	}

	@Test
	void views() {
		assertEquals(AttachmentKinds.View.TEXT, AttachmentKinds.view("Makefile", 10, 512));
		assertEquals(AttachmentKinds.View.OTHER, AttachmentKinds.view("a.txt", 512 * 1024 + 1, 512));
		assertEquals(AttachmentKinds.View.DIFF, AttachmentKinds.view("a.PATCH", 10, 512));
		assertEquals(AttachmentKinds.View.IMAGE, AttachmentKinds.view("a.svg", 10, 512));
		assertEquals(AttachmentKinds.View.VIDEO, AttachmentKinds.view("a.mp4", 10, 512));
	}

	@Test
	void downloadType() {
		// only a PDF is shown inline, and always as a PDF whatever type the uploader gave (T-309)
		assertTrue(AttachmentService.inline("a.PDF"));
		assertFalse(AttachmentService.inline("a.html"));
		assertEquals("application/pdf", AttachmentService.downloadType("x.pdf", "text/html"));
		assertEquals("application/pdf", AttachmentService.downloadType("x.pdf", null));
		assertEquals("text/html", AttachmentService.downloadType("x.html", "text/html"));
		assertEquals("image/png", AttachmentService.downloadType("x.png", "application/octet-stream"));
		assertEquals("application/octet-stream", AttachmentService.downloadType("x.unknown-ext", ""));
	}
}
