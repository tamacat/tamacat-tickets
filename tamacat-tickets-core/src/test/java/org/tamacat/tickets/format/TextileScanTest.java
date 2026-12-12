/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.format;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/** The scans that replace Redmine's regular expressions give the same results. */
class TextileScanTest {

	private static final Pattern COMMENTS = Pattern.compile("<!--[\\s\\S]*?-->", Pattern.UNIX_LINES);
	private static final Pattern TAG_LINE = Pattern.compile("<.*>", Pattern.UNIX_LINES);

	@Test
	void sameAsTheRegularExpressions() {
		Random r = new Random(1);
		String alphabet = "<!->-a\n";
		for (int n = 0; n < 200_000; n++) {
			StringBuilder b = new StringBuilder();
			for (int i = r.nextInt(14); i > 0; i--) {
				b.append(alphabet.charAt(r.nextInt(alphabet.length())));
			}
			String s = b.toString();
			assertEquals(COMMENTS.matcher(s).replaceAll(""), Textile.removeComments(s), s);
			assertEquals(TAG_LINE.matcher(s).find(), Textile.anyTagLine(s), s);
		}
	}

	@Test
	void linear() {
		String many = "<!--".repeat(200_000) + "<".repeat(200_000);
		long t = System.nanoTime();
		assertEquals(many, Textile.removeComments(many));
		Textile.anyTagLine(many);
		assertTrue(System.nanoTime() - t < 2_000_000_000L);
	}
}
