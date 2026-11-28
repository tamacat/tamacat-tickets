/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.format;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.commonmark.Extension;
import org.commonmark.ext.autolink.AutolinkExtension;
import org.commonmark.ext.footnotes.FootnotesExtension;
import org.commonmark.ext.gfm.alerts.AlertsExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.tamacat.sql.Database;
import org.tamacat.tickets.setting.SettingsRepository;

/**
 * Text formatting as Redmine 7.0.3's {@code textilizable} does it (T-109, C-07):
 * <ul>
 * <li>{@code common_mark} (the default): CommonMark with the GFM extensions Redmine enables
 * (tables, strikethrough, tag filter, autolinks, footnotes, task lists, alerts), raw HTML kept and
 * then sanitized with Redmine's allowlist; external links get {@code class="external"} /
 * {@code "email"}; inline images {@code ![](file.png)} point at the object's attachment.</li>
 * <li>{@code textile} and none: the text escaped, paragraphs and line breaks only (Textile
 * itself comes later, C-11).</li>
 * <li>then Redmine's links ({@link RedmineLinks}) and heading anchors
 * ({@code <a name="..."></a>} and the "¶" link).</li>
 * </ul>
 * Not done here: syntax highlighting (the code keeps {@code class="language-x"}), the copy button
 * of code blocks, macros ({@code {{toc}}} etc., T-202).
 */
public final class TextFormatter {

	private static final List<Extension> EXTENSIONS = List.of(TablesExtension.create(), StrikethroughExtension.create(),
			AutolinkExtension.create(), FootnotesExtension.create(), TaskListItemsExtension.create(), AlertsExtension.create());
	private static final Parser PARSER = Parser.builder().extensions(EXTENSIONS).build();
	private static final HtmlRenderer RENDERER = HtmlRenderer.builder().extensions(EXTENSIONS).escapeHtml(false).sanitizeUrls(false)
			.softbreak("<br />\n").build(); // common_mark_enable_hardbreaks (default true)

	/** GFM's tag filter: these tags are disabled (their "<" escaped) in raw HTML. */
	private static final Pattern TAGFILTER = Pattern.compile("<(?=/?(?i:title|textarea|style|xmp|iframe|noembed|noframes|script|plaintext)[\\s/>])");

	private static final Pattern IMAGE = Pattern.compile("\\A([^/\"]+?\\.(?:avif|bmp|gif|jpg|jpeg|jpe|png|webp))\\z", Pattern.CASE_INSENSITIVE);
	private static final Pattern HIRES = Pattern.compile("@(\\dx)\\.(?:bmp|gif|jpg|jpe|jpeg|png)\\z", Pattern.CASE_INSENSITIVE);

	private final Database db;
	private final SettingsRepository settings;

