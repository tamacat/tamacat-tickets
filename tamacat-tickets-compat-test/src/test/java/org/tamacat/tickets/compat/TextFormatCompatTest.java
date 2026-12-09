/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.format.FormatContext;
import org.tamacat.tickets.format.TextFormatter;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-109 text formatting against Redmine 7.0.3 ({@code textilizable} with CommonMark, C-07): the
 * HTML of each text, for several users, compared as normalized trees. Left out of the comparison:
 * what depends on the page around the text (the copy button of code blocks, icons, syntax
 * highlighting spans: the code text and its language are compared), tooltips and CSS classes
 * other than those that carry meaning.
 */
class TextFormatCompatTest {

	static final List<String> TEXTS = List.of(
			"plain text",
			"# Title\n\nparagraph\n\n## Title\n\n### Sub title: with *emphasis*!",
			"**bold** _em_ ~~del~~ `code` <kbd>Ctrl</kbd>",
			"line one\nline two\n\nnext paragraph",
			"* a\n* b\n  * nested\n\n1. one\n2. two",
			"- [x] done\n- [ ] todo\n- plain",
			"| a | b | c |\n|---|:-:|--:|\n| 1 | 2 | 3 |",
			"```ruby\nputs 1\n```\n\n```\nno language\n```\n\n    indented",
			"> quote\n>> nested",
			"> [!NOTE]\n> note text\n\n> [!WARNING]\n> careful",
			"text[^1] and more[^n]\n\n[^1]: first\n[^n]: second",
			"https://example.com and www.example.org and mail@example.com",
			"[link](https://example.com \"title\") [rel](/issues) [anchor](#x) [js](javascript:alert(1)) [mail](mailto:a@b.c)",
			"<b onclick=\"x()\">raw</b> <script>alert(1)</script> <iframe src=\"x\"></iframe> <span style=\"color: red; position: fixed\">s</span>",
			"<div class=\"bad\">div</div> <p class=\"markdown-alert-title\">p</p> <table><tr><td>cell</td></tr></table> <li>loose</li>",
			"![](pic.png) ![alt](https://example.com/x.png) ![](doc.txt) ![](javascript:x)",
			"See #ISSUE, ##ISSUE, #ISSUE#note-1, #ISSUE-2, #note-3 and !#ISSUE.",
			"Missing #999999, private #PRIVATE, closed project #CLOSED.",
			"(#ISSUE) [#ISSUE] #ISSUE, #ISSUE. end#ISSUE",
			"`#ISSUE` in code and\n\n    #ISSUE in pre",
			"[#ISSUE](https://example.com) linked",
			"attachment:doc.txt attachment:\"doc.txt\" attachment:PIC.PNG attachment:none.txt",
			"user:carol user:#USERID user:nobody @carol @alice @locked",
			"project:pub project:priv project#PUBID version#VERSIONID version:v1",
			"[[Existing]] [[Missing page]] [[Existing|title]] [[#anchor]] [[priv:Page]] ![[Existing]]",
			"document#1 forum:x news#1 message#1 commit:abc r12 source:a/b",
			"日本語の **強調** と ~~取り消し~~。#ISSUE を参照。",
			"__init__ snake_case 2*3*4",
			"& < > \" ' &amp; &lt;",
			"Heading\n=======\n\nSub\n---",
			"---\n\n***",
			"<details><summary>more</summary>hidden</details>",
			"Footnote only[^x]");

	static String questions(String login, String formatting) {
		StringBuilder rb = new StringBuilder("""
				Setting.text_formatting = "%s"
				User.current = User.find_by_login("%s")
				::I18n.locale = :en
				ctrl = IssuesController.new
				ctrl.request = ActionDispatch::Request.new(Rack::MockRequest.env_for("http://localhost/"))
				h = ctrl.view_context
				i = Issue.find(ENV.fetch("TT_ISSUE", "0").to_i) rescue nil
				i = Issue.where(subject: "formatting").first
				texts = []
				""".formatted(formatting, login));
		return rb.toString();
	}

	/** The meaningful classes. */
	static final Set<String> CLASSES = Set.of("issue", "closed", "external", "email", "wiki-page", "new", "attachment", "user",
			"user-mention", "active", "locked", "wiki-anchor", "project", "version", "task-list-item", "contains-task-list",
			"task-list-item-checkbox", "markdown-alert", "markdown-alert-note", "markdown-alert-warning", "markdown-alert-title",
			"icon-label", "pages-hierarchy", "toc", "right", "left", "flash", "error", "collapsible", "collapsed-text", "icon",
			"icon-collapsed", "icon-expanded", "thumbnail");

	static String normalize(String html) {
		Element body = Jsoup.parseBodyFragment(html).body();
		body.select("a.copy-pre-content-link, svg").remove();
		body.select("div.pre-wrapper").unwrap();
		for (Element code : body.select("pre > code")) {
			String lang = code.hasAttr("data-language") ? code.attr("data-language")
					: code.attr("class").startsWith("language-") ? code.attr("class").substring(9) : "";
			String text = code.wholeText();
			code.clearAttributes();
			code.empty().appendText(text);
			if (!lang.isEmpty()) {
				code.attr("lang", lang);
			}
		}
		StringBuilder sb = new StringBuilder();
		write(body, sb);
		return sb.toString();
	}

