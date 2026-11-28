/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.format.FormatContext;
import org.tamacat.tickets.format.TextFormatter;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-202 wiki macros against Redmine 7.0.3: {@code {{toc}}} (and the floated ones),
 * {@code child_pages} (current page, another page, parent, depth), {@code include} (headings in
 * the table of contents, links, a private page, circular inclusion), {@code collapse},
 * {@code thumbnail}, {@code issue}, {@code recent_pages}, escaped macros, macros in code, an
 * unknown macro and the errors, rendered in a wiki page and in an issue, in English and Japanese.
 * Rendering only reads, so Redmine and tamacat-tickets share one database. The random ids of
 * {@code collapse} and Redmine's inline {@code onclick} are set aside.
 */
class MacroCompatTest {

	static final String SETUP = """
			User.current = User.find(1)
			pub = Project.find_by_identifier("pub"); priv = Project.find_by_identifier("priv")
			mk = lambda do |project, title, text, parent = nil|
			  pg = WikiPage.new(wiki: project.wiki, title: title); pg.parent = parent
			  pg.content = WikiContent.new(text: text, author: User.find(1)); pg.save!; pg
			end
			top = mk.call(pub, "Top", "# Top\\n\\ntop page")
			a = mk.call(pub, "Child_A", "a", top)
			mk.call(pub, "Child_B", "b", top)
			mk.call(pub, "Grand", "g", a)
			mk.call(pub, "Included", "## Included heading\\n\\nincluded text with [[Missing]] and attachment:inc.txt\\n\\n{{child_pages(Top, depth=1)}}")
			mk.call(pub, "Self_include", "{{include(Self_include)}}")
			mk.call(priv, "Secret", "secret")
			inc = WikiPage.find_by(title: "Included")
			Attachment.create!(file: "inc", filename: "inc.txt", author: User.find(1), container: inc)
			Attachment.create!(file: "png", filename: "image.png", description: "a picture", author: User.find(1), container: top)
			i = Issue.create!(project: pub, tracker: Tracker.first, subject: "macro issue with a subject long enough to be truncated somewhere here",
			  author: User.find(1), priority: IssuePriority.first)
			Attachment.create!(file: "png", filename: "shot.png", author: User.find(1), container: i)
			puts "OUT:#{i.id}"
			""";

	private Compat compat;
	private String database;
	private final List<String> differences = new ArrayList<>();

	private static String ruby(String login, String locale, boolean wiki, long issueId, List<String> texts) {
		StringBuilder rb = new StringBuilder("""
				Setting.text_formatting = "common_mark"
				User.current = User.find_by_login("%s")
				::I18n.locale = :%s
				pub = Project.find_by_identifier("pub")
				""".formatted(login, locale));
		if (wiki) {
			rb.append("""
					ctrl = WikiController.new
					page = pub.wiki.find_page("Top"); obj = page.content; atts = page.attachments
					""");
		} else {
			rb.append("""
					ctrl = IssuesController.new
					obj = Issue.find(%d); atts = obj.attachments
					""".formatted(issueId));
		}
		rb.append("""
				ctrl.request = ActionDispatch::Request.new(Rack::MockRequest.env_for("http://localhost/"))
				ctrl.instance_variable_set(:@project, pub)
				h = ctrl.view_context
				texts = []
				""");
		for (String t : texts) {
			rb.append("texts << ").append(IssueEditCompatTest.ruby(t)).append("\n");
		}
		rb.append("texts.each_with_index { |t, n| puts \"OUT:#{n}\\t\" + h.textilizable(t, object: obj, project: pub, attachments: atts)"
				+ ".to_s.gsub(\"\\n\", \"\\\\n\") }\n");
		return rb.toString();
	}

	/** collapse: random ids; Redmine's inline onclick, our hidden attribute. */
	private static String prepare(String html) {
		return html.replaceAll("collapse-[0-9a-f]{8}", "collapse-X").replaceAll("\\s+onclick=\"[^\"]*\"", "")
				.replaceAll("\\s+hidden(?=[\\s>])", "");
	}

