/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.format;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;

/**
 * Redmine's {@code CommonMark::SanitizationFilter} (the Sanitize gem with Redmine's allowlist and
 * transformers) on a jsoup tree: elements outside the list are replaced by their children
 * ({@code script} goes with its content), attributes outside the list are dropped, URLs must use
 * allowed schemes. The class rules keep only what Redmine's markup needs (code languages, alerts,
 * task lists, footnote ids).
 */
final class HtmlSanitizer {

	static final Set<String> ELEMENTS = Set.of("h1", "h2", "h3", "h4", "h5", "h6", "br", "b", "i", "strong", "em", "a", "pre", "code",
			"img", "input", "tt", "u", "div", "ins", "del", "sup", "sub", "p", "ol", "ul", "table", "thead", "tbody", "tfoot", "blockquote",
			"dl", "dt", "dd", "kbd", "q", "samp", "var", "hr", "ruby", "rt", "rp", "li", "tr", "td", "th", "s", "strike", "summary",
			"details", "caption", "figure", "figcaption", "abbr", "bdo", "cite", "dfn", "mark", "small", "span", "time", "wbr");

	private static final Set<String> REMOVE_CONTENTS = Set.of("script");

	private static final Map<String, Set<String>> ATTRIBUTES = Map.ofEntries(
			Map.entry("a", Set.of("href", "id", "name")), Map.entry("img", Set.of("src", "longdesc")), Map.entry("code", Set.of("class")),
			Map.entry("div", Set.of("class", "itemscope", "itemtype")), Map.entry("li", Set.of("id", "class")),
			Map.entry("input", Set.of("class", "type")), Map.entry("p", Set.of("class")), Map.entry("ul", Set.of("class")),
			Map.entry("blockquote", Set.of("cite")), Map.entry("del", Set.of("cite")), Map.entry("ins", Set.of("cite")),
			Map.entry("q", Set.of("cite")));

	private static final Set<String> ALL = Set.of("abbr", "accept", "accept-charset", "accesskey", "action", "align", "alt",
			"aria-describedby", "aria-hidden", "aria-label", "aria-labelledby", "axis", "border", "cellpadding", "cellspacing", "char",
			"charoff", "charset", "checked", "clear", "cols", "colspan", "color", "compact", "coords", "datetime", "dir", "disabled",
			"enctype", "for", "frame", "headers", "height", "hreflang", "hspace", "ismap", "label", "lang", "maxlength", "media", "method",
			"multiple", "nohref", "noshade", "nowrap", "open", "progress", "prompt", "readonly", "rel", "rev", "role", "rows", "rowspan",
			"rules", "scope", "selected", "shape", "size", "span", "start", "style", "summary", "tabindex", "target", "title", "type",
			"usemap", "valign", "value", "vspace", "width", "itemprop");

	/** CSS properties kept in style attributes. */
	private static final Set<String> CSS = Set.of("color", "background-color", "width", "min-width", "max-width", "height", "min-height",
			"max-height", "padding", "padding-left", "padding-right", "padding-top", "padding-bottom", "margin", "margin-left",
			"margin-right", "margin-top", "margin-bottom", "border", "border-left", "border-right", "border-top", "border-bottom",
			"border-radius", "border-style", "border-collapse", "border-spacing", "font", "font-style", "font-variant", "font-weight",
			"font-stretch", "font-size", "line-height", "font-family", "text-align", "text-decoration", "float");

	private static final Pattern SCHEME = Pattern.compile("\\A\\s*([^/#]*?)(?::|&#0*58|&#x0*3a)", Pattern.CASE_INSENSITIVE);

	private HtmlSanitizer() {
	}

	static void sanitize(Element root) {
		for (Node child : new ArrayList<>(root.childNodes())) {
			clean(child);
		}
	}

	private static void clean(Node node) {
		if (!(node instanceof Element e)) {
			if (node instanceof org.jsoup.nodes.Comment || node instanceof org.jsoup.nodes.DataNode
					|| node instanceof org.jsoup.nodes.DocumentType) {
				node.remove();
			}
			return;
		}
		String name = e.normalName();
		if (REMOVE_CONTENTS.contains(name)) {
			e.remove();
			return;
		}
		// children first would let a transformer see cleaned children; Sanitize goes top-down
		if (!ELEMENTS.contains(name)) {
			List<Node> children = new ArrayList<>(e.childNodes());
			e.unwrap();
			children.forEach(HtmlSanitizer::clean);
			return;
		}
		// top-level li, table parts outside a table: replaced by their children
		if (name.equals("li") && e.parents().stream().noneMatch(p -> p.normalName().equals("ul") || p.normalName().equals("ol"))
				|| Set.of("thead", "tbody", "tfoot", "tr", "td", "th").contains(name)
						&& e.parents().stream().noneMatch(p -> p.normalName().equals("table"))) {
			List<Node> children = new ArrayList<>(e.childNodes());
			e.unwrap();
			children.forEach(HtmlSanitizer::clean);
			return;
		}
		Set<String> allowed = ATTRIBUTES.getOrDefault(name, Set.of());
		for (Attribute a : new ArrayList<>(e.attributes().asList())) {
			String key = a.getKey().toLowerCase(Locale.ROOT);
			if (!allowed.contains(key) && !ALL.contains(key)) {
				e.removeAttr(a.getKey());
			}
		}
		protocols(e, name);
		if (e.hasAttr("style")) {
			String style = cleanStyle(e.attr("style"));
			if (style.isEmpty()) {
				e.removeAttr("style");
			} else {
				e.attr("style", style);
			}
		}
		transform(e, name);
		if (e.parent() == null) {
			return; // replaced by a transformer
		}
		for (Node child : new ArrayList<>(e.childNodes())) {
			clean(child);
		}
	}

