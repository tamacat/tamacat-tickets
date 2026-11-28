/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.wiki;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

/** Wiki titles, version texts and the word diff (compared with Redmine in WikiCompatTest). */
class WikiDiffTest {

	@Test
	void titles() {
		assertEquals("Design_notes", WikiService.titleize("design notes"));
		assertEquals("Ab", WikiService.titleize("a,./?;|:b"));
		assertEquals("Ünicode_page", WikiService.titleize("ünicode page"));
		assertEquals("design notes", WikiService.prettyTitle("design_notes"));
	}

	@Test
	void storedTexts() {
		String text = "line one\nline two ".repeat(20) + "日本語";
		WikiService.Stored plain = WikiService.store(text, "");
		assertEquals("", plain.compression());
		assertEquals(text, WikiService.read(plain.data(), plain.compression()));
		WikiService.Stored deflated = WikiService.store(text, "gzip");
		assertEquals("gzip", deflated.compression());
		assertEquals(0x78, deflated.data()[0] & 0xff); // zlib, as Zlib::Deflate.deflate
		assertEquals(text, WikiService.read(deflated.data(), deflated.compression()));
	}

	@Test
	void words() {
		assertEquals(List.of("a", "b", "\n\n", "c"), WikiDiff.words("a b\n\nc"));
		assertEquals(List.of("", "  ", "a"), WikiDiff.words("  a"));
		assertEquals(List.of(), WikiDiff.words(""));
	}

	@Test
	void diff() {
		assertEquals("a <span class=\"diff_in\">x</span> <span class=\"diff_out\">b</span> c", WikiDiff.toHtml("a x c", "a b c"));
		assertEquals("a b <span class=\"diff_in\">c</span>", WikiDiff.toHtml("a b c", "a b"));
		assertEquals("&lt;b&gt; <span class=\"diff_in\">&amp;</span>", WikiDiff.toHtml("<b> &", "<b>"));
	}
}
