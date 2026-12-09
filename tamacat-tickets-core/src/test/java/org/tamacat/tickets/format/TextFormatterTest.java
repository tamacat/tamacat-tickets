/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.format;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/** Text formatting on H2 (compared with Redmine in TextFormatCompatTest). */
class TextFormatterTest {

	private PooledDatabase pdb;
	private Database db;
	private TextFormatter formatter;
	private FormatContext ctx;

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "format");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		db.update(PreparedSql.of("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members)"
				+ " values (1, 'P', 'p', ?, 1, 1, 2, ?)", true, false));
		db.update(PreparedSql.of("insert into enabled_modules (project_id, name) values (1, 'issue_tracking')"));
		db.update(PreparedSql.of("insert into issues (id, tracker_id, project_id, subject, status_id, priority_id, author_id, lock_version,"
				+ " done_ratio, root_id, lft, rgt, is_private) values (7, 1, 1, 'A bug', 1, 2, 1, 0, 0, 7, 1, 2, ?)", false));
		formatter = new TextFormatter(db, new SettingsRepository(db));
		UserAccount admin = new UserRepository(db).findByLogin("admin").orElseThrow();
		ctx = new FormatContext(AccessControl.forUser(db, admin), admin, 1L,
				List.of(new FormatContext.AttachmentRef(3, "pic.png", "a picture", null)), "/tickets");
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	@Test
	void markdownSanitizedWithLinks() {
		String html = formatter.toHtml("# Hello\n\nSee #7 and !#7, <script>x()</script> [js](javascript:x) ![](pic.png)\nnext", ctx);
		// parse_headings' string, as Redmine writes it
		assertTrue(html.contains("<a name=\"Hello\"></a>\n<h1 >Hello<a href=\"#Hello\" class=\"wiki-anchor\">&para;</a></h1>"), html);
		assertTrue(html.contains("href=\"/tickets/issues/7\">#7</a>"), html);
		assertTrue(html.contains(" #7,"), html); // escaped with "!"
		assertTrue(html.contains("&lt;script&gt;x()&lt;/script&gt;"), html);
		assertFalse(html.contains("javascript:"), html);
		assertTrue(html.contains("src=\"/tickets/attachments/download/3/pic.png\""), html);
		assertTrue(html.contains("<br>"), html); // hard breaks
	}

	@Test
	void codeIsLeftAlone() {
		String html = formatter.toHtml("`#7`\n\n```java\n#7 <b>\n```", ctx);
		assertTrue(html.contains("<code>#7</code>"), html);
		assertTrue(html.contains("<code class=\"language-java\">#7 &lt;b&gt;\n</code>"), html);
	}

	@Test
	void textile() {
		db.update(PreparedSql.of("delete from settings where name = 'text_formatting'"));
		db.update(PreparedSql.of("insert into settings (name, `value`) values ('text_formatting', 'textile')"));
		String html = formatter.toHtml("*bold* <b>\nline\n\nsee #7\n\n<pre><code class=\"java\">#7 <b></code></pre>", ctx);
		assertTrue(html.contains("<p><strong>bold</strong> &lt;b&gt;<br>line</p>"), html);
		assertTrue(html.contains("<p>see <a class=\"issue tracker-1 status-1 priority-2\" title=\"Bug: A bug (New)\""
				+ " href=\"/tickets/issues/7\">#7</a></p>"), html);
		assertTrue(html.contains("<pre><code class=\"language-java\" data-language=\"java\">#7 &lt;b&gt;</code></pre>"), html);
	}

	@Test
	void anchors() {
		assertEquals("Title-with-spaces", TextFormatter.anchorName("Title with  spaces!"));
		assertEquals("日本語-見出し", TextFormatter.anchorName("日本語 見出し"));
		assertEquals("a-b", TextFormatter.anchorName("a - b"));
	}

	@Test
	void styles() {
		assertEquals("color: red; ", HtmlSanitizer.cleanStyle("color: red; position: fixed"));
		assertEquals("", HtmlSanitizer.cleanStyle("position: fixed"));
	}
}
