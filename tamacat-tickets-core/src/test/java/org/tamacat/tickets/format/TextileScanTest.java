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

	// the same style values with each value in an atomic group (the test's oracle; quadratic at worst on short input)
	private static final Pattern STYLES = Pattern.compile("^(color|(min-|max-)?+(width|height)|border|background|padding|margin|font"
			+ "|text|float)(-[a-z]+)*:\\s*((?>\\d+(?:\\.\\d+)?em|\\d+px|\\d+%?|#[0-9a-f]+|[a-z]+(?:-[a-z]+)*)\\s*)+$",
			Pattern.CASE_INSENSITIVE | Pattern.MULTILINE | Pattern.UNIX_LINES);

	@Test
	void styles() {
		Random r = new Random(2);
		String[] prefixes = { "color:", "font-size: ", "min-width:", "max-height-x:", "Border-Top:", "colorx:", "color-:", "text--a:", "x\ncolor:", "" };
		String alphabet = "01.empxEM%#afgZ- \n\t!:;";
		for (int n = 0; n < 300_000; n++) {
			StringBuilder b = new StringBuilder(prefixes[r.nextInt(prefixes.length)]);
			for (int i = r.nextInt(9); i > 0; i--) {
				b.append(alphabet.charAt(r.nextInt(alphabet.length())));
			}
			String s = b.toString();
			assertEquals(STYLES.matcher(s).find(), Textile.allowedStyle(s), s);
		}
		assertTrue(Textile.allowedStyle("color: #f00"));
		assertTrue(Textile.allowedStyle("margin: 1.5em 2px 10%"));
		assertTrue(Textile.allowedStyle("font-family: sans-serif"));
		long t = System.nanoTime();
		Textile.allowedStyle("font:" + "0".repeat(100_000) + "!");
		Textile.allowedStyle("font:a-" + "aa-".repeat(100_000) + "!");
		assertTrue(System.nanoTime() - t < 2_000_000_000L);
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
