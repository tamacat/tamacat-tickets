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
 * <li>{@code textile}: Redmine's RedCloth3 subset ({@link Textile}, C-11), then the inline
 * images and the language of code blocks as Redmine's Textile scrubbers set them.</li>
 * <li>none: the text escaped, paragraphs and line breaks only.</li>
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
	private final String formatting;

	public TextFormatter(Database db, SettingsRepository settings) {
		this(db, settings, null);
	}

	private TextFormatter(Database db, SettingsRepository settings, String formatting) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.formatting = formatting;
	}

	/** A formatter with a fixed formatting instead of the setting (a Markdown attachment is always "common_mark"). */
	public TextFormatter withFormatting(String f) {
		return new TextFormatter(db, settings, f);
	}

	/** The {@code text_formatting} setting: "common_mark" (default), "textile" or "" (none). */
	public String formatting() {
		String f = formatting != null ? formatting : settings.raw("text_formatting").map(String::strip).orElse("common_mark");
		return f.equals("markdown") ? "common_mark" : f; // Redmine 6 dropped the Redcarpet formatter
	}

	/** The HTML of a text (an issue description, notes) for a viewer; empty for a blank text. */
	public String toHtml(String text, FormatContext ctx) {
		return render(text, ctx, new Macros.State(), true);
	}

	/**
	 * Redmine::WikiFormatting.to_html(formatting, text): the formatting alone, without Redmine's
	 * links, macros or heading anchors, as the preview page shows a Markdown or Textile attachment
	 * (T-211). {@code ctx} should have no attachments.
	 */
	public String markupOnly(String formatting, String text, FormatContext ctx) {
		if (text == null || text.isBlank()) {
			return "";
		}
		Element body;
		if ("common_mark".equals(formatting)) {
			body = markdown(text);
			HtmlSanitizer.sanitize(body);
			scrub(body, ctx);
		} else if ("textile".equals(formatting)) {
			body = textile(text, ctx);
		} else {
			body = plain(text);
		}
		return body.html();
	}

	/**
	 * textilizable: macros taken out, the text formatted, links, macros put back, then (unless
	 * {@code headings} is false, as for included pages and collapsed blocks) heading anchors and
	 * {@code {{toc}}} over the whole result.
	 */
	String render(String text, FormatContext ctx, Macros.State state, boolean headings) {
		if (text == null || text.isBlank()) {
			return "";
		}
		Macros.Caught caught = Macros.catchMacros(text);
		Element body;
		if (formatting().equals("common_mark")) {
			body = markdown(caught.text());
			HtmlSanitizer.sanitize(body);
			scrub(body, ctx);
		} else if (formatting().equals("textile")) {
			body = textile(caught.text(), ctx);
		} else {
			body = plain(caught.text());
		}
		new RedmineLinks(db, ctx).apply(body);
		String html;
		if (caught.macros().isEmpty()) {
			html = body.html();
		} else {
			Macros.mark(body, caught);
			html = new Macros(db, this).inject(body.html(), caught, ctx, state);
		}
		if (headings) {
			// parse_headings and replace_toc work on the HTML string, as Redmine's (a heading anchor
			// lands where the string puts it, e.g. inside the paragraph of an included page)
			List<Heading> hs = new java.util.ArrayList<>();
			html = headings(html, hs);
			if (!hs.isEmpty()) {
				html = toc(html, hs, ctx);
			}
		}
		return html;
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
		images(body, ctx);
	}

	/** InlineAttachmentsScrubber and HiresImagesScrubber: images of the object's attachments, hi-res images. */
	private static void images(Element body, FormatContext ctx) {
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

	// ---- Textile --------------------------------------------------------------------------------

	/**
	 * Textile (Redmine's Textile::Formatter): the RedCloth3 HTML, then the scrubbers: the language
	 * of {@code <pre><code class="x">} (SyntaxHighlightScrubber: {@code data-language}, kept as
	 * {@code language-x} for the highlighter of the page), inline attachments and hi-res images.
	 */
	static Element textile(String text, FormatContext ctx) {
		Document d = Jsoup.parseBodyFragment(Textile.toHtml(text));
		d.outputSettings().prettyPrint(false);
		Element body = d.body();
		for (Element code : body.select("code[class]")) {
			String lang = code.attr("class").strip();
			if (lang.isEmpty()) {
				continue;
			}
			String t = code.wholeText();
			code.attr("data-language", lang).attr("class", "language-" + lang);
			code.text(t.startsWith("\n") ? t.substring(1) : t);
		}
		images(body, ctx);
		return body;
	}

	// ---- no formatting --------------------------------------------------------------------------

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

	/** A heading for the table of contents: level, anchor, text. */
	private record Heading(int level, String anchor, String item) {
	}

	private static final Pattern HEADING_RE = Pattern.compile("(<h(\\d)( [^>]+)?>(.+?)</h(\\d)>)",Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

	/**
	 * parse_headings on the HTML string: {@code <a name="anchor"></a>} before each heading and a
	 * "¶" link in it (the anchor numbered when repeated); the headings are collected for the TOC.
	 */
	private static String headings(String html, List<Heading> out) {
		Map<String, Integer> seen = new HashMap<>();
		Matcher m = HEADING_RE.matcher(html);
		StringBuilder sb = new StringBuilder();
		while (m.find()) {
			int level = Integer.parseInt(m.group(2));
			String attrs = m.group(3);
			String content = m.group(4);
			String item = content.replaceAll("(?s)<!--.*?-->", "").replaceAll("<[^>]*>", "").strip(); // strip_tags
			String anchor = anchorName(item);
			int n = seen.merge(anchor, 1, Integer::sum);
			if (n > 1) {
				anchor = anchor + "-" + n;
			}
			out.add(new Heading(level, anchor, item));
			m.appendReplacement(sb, Matcher.quoteReplacement("<a name=\"" + anchor + "\"></a>\n<h" + level + " " + (attrs == null ? "" : attrs)
					+ ">" + content + "<a href=\"#" + anchor + "\" class=\"wiki-anchor\">&para;</a></h" + level + ">"));
		}
		m.appendTail(sb);
		return sb.toString();
	}

	private static final Pattern TOC_RE = Pattern.compile("<p>\\{\\{((<|&lt;)|(>|&gt;))?toc\\}\\}</p>",Pattern.CASE_INSENSITIVE);

	/** replace_toc: a paragraph with only {{toc}} ({{<toc}} / {{>toc}} floated) becomes the list of headings 1 to 4. */
	private static String toc(String html, List<Heading> headings, FormatContext ctx) {
		Matcher m = TOC_RE.matcher(html);
		StringBuilder sb = new StringBuilder();
		while (m.find()) {
			List<Heading> hs = headings.stream().filter(x -> x.level() <= 4).toList();
			if (hs.isEmpty()) {
				m.appendReplacement(sb, "");
				continue;
			}
			String cls = "toc" + (m.group(3) != null ? " right" : "") + (m.group(2) != null ? " left" : "");
			StringBuilder out = new StringBuilder("<ul class=\"" + cls + "\"><li><strong>" + Macros.msg(ctx, "label_table_of_contents")
					+ "</strong></li><li>");
			int root = hs.stream().mapToInt(Heading::level).min().orElse(1);
			int current = root;
			boolean started = false;
			for (Heading x : hs) {
				if (x.level() > current) {
					out.append("<ul><li>".repeat(x.level() - current));
				} else if (x.level() < current) {
					out.append("</li></ul>\n".repeat(current - x.level())).append("</li><li>");
				} else if (started) {
					out.append("</li><li>");
				}
				out.append("<a href=\"#").append(x.anchor()).append("\">").append(x.item()).append("</a>");
				current = x.level();
				started = true;
			}
			out.append("</li></ul>".repeat(current - root)).append("</li></ul>");
			m.appendReplacement(sb, Matcher.quoteReplacement(out.toString()));
		}
		m.appendTail(sb);
		return sb.toString();
	}

	/** sanitize_anchor_name: word characters, spaces and dashes; spaces (and following dashes) to "-". */
	static String anchorName(String s) {
		return s.replaceAll("[^\\s\\-\\p{L}\\p{M}\\p{Nd}\\p{Pc}]", "").replaceAll("\\s+(-+\\s*)?", "-");
	}
}
