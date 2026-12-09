/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * T-306 Textile (C-11) against Redmine 7.0.3's {@code textilizable} with
 * {@code text_formatting = "textile"}: the HTML of each text, for several users, compared as in
 * {@link TextFormatCompatTest} (normalized trees).
 */
class TextileCompatTest {

	static final List<String> TEXTS = List.of(
			"plain text",
			"h1. Title\n\nparagraph\n\nh2. Title\n\nh3. Sub title: with *strong*!",
			"*strong* _em_ **bold** __italic__ -deleted- +inserted+ ^sup^ ~sub~ ??cite?? %span%",
			"line one\nline two\n\nnext paragraph",
			"* a\n* b\n** nested\n\n# one\n# two\n## two.one",
			"|_. a |_. b |\n| 1 | 2 |\n|\\2. span |\n|/2. rows | x |\n| y |",
			"table(wide).\n|{color:red}. red | plain |",
			"<pre>\npre <b>text</b> & more\n</pre>\n\n<pre><code class=\"ruby\">\nputs 1\n</code></pre>\n\nand @inline code@ here",
			"bq. quoted\n\n> old style\n>> nested",
			"p(important). class\n\np(#id). id\n\np{color:blue;position:fixed}. style\n\np[fr]. lang\n\np>. right\n\np=. center\n\np((. padded",
			"\"link\":https://example.com \"titled (Title)\":/issues \"rel\":/projects \"js\":javascript:alert(1) \"mail\":mailto:a@b.c",
			"https://example.com and www.example.org and mail@example.com",
			"!pic.png! !https://example.com/x.png(Title)! !>pic.png! !<pic.png! !javascript:x! !pic.png!:https://example.com",
			"<b onclick=\"x()\">raw</b> <script>alert(1)</script> <span style=\"color: red\">s</span> <!-- comment --> end",
			"==*not textile*== and <notextile>*kept*</notextile>",
			"text[1] and more\n\nfn1. the footnote",
			"ABC(A Big Cat) and NASA(National Aeronautics)",
			"See #ISSUE, ##ISSUE, #ISSUE#note-1 and !#ISSUE.",
			"Missing #999999, private #PRIVATE, closed project #CLOSED.",
			"@#ISSUE@ in code and\n\n<pre>#ISSUE in pre</pre>",
			"attachment:doc.txt attachment:\"doc.txt\" attachment:PIC.PNG",
			"user:carol user:#USERID @carol @alice @locked",
			"project:pub version#VERSIONID version:\"v1\" version:v1",
			"[[Existing]] [[Missing page]] [[Existing|title]] [[priv:Page]]",
			"日本語の *強調* と -取り消し-。#ISSUE を参照。",
			"__init__ snake_case 2*3*4 a-b-c x_y_z",
			"& < > \" ' &amp; &lt; &copy;",
			"---\n\n***\n\n- - -",
			"  indented\n  text\n\nthen\n\n    code-ish",
			"* item with *strong*\n* item with \"link\":https://example.com\n\nafter",
			"h2(#custom). Heading with id\n\nh4. Small",
			"\"link with (parens)\":https://example.com/a_(b) and (https://example.com/c)",
			"1st line\n* not a list?\n|not| a table|",
			"%{color:green}green span% and %(cls)classed%",
			"{{toc}}\n\nh1. One\n\nh2. Two\n\nh2. Two",
			"bq.:https://example.com cited quote\n\n#(cls) first\n# second",
			"<kbd>Ctrl</kbd> + <code>x <b>y</b></code> <pre>a\n<code>b</code></pre>",
			"| [[Existing|a page]] | \"link\":https://example.com | #ISSUE |\n| *b* | @c@ | d |",
			"line\r\nwith CRLF\r\n\r\nand\ttab",
			"!(left-img)pic.png! and !{width:10px}pic.png(alt text)!",
			"Text with \"quotes\" and 'single' -- dash... (c) 3 x 4",
			"* one\n\n* two after blank\n\n# three",
			"<notextile>\n*a*\n</notextile>\n\n<pre><code class=\"unknownlang\">x</code></pre>",
			"h2. Heading with \"link\":https://example.com and #ISSUE",
			"p<>. justified *and* <b>bold?</b>",
			"*strong with \"link\":/issues inside* and _em *nested* em_");

	@Test
	void sameHtmlAsRedmine() {
		List<String> differences = TextFormatCompatTest.differences("textile", "textile", TEXTS);
		assertEquals(List.of(), differences, differences.size() + " differences");
	}
}