	private void compare(String login, String locale, boolean wiki, long issueId, List<String> texts) {
		List<String> out = compat.runner.run(database, ruby(login, locale, wiki, issueId, texts));
		assertEquals(texts.size(), out.size(), "one HTML per text");
		try (RedmineDatabase db = RedmineDatabase.open(compat.config(database, true))) {
			Database d = db.database();
			UserAccount user = new UserRepository(d).findByLogin(login).orElseThrow();
			AccessControl access = AccessControl.forUser(d, user);
			long pub = d.queryOne(PreparedSql.of("select id from projects where identifier = 'pub'"), r -> r.getLong(1)).orElseThrow();
			String type = wiki ? "WikiPage" : "Issue";
			long container = wiki ? d.queryOne(PreparedSql.of("select id from wiki_pages where title = 'Top'"), r -> r.getLong(1)).orElseThrow()
					: issueId;
			List<FormatContext.AttachmentRef> atts = d.queryList(PreparedSql.of("select id, filename, description, created_on from attachments"
					+ " where container_type = ? and container_id = ? order by id", type, container),
					r -> new FormatContext.AttachmentRef(r.getLong("id"), r.getString("filename"), r.getString("description"),
							r.getInstant("created_on")));
			FormatContext ctx = new FormatContext(access, user, pub, atts, "", wiki ? new FormatContext.WikiPageRef(container, "Top", true) : null,
					locale);
			TextFormatter f = new TextFormatter(d, new SettingsRepository(d));
			for (String line : out) {
				int tab = line.indexOf('\t');
				int n = Integer.parseInt(line.substring(0, tab));
				String redmine = TextFormatCompatTest.normalize(prepare(line.substring(tab + 1).replace("\\n", "\n")));
				String ours = TextFormatCompatTest.normalize(prepare(f.toHtml(texts.get(n), ctx)));
				if (!redmine.equals(ours)) {
					differences.add(login + "/" + locale + (wiki ? " wiki" : " issue") + " " + IssueEditCompatTest.ruby(texts.get(n))
							+ "\n    redmine: " + redmine + "\n    tickets: " + ours);
				}
			}
		}
	}

	@Test
	void sameMacrosAsRedmine() {
		compat = Compat.require();
		database = compat.shared("macros");
		assertTrue(compat.runner.run(database, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
		long issueId = Long.parseLong(compat.runner.run(database, SETUP).get(0));
		String inPage = "{{issue(" + issueId + ")}} and {{child_pages(Top)}} in a paragraph";
		List<String> texts = List.of(
				"{{toc}}\n\n# One\n\n## Two\n\n### Three\n\n##### Five\n\n# One",
				"{{>toc}}\n\n# A\n\n## B",
				"{{<toc}}\n\n# A",
				"{{toc}}",
				"{{toc}}\n\n##### Only deep",
				"{{child_pages}}",
				"{{child_pages(Top)}}",
				"{{child_pages(Top, parent=1)}}",
				"{{child_pages(depth=1)}}",
				"{{child_pages(Nothing)}}",
				"{{child_pages(priv:Secret)}}",
				"{{include(Included)}}",
				"{{include(priv:Secret)}}",
				"{{include(Self_include)}}",
				"{{toc}}\n\n{{include(Included)}}\n\n# Outer",
				"{{collapse\n# Hidden heading\nsome *text*\n}}",
				"{{collapse(More, Less)\nx\n}}",
				"{{thumbnail(image.png)}}",
				"{{thumbnail(IMAGE.PNG, size=300, title=My image)}}",
				"{{thumbnail(nothing.png)}}",
				"{{thumbnail}}",
				"{{thumbnail(image.png, size=x)}}",
				"{{issue(" + issueId + ")}}",
				"{{issue(" + issueId + ", project=true, tracker=false)}}",
				"{{issue(" + issueId + ", subject=false)}}",
				"{{issue(99999)}}",
				"{{recent_pages}}",
				"{{recent_pages(limit=2)}}",
				"{{recent_pages(project=nonexistent)}}",
				"!{{child_pages}}",
				"`{{child_pages}}`",
				"```\n{{include(Included)}}\n```",
				"{{unknown_macro}}",
				"{{child_pages\nblock\n}}",
				"{{macro(0)}}",
				"{{ include(Included) }}",
				"{{include(\"Included\")}}",
				inPage);
		compare("carol", "en", true, issueId, texts);
		compare("bob", "en", true, issueId, texts);
		compare("admin", "ja", true, issueId, texts);
		compare("carol", "en", false, issueId, texts);
		assertEquals(List.of(), differences, differences.size() + " differences");
	}
}