	private static void protocols(Element e, String name) {
		switch (name) {
		case "img" -> {
			for (String attr : List.of("src", "longdesc")) {
				if (e.hasAttr(attr) && !httpOrRelative(e.attr(attr))) {
					e.removeAttr(attr);
				}
			}
		}
		case "blockquote", "del", "ins", "q" -> {
			if (e.hasAttr("cite") && !httpOrRelative(e.attr("cite"))) {
				e.removeAttr("cite");
			}
		}
		case "a" -> {
			// RELAXED_PROTOCOL_ATTRS: any scheme but data, javascript, vbscript
			if (e.hasAttr("href")) {
				String href = e.attr("href").strip();
				if (href.isEmpty() || !linkSafe(href)) {
					e.removeAttr("href");
				} else {
					e.attr("href", href);
				}
			}
		}
		default -> {
		}
		}
	}

	/** Sanitize's protocol check for http, https and relative URLs. */
	static boolean httpOrRelative(String url) {
		Matcher m = SCHEME.matcher(url);
		if (!m.find()) {
			return true;
		}
		String scheme = m.group(1).toLowerCase(Locale.ROOT);
		return scheme.equals("http") || scheme.equals("https");
	}

	/** Redmine::Helpers::URL#uri_with_link_safe_scheme?. */
	static boolean linkSafe(String url) {
		Matcher m = SCHEME.matcher(url);
		if (!m.find()) {
			return true;
		}
		String scheme = m.group(1).toLowerCase(Locale.ROOT);
		if (!scheme.matches("[a-z][a-z0-9+.\\-]*")) {
			return false;
		}
		return !Set.of("data", "javascript", "vbscript").contains(scheme);
	}

	/**
	 * Sanitize's CSS cleaning (Crass): a declaration that is not allowed goes with its ";", the
	 * whitespace around it stays ("color: red; position: fixed" gives "color: red; ").
	 */
	static String cleanStyle(String style) {
		StringBuilder out = new StringBuilder();
		Matcher m = Pattern.compile("(\\s*)([^;]*?)(\\s*)(;|$)").matcher(style);
		int pos = 0;
		while (pos < style.length() && m.find(pos)) {
			String lead = m.group(1);
			String decl = m.group(2);
			String trail = m.group(3);
			String semi = m.group(4);
			out.append(lead);
			int colon = decl.indexOf(':');
			if (colon > 0) {
				String prop = decl.substring(0, colon).strip().toLowerCase(Locale.ROOT);
				String value = decl.substring(colon + 1).strip();
				if (CSS.contains(prop) && !value.isEmpty()
						&& !value.toLowerCase(Locale.ROOT).matches(".*(expression|url\\s*\\(|javascript:).*")) {
					out.append(decl).append(trail).append(semi);
				}
			}
			if (m.end() == pos) {
				break;
			}
			pos = m.end();
		}
		return out.toString().isBlank() ? "" : out.toString();
	}

	/** Redmine's added transformers. */
	private static void transform(Element e, String name) {
		switch (name) {
		case "code" -> {
			if (e.hasAttr("class") && !e.attr("class").matches("\\Alanguage-(\\S+)\\z")) {
				e.removeAttr("class");
			}
		}
		case "div" -> {
			if (e.hasAttr("class") && !e.attr("class").matches("\\Amarkdown-alert markdown-alert-[a-z]+\\z")) {
				e.removeAttr("class");
			}
		}
		case "p" -> {
			if (e.hasAttr("class") && !e.attr("class").equals("markdown-alert-title")) {
				e.removeAttr("class");
			}
		}
		case "a" -> {
			if (e.hasAttr("id") && !e.attr("id").matches("\\Afnref(-\\d+){1,2}\\z")) {
				e.removeAttr("id");
			}
		}
		case "li" -> {
			if (e.hasAttr("id") && !e.attr("id").matches("\\Afn-\\d+\\z")) {
				e.removeAttr("id");
			}
			if (e.hasAttr("class") && !e.attr("class").equals("task-list-item")) {
				e.removeAttr("class");
			}
		}
		case "input" -> {
			if (!(e.attr("type").equals("checkbox") && e.attr("class").equals("task-list-item-checkbox"))) {
				e.unwrap();
			}
		}
		case "ul" -> {
			if (e.hasAttr("class") && !e.attr("class").equals("contains-task-list")) {
				e.removeAttr("class");
			}
		}
		default -> {
		}
		}
	}
}