	private static void write(Node n, StringBuilder sb) {
		for (Node c : n.childNodes()) {
			if (c instanceof TextNode t) {
				String s = t.getWholeText().replaceAll("\\s+", " ").strip();
				if (!s.isEmpty()) {
					sb.append(s);
				}
			} else if (c instanceof Element e) {
				TreeMap<String, String> attrs = new TreeMap<>();
				for (Attribute a : e.attributes()) {
					String k = a.getKey();
					if (k.equals("title") || k.startsWith("data-")) {
						continue;
					}
					if (k.equals("class")) {
						List<String> kept = new ArrayList<>();
						for (String cls : a.getValue().split("\\s+")) {
							if (CLASSES.contains(cls)) {
								kept.add(cls);
							}
						}
						kept.sort(null);
						if (!kept.isEmpty()) {
							attrs.put("class", String.join(" ", kept));
						}
						continue;
					}
					attrs.put(k, a.getValue());
				}
				sb.append('<').append(e.normalName());
				attrs.forEach((k, v) -> sb.append(' ').append(k).append("=\"").append(v).append('"'));
				sb.append('>');
				write(e, sb);
				sb.append("</").append(e.normalName()).append('>');
			}
		}
	}

	@Test
	void sameHtmlAsRedmine() {
		List<String> differences = differences("format", "common_mark", TEXTS);
		assertEquals(List.of(), differences, differences.size() + " differences");
	}

	/** The texts formatted by Redmine and by tickets with the formatting, for carol, bob and admin: the differences. */
	static List<String> differences(String pair, String formatting, List<String> TEXTS) {
		Compat compat = Compat.require();
		Compat.Pair p = compat.pair(pair);
		assertTrue(compat.runner.run(p.redmineDb(), PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
		List<String> setup = compat.runner.run(p.redmineDb(), """
				User.current = admin = User.find(1)
				Setting.notified_events = []
				pub = Project.find_by_identifier("pub")
				i = Issue.new(project: pub, tracker: pub.trackers.first, subject: "formatting", author: admin, priority: IssuePriority.default || IssuePriority.first)
				i.save!(validate: false)
				Attachment.create!(container: i, file: "png", filename: "pic.png", author: admin, description: "a picture")
				Attachment.create!(container: i, file: "txt", filename: "doc.txt", author: admin)
				w = pub.wiki || Wiki.create!(project: pub, start_page: "Wiki")
				page = WikiPage.new(wiki: w, title: "Existing")
				page.content = WikiContent.new(text: "x", author: admin)
				page.save!
				v = Version.create!(project: pub, name: "v1")
				locked = User.new(firstname: "Locked", lastname: "User", mail: "locked@example.com"); locked.login = "locked"; locked.password = "Password123!"; locked.save!; locked.lock!
				priv_issue = Issue.joins(:project).where(projects: {identifier: "priv"}).order(:id).first
				closed_issue = Issue.joins(:project).where(projects: {identifier: "closed"}).order(:id).first
				puts "OUT:#{i.id} #{priv_issue.id} #{closed_issue.id} #{User.find_by_login("carol").id} #{pub.id} #{v.id}"
				""");
		String[] ids = setup.get(setup.size() - 1).split(" ");
		List<String> texts = TEXTS.stream().map(t -> t.replace("ISSUE", ids[0]).replace("PRIVATE", ids[1]).replace("CLOSED", ids[2])
				.replace("USERID", ids[3]).replace("PUBID", ids[4]).replace("VERSIONID", ids[5])).toList();
		List<String> differences = new ArrayList<>();
		try (RedmineDatabase db = RedmineDatabase.open(compat.config(p.redmineDb(), false))) {
			var d = db.database();
			SettingsRepository settings = new SettingsRepository(d);
			TextFormatter formatter = new TextFormatter(d, settings).withFormatting(formatting);
			long issueId = Long.parseLong(ids[0]);
			List<FormatContext.AttachmentRef> attachments = d.queryList(PreparedSql.of("select id, filename, description, created_on"
					+ " from attachments where container_type = 'Issue' and container_id = ?", issueId),
					r -> new FormatContext.AttachmentRef(r.getLong("id"), r.getString("filename"), r.getString("description"),
							r.getInstant("created_on")));
			for (String login : List.of("carol", "bob", "admin")) {
				StringBuilder ruby = new StringBuilder(questions(login, formatting));
				for (String t : texts) {
					ruby.append("texts << ").append(IssueEditCompatTest.ruby(t)).append("\n");
				}
				ruby.append("texts.each_with_index { |t, n| puts \"OUT:#{n}\\t\" + h.textilizable(t, object: i, project: i.project)"
						+ ".to_s.gsub(\"\\n\", \"\\\\n\") }\n");
				List<String> out = compat.runner.run(p.redmineDb(), ruby.toString());
				assertEquals(texts.size(), out.size(), "one HTML per text");
				UserAccount user = new UserRepository(d).findByLogin(login).orElseThrow();
				FormatContext ctx = new FormatContext(AccessControl.forUser(d, user), user, Long.parseLong(ids[4]), attachments, "");
				for (String line : out) {
					int tab = line.indexOf('\t');
					int n = Integer.parseInt(line.substring(0, tab));
					String redmine = normalize(line.substring(tab + 1).replace("\\n", "\n"));
					String ours = normalize(formatter.toHtml(texts.get(n), ctx));
					if (!redmine.equals(ours)) {
						differences.add(login + " #" + n + " " + texts.get(n).replace("\n", "\\n") + "\n    redmine: " + redmine
								+ "\n    tickets: " + ours);
					}
				}
			}
		}
		return differences;
	}
}