	public TextFormatter(Database db, SettingsRepository settings) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
	}

	/** The {@code text_formatting} setting: "common_mark" (default), "textile" or "" (none). */
	public String formatting() {
		String f = settings.raw("text_formatting").map(String::strip).orElse("common_mark");
		return f.equals("markdown") ? "common_mark" : f; // Redmine 6 dropped the Redcarpet formatter
	}

	/** The HTML of a text (an issue description, notes) for a viewer; empty for a blank text. */
	public String toHtml(String text, FormatContext ctx) {
		if (text == null || text.isBlank()) {
			return "";
		}
		Element body;
		if (formatting().equals("common_mark")) {
			body = markdown(text);
			HtmlSanitizer.sanitize(body);
			scrub(body, ctx);
		} else {
			body = plain(text);
		}
		new RedmineLinks(db, ctx).apply(body);
		headings(body);
		return body.html();
	}

	// ---- CommonMark ----------------------------------------------------------------------------

	static Element markdown(String text) {
		Node doc = PARSER.parse(text.replace("\r", ""));
		doc.accept(new AbstractVisitor() {
			@Override
			public void visit(HtmlInline n) {
				n.setLiteral(TAGFILTER.matcher(n.getLiteral()).replaceAll("&lt;"));
			}

			@Override
			public void visit(HtmlBlock n) {
				n.setLiteral(TAGFILTER.matcher(n.getLiteral()).replaceAll("&lt;"));
			}
		});
		String html = RENDERER.render(doc).stripTrailing();
		Document d = Jsoup.parseBodyFragment(html);
		d.outputSettings().prettyPrint(false);
		Element body = d.body();
		// comrak's markup for task lists (tasklist_classes)
		for (Element input : body.select("li > input[type=checkbox]")) {
			Element li = input.parent();
			li.addClass("task-list-item");
			input.addClass("task-list-item-checkbox");
			if (li.parent() != null && li.parent().normalName().equals("ul")) {
				li.parent().addClass("contains-task-list");
			}
		}
		return body;
	}

	/** The scrubbers after sanitizing: auto links, external links, alert titles, inline images. */
	private void scrub(Element body, FormatContext ctx) {
		for (Element a : body.select("a[href]")) {
			String url = a.attr("href");
			// FixupAutoLinksScrubber: "user:x@example.com" / "@x" are not mail links; nor are hi-res images
			if (url.startsWith("mailto:")) {
				org.jsoup.nodes.Node prev = a.previousSibling();
				if (prev instanceof org.jsoup.nodes.TextNode t && t.getWholeText().matches("(?s).*(@|user:)\\z")
						|| a.text().matches(".+@\\dx\\.(bmp|gif|jpg|jpe|jpeg|png)\\z")) {
					a.replaceWith(new org.jsoup.nodes.TextNode(a.text()));
					continue;
				}
			}
			// ExternalLinksScrubber
			if (url.startsWith("/") || url.startsWith("#") || !url.contains(":")) {
				continue;
			}
			String scheme = scheme(url);
			if (scheme == null || scheme.isBlank()) {
				continue;
			}
			a.addClass(scheme.equals("mailto") ? "email" : "external");
			if (!a.attr("target").isEmpty() && !scheme.equals("mailto")) {
				a.attr("rel", (a.attr("rel") + " noopener").strip());
			}
		}
		for (Element title : body.select("p.markdown-alert-title")) {
			Element parent = title.parent();
			Matcher type = parent == null ? null : Pattern.compile("markdown-alert-(\\w+)").matcher(parent.className());
			if (type == null || !type.find() || !java.util.Set.of("note", "tip", "warning", "caution", "important").contains(type.group(1))) {
				continue;
			}
			// AlertsIconsScrubber: the title in a label (Redmine adds an icon before it)
			Element span = new Element("span").addClass("icon-label").text(title.text());
			title.empty().appendChild(span);
		}
		if (!ctx.attachments().isEmpty()) {
			List<FormatContext.AttachmentRef> newestFirst = ctx.attachments().stream()
					.sorted((x, y) -> {
						int c = Objects.compare(y.createdOn(), x.createdOn(), java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder()));
						return c != 0 ? c : Long.compare(y.id(), x.id());
					}).toList();
			for (Element img : body.select("img[src]")) {
				Matcher m = IMAGE.matcher(img.attr("src"));
				if (!m.matches()) {
					continue;
				}
				String filename = java.net.URLDecoder.decode(m.group(1), java.nio.charset.StandardCharsets.UTF_8);
				newestFirst.stream().filter(a -> a.filename().equalsIgnoreCase(filename)).findFirst().ifPresent(a -> {
					img.attr("src", ctx.contextPath() + "/attachments/download/" + a.id() + "/"
							+ java.net.URLEncoder.encode(a.filename(), java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20"));
					String desc = a.description() == null ? "" : a.description().replace("\"", "");
					if (!desc.isBlank() && img.attr("alt").isBlank()) {
						img.attr("title", desc);
						img.attr("alt", desc);
					}
					img.attr("loading", "lazy");
				});
			}
		}
		for (Element img : body.select("img[src*=@]")) {
			Matcher m = HIRES.matcher(img.attr("src"));
			if (m.find()) {
				img.attr("srcset", img.attr("src") + " " + m.group(1));
			}
		}
	}

	private static String scheme(String url) {
		try {
			return URI.create(url.strip()).getScheme();
		} catch (IllegalArgumentException e) {
			int colon = url.indexOf(':');
			String s = colon > 0 ? url.substring(0, colon) : null;
			return s != null && s.matches("[A-Za-z][A-Za-z0-9+.\\-]*") ? s.toLowerCase(Locale.ROOT) : null;
		}
	}

	// ---- no formatting / Textile for now ---------------------------------------------------------

	/** The text escaped, in paragraphs (blank lines) with line breaks (simple_format). */
	static Element plain(String text) {
		Document d = Jsoup.parseBodyFragment("");
		d.outputSettings().prettyPrint(false);
		Element body = d.body();
		for (String para : text.replace("\r\n", "\n").replace("\r", "\n").strip().split("\n\\s*\n")) {
			Element p = body.appendElement("p");
			String[] lines = para.split("\n", -1);
			for (int i = 0; i < lines.length; i++) {
				if (i > 0) {
					p.appendElement("br");
				}
				p.appendText(lines[i]);
			}
		}
		return body;
	}

	// ---- headings -------------------------------------------------------------------------------

	/** parse_headings: an anchor before each heading and a "¶" link in it (numbered when repeated). */
	private static void headings(Element body) {
		Map<String, Integer> seen = new HashMap<>();
		for (Element h : body.select("h1, h2, h3, h4, h5, h6")) {
			String anchor = anchorName(h.text().strip());
			int n = seen.merge(anchor, 1, Integer::sum);
			if (n > 1) {
				anchor = anchor + "-" + n;
			}
			h.before(new Element("a").attr("name", anchor));
			h.appendElement("a").attr("href", "#" + anchor).addClass("wiki-anchor").text("¶");
		}
	}

	/** sanitize_anchor_name: word characters, spaces and dashes; spaces (and following dashes) to "-". */
	static String anchorName(String s) {
		return s.replaceAll("[^\\s\\-\\p{L}\\p{M}\\p{Nd}\\p{Pc}]", "").replaceAll("\\s+(-+\\s*)?", "-");
	}
}
