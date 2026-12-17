/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.format;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Textile to HTML as Redmine 7.0.3 does it (T-306, C-11): a port of Redmine's RedCloth3 (the
 * copy in {@code lib/redmine/wiki_formatting/textile/redcloth3.rb}) with the rules and options of
 * {@code Redmine::WikiFormatting::Textile::Filter}: hard breaks, no span caps, styles kept (but
 * sanitized), the Textile block and inline rules, the Markdown horizontal rule, then Redmine's
 * auto links, mail links and the restoring of Redmine links. HTML in the text is escaped but for
 * {@code pre}, {@code code}, {@code kbd} and {@code notextile}.
 * <p>
 * The port keeps RedCloth3's string-and-regex way of working (placeholders for attributes and
 * code, the rules applied in the same order), so that the output is the same as Redmine's,
 * quirks included. Ruby's regular expressions are translated: {@code ^}/{@code $} are line
 * anchors ({@code MULTILINE}), Ruby's {@code /m} is {@code DOTALL}, POSIX classes are spelled out.
 */
final class Textile {

	// ---- the attribute syntax (A, S, C) -----------------------------------------------------------

	private static final String A_HLGN = "(?:(?:<>|<|>|=|[()]+)+)";
	private static final String A_VLGN = "[\\-^~]";
	private static final String C_CLAS = "(?:\\([^\")]+\\))";
	private static final String C_LNGE = "(?:\\[[a-z\\-_]+\\])";
	private static final String C_STYL = "(?:\\{[^{][^\"}]+\\})";
	private static final String S_CSPN = "(?:\\\\\\d+)";
	private static final String S_RSPN = "(?:/\\d+)";
	private static final String A = "(?:" + A_HLGN + "?" + A_VLGN + "?|" + A_VLGN + "?" + A_HLGN + "?)";
	private static final String S = "(?:" + S_CSPN + "?" + S_RSPN + "|" + S_RSPN + "?" + S_CSPN + "?)";
	private static final String C = "(?:" + C_CLAS + "?" + C_STYL + "?" + C_LNGE + "?|" + C_STYL + "?" + C_LNGE + "?" + C_CLAS + "?|" + C_LNGE
			+ "?" + C_STYL + "?" + C_CLAS + "?)";

	/** Ruby's [[:word:]], [[:alnum:]], [[:punct:]] (Onigmo: Unicode punctuation and the ASCII symbols). */
	private static final String WORD = "[\\p{L}\\p{M}\\p{Nd}\\p{Pc}]";
	private static final String ALNUM = "\\p{L}\\p{M}\\p{Nd}";
	private static final String PUNCT_CLASS = "[\\p{P}$+<=>^`|~]";
	/** Regexp::quote('!"#$%&\'*+,-./:;=?@\\^_`|~') in a character class */
	private static final String PUNCT = "!\"#$%&'*+,\\-./:;=?@\\\\^_`|~";
	private static final String HYPERLINK = "(\\S+?)([^\\w\\s/;=?]*?)(?=\\s|<|$)";

	private static final Set<String> SIMPLE_HTML_TAGS = Set.of("tt", "b", "i", "big", "small", "em", "strong", "dfn", "code", "samp",
			"kbd", "var", "cite", "abbr", "acronym", "a", "img", "br", "map", "q", "sub", "sup", "span", "bdo");

	private record QTag(String rc, String ht, Pattern re) {
	}

	private static final List<QTag> QTAGS;

	static {
		String[][] tags = { { "**", "b" }, { "*", "strong" }, { "??", "cite" }, { "-", "del" }, { "__", "i" }, { "_", "em" }, { "%", "span" },
				{ "+", "ins" }, { "^", "sup" }, { "~", "sub" } };
		List<String> quoted = new ArrayList<>();
		for (String[] t : tags) {
			quoted.add(quote(t[0]));
		}
		String join = String.join("|", quoted);
		List<QTag> list = new ArrayList<>();
		for (String[] t : tags) {
			String rcq = quote(t[0]);
			Pattern re = re("(^|[>\\s(])(?!--)(" + join + "|)(" + rcq + ")(" + WORD + "|[^\\s].*?[^\\s])(?!--)" + rcq + "(" + join + "|)(?="
					+ PUNCT_CLASS + "|<|\\s|\\)|$)", Pattern.MULTILINE);
			list.add(new QTag(t[0], t[1], re));
		}
		QTAGS = List.copyOf(list);
	}

	/** Regexp::quote of a QTAG (the characters RedCloth uses). */
	private static String quote(String s) {
		StringBuilder b = new StringBuilder();
		for (char c : s.toCharArray()) {
			if ("*?-+^.".indexOf(c) >= 0) {
				b.append('\\');
			}
			b.append(c);
		}
		return b.toString();
	}

	private static final Map<String, String> H_ALGN_VALS = Map.of("<", "left", "=", "center", ">", "right", "<>", "justify");
	private static final Map<String, String> V_ALGN_VALS = Map.of("^", "top", "-", "middle", "~", "bottom");

	// ---- state of one conversion ----------------------------------------------------------------

	private final List<String> shelf = new ArrayList<>();
	private final List<StringBuilder> preList = new ArrayList<>();

	private Textile() {
	}

	/** RedCloth3#to_html with Redmine's Filter rules. */
	static String toHtml(String input) {
		return new Textile().run(input);
	}

	private String run(String input) {
		String text = input;
		text = incomingEntities(text);
		text = cleanWhiteSpace(text);
		text = ripOfftags(text, true, true);
		text = noTextile(text);
		text = removeComments(text);
		text = escapeHtmlTags(text);
		text = blockTextileQuotes(text);
		text = hardBreak(text);
		text = blocks(text, false);
		text = inline(text);
		text = smoothOfftags(text);
		text = retrieve(text);
		text = gsub(NOTEXTILE_TAGS, text, m -> m.group().equals("<") ? "&lt;" : "");
		text = text.replace("x%x%", "&#38;");
		return text.strip();
	}

	/**
	 * {@code gsub(/<!--[\s\S]*?-->/, '')} without a regular expression: each comment to the first "-->"
	 * after it (the regular expression is quadratic on many unclosed "<!--").
	 */
	static String removeComments(String text) {
		int open = text.indexOf("<!--");
		if (open < 0) {
			return text;
		}
		StringBuilder out = new StringBuilder(text.length());
		int pos = 0;
		while (open >= 0) {
			int close = text.indexOf("-->", open + 4);
			if (close < 0) {
				break;
			}
			out.append(text, pos, open);
			pos = close + 3;
			open = text.indexOf("<!--", pos);
		}
		return out.append(text, pos, text.length()).toString();
	}
	private static final Pattern NOTEXTILE_TAGS = re("</?notextile>|<(?=</?notextile>)");

	// ---- helpers ------------------------------------------------------------------------------------

	/** A pattern with Ruby's line terminator: "
" only. */
	private static Pattern re(String regex) {
		return Pattern.compile(regex, Pattern.UNIX_LINES);
	}

	private static Pattern re(String regex, int flags) {
		return Pattern.compile(regex, flags | Pattern.UNIX_LINES);
	}

	/** Ruby's gsub with a block. */
	private static String gsub(Pattern p, String text, Function<Matcher, String> f) {
		Matcher m = p.matcher(text);
		if (!m.find()) {
			return text;
		}
		StringBuilder sb = new StringBuilder();
		do {
			String r = f.apply(m);
			m.appendReplacement(sb, Matcher.quoteReplacement(r == null ? "" : r));
		} while (m.find());
		m.appendTail(sb);
		return sb.toString();
	}

	private static String g(Matcher m, int i) {
		return i <= m.groupCount() ? m.group(i) : null;
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}

	/** htmlesc: & " ' &lt; &gt; (:Quotes), & " &lt; &gt; (:NoQuotes = no quotes at all) */
	private static String htmlesc(String str, boolean quotes) {
		if (str == null) {
			return null;
		}
		String s = str.replace("&", "&amp;");
		if (quotes) {
			s = s.replace("\"", "&quot;").replace("'", "&#039;");
		}
		return s.replace("<", "&lt;").replace(">", "&gt;");
	}

	private String shelve(String val) {
		shelf.add(val);
		return " :redsh#" + shelf.size() + ":";
	}

	private static final Pattern SHELF = re(" :redsh#(\\d+):");

	private String retrieve(String text) {
		return gsub(SHELF, text, m -> {
			int i = Integer.parseInt(m.group(1)) - 1;
			return i >= 0 && i < shelf.size() ? shelf.get(i) : m.group();
		});
	}

	private static final Pattern ENTITY = re("&(?![#a-z0-9]+;)", Pattern.CASE_INSENSITIVE);

	private static String incomingEntities(String text) {
		return ENTITY.matcher(text).replaceAll("x%x%");
	}

	private static final Pattern BLANK_LINE = re("^ +$", Pattern.MULTILINE);
	private static final Pattern MANY_NL = re("\n{3,}");
	private static final Pattern QUOTE_EOL = re("\"$", Pattern.MULTILINE);

	private static String cleanWhiteSpace(String text) {
		String t = text.replace("\r\n", "\n").replace('\r', '\n').replace("\t", "    ");
		t = BLANK_LINE.matcher(t).replaceAll("");
		t = MANY_NL.matcher(t).replaceAll("\n\n");
		t = QUOTE_EOL.matcher(t).replaceAll("\" ");
		return flushLeft(t);
	}

	private static final Pattern CNTRL = re("(?![\r\n\t ])\\p{Cc}");
	private static final Pattern INDENTED = re("^ +\\S", Pattern.MULTILINE);

	private static String flushLeft(String text) {
		String t = CNTRL.matcher(text).replaceAll("");
		if (INDENTED.matcher(t).find()) {
			int indt = 0;
			while (!re("^ {" + indt + "}\\S", Pattern.MULTILINE).matcher(t).find()) {
				indt++;
			}
			if (indt != 0) {
				t = re("^ {" + indt + "}", Pattern.MULTILINE).matcher(t).replaceAll("");
			}
		}
		return t;
	}

	// ---- off tags (pre, code, kbd, notextile) ---------------------------------------------------

	private static final String OFFTAGS = "(code|pre|kbd|notextile)";
	/** groups: 1 closing tag, 2 its name, 3 opening tag, 4 its name, 5 the text after */
	private static final Pattern OFFTAG_MATCH = re("(?:(</" + OFFTAGS + "\\b>)|(<" + OFFTAGS + "\\b[^>]*>))(.*?)(?=</?"
			+ "(?:code|pre|kbd|notextile)\\b\\W|\\Z)", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
	private static final Pattern OFFTAG_TAG = re("<(code|pre|kbd|notextile)([^>]*)>");
	private static final Pattern CLASS_ATTR = re("(class=(\"[^\"]+\"|'[^']+'))", Pattern.CASE_INSENSITIVE);
	/** {@code text =~ /<.*>/} without a regular expression: a "<" followed by a ">" on the same line. */
	static boolean anyTagLine(String text) {
		boolean lt = false;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\n') {
				lt = false;
			} else if (c == '<') {
				lt = true;
			} else if (c == '>' && lt) {
				return true;
			}
		}
		return false;
	}

	private String ripOfftags(String text, boolean escapeAftertag, boolean escapeLine) {
		if (!anyTagLine(text)) {
			return text;
		}
		int[] codepre = { 0 };
		Map<String, Boolean> used = new HashMap<>();
		return gsub(OFFTAG_MATCH, text, m -> {
			String line = m.group();
			if (m.group(3) != null) {
				String first = m.group(3);
				String offtag = m.group(4);
				String aftertag = m.group(5);
				codepre[0]++;
				used.put(offtag, true);
				if (codepre[0] - used.size() > 0) {
					if (escapeLine) {
						line = htmlesc(line, false);
					}
					preList.get(preList.size() - 1).append(line);
					return "";
				}
				if (aftertag != null && escapeAftertag) {
					aftertag = htmlesc(aftertag, false);
				}
				String placeholder = "<redpre#" + preList.size() + ">";
				Matcher t = OFFTAG_TAG.matcher(first);
				String tag = "";
				String attrs = "";
				if (t.find()) {
					tag = t.group(1);
					attrs = nz(t.group(2));
				}
				Matcher c = CLASS_ATTR.matcher(attrs);
				if (c.find() && tag.equals("code")) {
					tag = tag + " " + c.group(1);
				}
				preList.add(new StringBuilder("<" + tag + ">" + nz(aftertag)));
				return placeholder;
			} else if (m.group(1) != null && codepre[0] > 0) {
				if (codepre[0] - used.size() > 0) {
					if (escapeLine) {
						line = htmlesc(line, false);
					}
					preList.get(preList.size() - 1).append(line);
					line = "";
				}
				if (codepre[0] != 0) {
					codepre[0]--;
				}
				if (codepre[0] == 0) {
					used.clear();
				}
			}
			return line;
		});
	}

	private static final Pattern REDPRE = re("<redpre#(\\d+)>");

	private String smoothOfftags(String text) {
		if (preList.isEmpty()) {
			return text;
		}
		return gsub(REDPRE, text, m -> {
			int i = Integer.parseInt(m.group(1));
			return i < preList.size() ? preList.get(i).toString() : "";
		});
	}

	private static final Pattern NO_TEXTILE_1 = re("(^|\\s)==([^=]+.*?)==(\\s|$)?", Pattern.MULTILINE);
	private static final Pattern NO_TEXTILE_2 = re("^ *==([^=]+.*?)==", Pattern.MULTILINE | Pattern.DOTALL);

	private static String noTextile(String text) {
		String t = gsub(NO_TEXTILE_1, text, m -> nz(m.group(1)) + "<notextile>" + nz(m.group(2)) + "</notextile>" + nz(m.group(3)));
		// '\1<notextile>\2</notextile>\3' with a single group: as Redmine, the text then empty tags
		return gsub(NO_TEXTILE_2, t, m -> nz(m.group(1)) + "<notextile></notextile>");
	}

	private static final Pattern HTML_TAG = re("<(/?([!\\w][^ >\t\f\r\n]*)[^<>\n]*)(>?)");
	private static final Set<String> ALLOWED_TAGS = Set.of("pre", "code", "kbd", "notextile");

	private static String escapeHtmlTags(String text) {
		return gsub(HTML_TAG, text, m -> {
			String all = m.group(1);
			String tag = m.group(2);
			String close = m.group(3);
			if (!close.isBlank() && (ALLOWED_TAGS.contains(tag) || tag.matches("redpre#\\d+"))) {
				return "<" + htmlesc(all, true) + close;
			}
			return "&lt;" + htmlesc(all, true) + (close.isBlank() ? "" : "&gt;");
		});
	}

	// ---- blocks ---------------------------------------------------------------------------------

	private static final Pattern QUOTES_RE = re("(^>+([^\n]*?)(\n|$))+", Pattern.MULTILINE);
	private static final Pattern QUOTES_CONTENT_RE = re("^([> ]+)(.*)$", Pattern.DOTALL);

	private static String blockTextileQuotes(String text) {
		return gsub(QUOTES_RE, text, m -> {
			StringBuilder quotes = new StringBuilder();
			int indent = 0;
			for (String line : rubySplit(m.group(), "\n")) {
				Matcher c = QUOTES_CONTENT_RE.matcher(line);
				String bq = "";
				String content = "";
				if (c.find()) {
					bq = c.group(1);
					content = c.group(2);
				}
				int l = (int) bq.chars().filter(ch -> ch == '>').count();
				if (l != indent) {
					quotes.append("\n\n").append(l > indent ? "<blockquote>".repeat(l - indent) : "</blockquote>".repeat(indent - l)).append("\n\n");
					indent = l;
				}
				quotes.append(content).append('\n');
			}
			quotes.append('\n').append("</blockquote>".repeat(indent)).append("\n\n");
			return quotes.toString();
		});
	}

	/** Redmine's Filter#hard_break. */
	private static final Pattern HARD_BREAK = re("(.)\n(?!\n|\\Z| *([#*=]+(\\s|$)|[{|]))", Pattern.MULTILINE);

	private static String hardBreak(String text) {
		return HARD_BREAK.matcher(text).replaceAll("$1<br />");
	}

	/** Ruby's String#split: trailing empty strings dropped. */
	private static List<String> rubySplit(String s, String regex) {
		String[] parts = s.split(regex, -1);
		int n = parts.length;
		while (n > 0 && parts[n - 1].isEmpty()) {
			n--;
		}
		List<String> out = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			out.add(parts[i]);
		}
		return out;
	}

	// \\w++: the name cannot hold the ">", so giving it back never helps (no quadratic backtracking)
	private static final Pattern BLOCK_START_HTML = re("^</?(\\w++).*>", Pattern.MULTILINE);
	private static final Pattern INDENTED_BLOCK = re("((?:\n(?:\n^ +[^\n]*)+)+)", Pattern.MULTILINE | Pattern.DOTALL);

	private String blocks(String text, boolean deepCode) {
		List<String> out = new ArrayList<>();
		for (String b : rubySplit(text, "\n{2,}(?! )")) {
			boolean plain = !b.matches("(?s)\\A[#*> ].*");
			Matcher h = BLOCK_START_HTML.matcher(b);
			if (h.find() && !SIMPLE_HTML_TAGS.contains(h.group(1))) {
				out.add(b);
				continue;
			}
			String blk = b.strip();
			if (blk.isEmpty()) {
				out.add(blk);
				continue;
			}
			String[] codeBlk = { null };
			blk = gsub(INDENTED_BLOCK, blk, m -> {
				String iblk = flushLeft(m.group());
				iblk = blocks(iblk, plain);
				if (plain) {
					codeBlk[0] = iblk;
					return "";
				}
				return iblk;
			});
			int applied = 0;
			String[] r = { blk };
			if (blockTextileTable(r)) {
				applied++;
			}
			if (blockTextileLists(r)) {
				applied++;
			}
			if (blockTextilePrefix(r)) {
				applied++;
			}
			if (blockMarkdownRule(r)) {
				applied++;
			}
			blk = r[0];
			if (applied == 0) {
				blk = deepCode ? "\t<pre><code>" + blk + "</code></pre>" : "\t<p>" + blk + "</p>";
			}
			out.add(blk + "\n" + nz(codeBlk[0]));
		}
		return String.join("\n\n", out);
	}

	private static final Pattern TABLE_RE = re("^(?:table(_?" + S + A + C + ")\\. ?\n)?^(" + A + C + "\\.? ?\\|.*?\\|)(\n\n|\\Z)",
			Pattern.MULTILINE | Pattern.DOTALL);
	private static final Pattern ROW_JOIN = re("([^|\\s])\\s*\n");
	private static final Pattern ROW_ATTS = re("^(" + A + C + "\\. )(.*)", Pattern.MULTILINE | Pattern.DOTALL);
	private static final Pattern CELL = re("\\|(_?" + S + A + C + "\\. ?)?((\\[\\[[^|\\]]*\\|[^|\\]]*\\]\\]|[^|])*?)(?=\\|)");

	private boolean blockTextileTable(String[] t) {
		Matcher probe = TABLE_RE.matcher(t[0]);
		if (!probe.find()) {
			return false;
		}
		t[0] = gsub(TABLE_RE, t[0], m -> {
			String tatts = m.group(1);
			String fullrow = m.group(2);
			tatts = shelve(pba(tatts, "table"));
			List<String> rows = new ArrayList<>();
			fullrow = ROW_JOIN.matcher(fullrow).replaceAll("$1<br />");
			for (String row : eachLine(fullrow)) {
				String ratts = null;
				Matcher ra = ROW_ATTS.matcher(row);
				if (ra.find()) {
					ratts = pba(ra.group(1), "tr");
					row = ra.group(2);
				}
				List<String> cells = new ArrayList<>();
				Matcher cm = CELL.matcher(row);
				while (cm.find()) {
					String modifiers = cm.group(1);
					String cell = cm.group(2);
					String ctyp = modifiers != null && modifiers.startsWith("_") ? "h" : "d";
					String catts = modifiers != null ? shelve(pba(modifiers, "td")) : "";
					cells.add("\t\t\t<t" + ctyp + catts + ">" + cell + "</t" + ctyp + ">");
				}
				String ra2 = ratts != null ? shelve(ratts) : "";
				rows.add("\t\t<tr" + ra2 + ">\n" + String.join("\n", cells) + "\n\t\t</tr>");
			}
			return "\t<table" + tatts + ">\n" + String.join("\n", rows) + "\n\t</table>\n\n";
		});
		return true;
	}

	/** Ruby's each_line: the lines with their "\n". */
	private static List<String> eachLine(String s) {
		List<String> out = new ArrayList<>();
		int start = 0;
		for (int i = 0; i < s.length(); i++) {
			if (s.charAt(i) == '\n') {
				out.add(s.substring(start, i + 1));
				start = i + 1;
			}
		}
		if (start < s.length()) {
			out.add(s.substring(start));
		}
		return out;
	}

	private static final Pattern LISTS_RE = re("^([#*]+?" + C + " .*?)$(?![^#*])", Pattern.MULTILINE | Pattern.DOTALL);
	private static final Pattern LISTS_CONTENT_RE = re("^([#*]+)(" + A + C + ") (.*)$", Pattern.MULTILINE | Pattern.DOTALL);

	private boolean blockTextileLists(String[] t) {
		if (!LISTS_RE.matcher(t[0]).find()) {
			return false;
		}
		t[0] = gsub(LISTS_RE, t[0], m -> {
			List<String> lines0 = rubySplit(m.group(), "\n");
			List<StringBuilder> lines = new ArrayList<>();
			lines0.forEach(l -> lines.add(new StringBuilder(l)));
			int lastLine = -1;
			List<String> depth = new ArrayList<>();
			for (int lineId = 0; lineId < lines0.size(); lineId++) {
				String line = lines0.get(lineId);
				Matcher c = LISTS_CONTENT_RE.matcher(line);
				if (c.find()) {
					String tl = c.group(1);
					String atts = c.group(2);
					String content = c.group(3);
					if (!depth.isEmpty()) {
						if (last(depth).length() > tl.length()) {
							for (int i = depth.size() - 1; i >= 0; i--) {
								if (depth.get(i).length() == tl.length()) {
									break;
								}
								lines.get(lineId - 1).append("</li>\n\t</").append(lT(depth.get(i))).append("l>\n\t");
								depth.remove(depth.size() - 1);
							}
						}
						if (!depth.isEmpty() && last(depth).length() == tl.length()) {
							lines.get(lineId - 1).append("</li>");
						}
					}
					if (depth.isEmpty() || !last(depth).equals(tl)) {
						depth.add(tl);
						String a = shelve(pba(atts, ""));
						lines.set(lineId, new StringBuilder("\t<" + lT(tl) + "l" + a + ">\n\t<li>" + content));
					} else {
						lines.set(lineId, new StringBuilder("\t\t<li>" + content));
					}
				}
				lastLine = lineId;
				if (lineId == lines0.size() - 1) {
					while (!depth.isEmpty()) {
						String v = depth.remove(depth.size() - 1);
						lines.get(lastLine).append("</li>\n\t</").append(lT(v)).append("l>");
					}
				}
			}
			List<String> joined = new ArrayList<>();
			lines.forEach(l -> joined.add(l.toString()));
			return String.join("\n", joined);
		});
		return true;
	}

	private static String last(List<String> l) {
		return l.get(l.size() - 1);
	}

	private static String lT(String text) {
		return text.endsWith("#") ? "o" : "u";
	}

	private static final Pattern BLOCK_RE = re("^(([a-z]+)(\\d*))(" + A + C + ")\\.(?::(\\S+))? (.*)$",
			Pattern.MULTILINE | Pattern.DOTALL);

	private boolean blockTextilePrefix(String[] t) {
		Matcher m = BLOCK_RE.matcher(t[0]);
		if (!m.find()) {
			return false;
		}
		String tag = m.group(1);
		String tagpre = m.group(2);
		String num = m.group(3);
		String atts = pba(m.group(4), "");
		String cite = m.group(5);
		String content = m.group(6);
		String replacement = null;
		if (tag.equals("bq")) {
			String c = cite != null ? " cite=\"" + htmlesc(cite, true) + "\"" : "";
			replacement = "\t<blockquote" + c + ">\n\t\t<p" + shelve(atts) + ">" + content + "</p>\n\t</blockquote>";
		} else if (tag.equals("p") || tag.matches("h[1-6]")) {
			replacement = "\t<" + tag + shelve(atts) + ">" + content + "</" + tag + ">";
		} else if (tagpre.equals("fn")) {
			atts = atts + " id=\"fn" + num + "\" class=\"footnote\"";
			replacement = "\t<p" + shelve(atts) + "><sup>" + num + "</sup> " + content + "</p>";
		}
		if (replacement == null) {
			return false;
		}
		t[0] = t[0].replace(m.group(), replacement);
		return true;
	}

	private static final Pattern MARKDOWN_RULE_RE = re("^( ?(\\* ?){3,}| ?(- ?){3,}| ?(_ ?){3,})$", Pattern.MULTILINE);

	private static boolean blockMarkdownRule(String[] t) {
		Matcher m = MARKDOWN_RULE_RE.matcher(t[0]);
		if (!m.find()) {
			return false;
		}
		t[0] = m.replaceAll("<hr />");
		return true;
	}

	// ---- attributes -----------------------------------------------------------------------------

	private static final Pattern PBA_STYLE = re("\\{([^\"}]*)\\}");
	private static final Pattern PBA_LANG = re("\\[([a-z\\-_]+?)\\]");
	private static final Pattern PBA_CLASS = re("\\(([^()]+?)\\)");
	private static final Pattern PBA_PL = re("([(]+)");
	private static final Pattern PBA_PR = re("([)]+)");
	private static final Pattern PBA_HALIGN = re(A_HLGN);
	private static final Pattern PBA_VALIGN = re(A_VLGN);
	private static final Pattern CLASS_ID = re("^(.*?)#(.*)$", Pattern.MULTILINE);

	/** Parses the block attributes: style, class (wiki-class-), id (wiki-id-), lang, cell spans. */
	private static String pba(String textIn, String element) {
		if (textIn == null) {
			return "";
		}
		List<String> style = new ArrayList<>();
		String text = textIn;
		String colspan = null;
		String rowspan = null;
		if (element.equals("td")) {
			Matcher cs = re("\\\\(\\d+)").matcher(text);
			if (cs.find()) {
				colspan = cs.group(1);
			}
			Matcher rs = re("/(\\d+)").matcher(text);
			if (rs.find()) {
				rowspan = rs.group(1);
			}
			Matcher va = PBA_VALIGN.matcher(text);
			if (va.find()) {
				style.add("vertical-align:" + nz(V_ALGN_VALS.get(va.group())) + ";");
			}
		}
		Matcher st = PBA_STYLE.matcher(text);
		if (st.find()) {
			text = text.substring(0, st.start()) + text.substring(st.end());
			String sanitized = sanitizeStyles(st.group(1));
			if (!sanitized.isBlank()) {
				style.add(sanitized + ";");
			}
		}
		String lang = null;
		Matcher lg = PBA_LANG.matcher(text);
		if (lg.find()) {
			lang = lg.group(1);
			text = text.substring(0, lg.start()) + text.substring(lg.end());
		}
		String cls = null;
		Matcher cl = PBA_CLASS.matcher(text);
		if (cl.find()) {
			cls = cl.group(1);
			text = text.substring(0, cl.start()) + text.substring(cl.end());
		}
		Matcher pl = PBA_PL.matcher(text);
		if (pl.find()) {
			style.add("padding-left:" + pl.group(1).length() + "em;");
			text = text.substring(0, pl.start()) + text.substring(pl.end());
		}
		Matcher pr = PBA_PR.matcher(text);
		if (pr.find()) {
			style.add("padding-right:" + pr.group(1).length() + "em;");
			text = text.substring(0, pr.start()) + text.substring(pr.end());
		}
		Matcher ha = PBA_HALIGN.matcher(text);
		if (ha.find()) {
			style.add("text-align:" + nz(H_ALGN_VALS.get(ha.group())) + ";");
		}
		String id = null;
		if (cls != null) {
			Matcher ci = CLASS_ID.matcher(cls);
			if (ci.find()) {
				cls = ci.group(1);
				id = ci.group(2);
			}
		}
		if (cls != null) {
			List<String> classes = new ArrayList<>();
			for (String c : cls.isEmpty() ? new String[0] : cls.split("\\s+")) {
				classes.add(c.startsWith("wiki-class-") ? c : "wiki-class-" + c);
			}
			cls = String.join(" ", classes);
		}
		if (id != null && !id.startsWith("wiki-id-")) {
			id = "wiki-id-" + id;
		}
		StringBuilder atts = new StringBuilder();
		if (!style.isEmpty()) {
			atts.append(" style=\"").append(String.join("", style)).append('"');
		}
		if (cls != null && !cls.isEmpty()) {
			atts.append(" class=\"").append(cls).append('"');
		}
		if (lang != null) {
			atts.append(" lang=\"").append(lang).append('"');
		}
		if (id != null) {
			atts.append(" id=\"").append(id).append('"');
		}
		if (colspan != null) {
			atts.append(" colspan=\"").append(colspan).append('"');
		}
		if (rowspan != null) {
			atts.append(" rowspan=\"").append(rowspan).append('"');
		}
		return atts.toString();
	}

	private static final List<String> STYLE_NAMES = List.of("color", "min-width", "max-width", "min-height", "max-height", "width",
			"height", "border", "background", "padding", "margin", "font", "text", "float");

	/**
	 * Redmine's {@code /^(color|(min-|max-)?(width|height)|border|...|float)(-[a-z]+)*:\s*((\d+%?|\d+px|\d+(\.\d+)?em|
	 * #[0-9a-f]+|[a-z]+(-[a-z]+)*)\s*)+$/i} as a scan, without a regular expression (whose overlapping values
	 * backtrack exponentially). Each value is read whole, the longest kind first: values that Redmine reads only
	 * by splitting one word in two ("#00%", "0em-e") are dropped, stricter, never more.
	 */
	static boolean allowedStyle(String s) {
		for (int start = 0; start <= s.length(); start = s.indexOf('\n', start) + 1) {
			if (styleAt(s, start)) {
				return true;
			}
			if (s.indexOf('\n', start) < 0) {
				break;
			}
		}
		return false;
	}

	/** The style from a line start ({@code ^}) to a line end ({@code $}, the values' white space may span lines). */
	private static boolean styleAt(String s, int start) {
		int i = start;
		while (i < s.length() && (letter(s.charAt(i)) || s.charAt(i) == '-')) {
			i++;
		}
		String name = s.substring(start, i).toLowerCase(java.util.Locale.ROOT);
		if (i >= s.length() || s.charAt(i) != ':' || !styleName(name)) {
			return false;
		}
		i = spaces(s, i + 1);
		boolean any = false;
		while (true) {
			int end = value(s, i);
			if (end < 0) {
				return false;
			}
			any = true;
			int ws = spaces(s, end);
			for (int j = end; j <= ws; j++) {
				if (j == s.length() || s.charAt(j) == '\n') {
					return any;
				}
			}
			i = ws;
		}
	}

	/** One of the names, then {@code (-[a-z]+)*}. */
	private static boolean styleName(String name) {
		for (String n : STYLE_NAMES) {
			if (name.equals(n) || name.startsWith(n + "-") && segments(name.substring(n.length()))) {
				return true;
			}
		}
		return false;
	}

	/** {@code (-[a-z]+)*} as the whole string. */
	private static boolean segments(String s) {
		for (String part : s.substring(1).split("-", -1)) {
			if (part.isEmpty()) {
				return false;
			}
		}
		return true;
	}

	/** The end of the value at {@code i}, or -1. */
	private static int value(String s, int i) {
		int n = s.length();
		if (i >= n) {
			return -1;
		}
		char c = s.charAt(i);
		if (digit(c)) {
			int d = i;
			while (d < n && digit(s.charAt(d))) {
				d++;
			}
			if (d + 1 < n && s.charAt(d) == '.' && digit(s.charAt(d + 1))) { // \d+\.\d+em
				int f = d + 1;
				while (f < n && digit(s.charAt(f))) {
					f++;
				}
				if (unit(s, f, "em")) {
					return f + 2;
				}
			}
			if (unit(s, d, "em") || unit(s, d, "px")) {
				return d + 2;
			}
			return d < n && s.charAt(d) == '%' ? d + 1 : d;
		}
		if (c == '#') {
			int h = i + 1;
			while (h < n && Character.digit(s.charAt(h), 16) >= 0 && s.charAt(h) < 128) {
				h++;
			}
			return h > i + 1 ? h : -1;
		}
		if (letter(c)) {
			int w = i;
			while (w < n && letter(s.charAt(w))) {
				w++;
			}
			while (w + 1 < n && s.charAt(w) == '-' && letter(s.charAt(w + 1))) {
				w++;
				while (w < n && letter(s.charAt(w))) {
					w++;
				}
			}
			return w;
		}
		return -1;
	}

	private static boolean unit(String s, int i, String unit) {
		return s.regionMatches(true, i, unit, 0, 2);
	}

	/** {@code \s} without UNICODE_CHARACTER_CLASS. */
	private static int spaces(String s, int i) {
		while (i < s.length() && " \t\n\u000b\f\r".indexOf(s.charAt(i)) >= 0) {
			i++;
		}
		return i;
	}

	private static boolean letter(char c) {
		return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
	}

	private static boolean digit(char c) {
		return c >= '0' && c <= '9';
	}

	private static String sanitizeStyles(String str) {
		List<String> kept = new ArrayList<>();
		for (String s : rubySplit(str, ";")) {
			String style = s.strip();
			if (allowedStyle(style)) {
				kept.add(style);
			}
		}
		return String.join(";", kept);
	}

	// ---- inline ---------------------------------------------------------------------------------

	private String inline(String text) {
		String t = inlineTextileImage(text);
		t = inlineTextileCode(t);
		t = inlineTextileSpan(t);
		t = inlineTextileLink(t);
		t = autoLink(t);
		t = autoMailto(t);
		t = restoreRedmineLinks(t);
		return glyphs(t);
	}

	private static final Pattern IMAGE_RE = re("(>|\\s|^)!(<|=|>)?(" + C + ")(?:\\. )?([^\\s(!]+?)\\s?(?:\\(((?:[^()]|\\([^)]+\\))+?)\\))?!(?::"
			+ HYPERLINK + ")?", Pattern.MULTILINE);

	private String inlineTextileImage(String text) {
		return gsub(IMAGE_RE, text, m -> {
			String stln = nz(m.group(1));
			String algn = m.group(2);
			String url = m.group(4);
			String title = htmlesc(m.group(5), true);
			String href = m.group(6);
			String hrefA1 = m.group(7);
			String atts = pba(m.group(3), "");
			atts = " src=\"" + htmlesc(url, true) + "\"" + atts;
			if (title != null) {
				atts += " title=\"" + title + "\"";
			}
			atts += " alt=\"" + nz(title) + "\"";
			int q = url.indexOf('?');
			if (!uriWithSafeScheme(q >= 0 ? url.substring(0, q) : url)) {
				return m.group();
			}
			if (href != null) {
				href = htmlesc(href, true);
				if (!uriWithLinkSafeScheme(href)) {
					return m.group();
				}
			}
			StringBuilder out = new StringBuilder();
			if (href != null) {
				out.append("<a").append(shelve(" href=\"" + href + "\"")).append('>');
			}
			out.append("<img").append(shelve(atts)).append(" />");
			if (href != null) {
				out.append("</a>").append(nz(hrefA1));
			}
			if (algn != null) {
				return stln + "<span style=\"float:" + nz(H_ALGN_VALS.get(algn)) + "\">" + out + "</span>";
			}
			return stln + out;
		});
	}

	private static final Pattern CODE_RE = re("(\\W)@(?:\\|(\\w+?)\\|)?(.+?)@(?=\\W)");

	private String inlineTextileCode(String text) {
		return gsub(CODE_RE, text, m -> {
			String lang = m.group(2) != null ? " lang=\"" + m.group(2) + "\"" : "";
			return ripOfftags(m.group(1) + "<code" + lang + ">" + m.group(3) + "</code>", false, true);
		});
	}

	private static final Pattern SPAN_ATTS = re("^(" + C + ")(.+)$", Pattern.MULTILINE);

	private String inlineTextileSpan(String text) {
		String t = text;
		for (QTag q : QTAGS) {
			t = gsub(q.re(), t, m -> {
				String sta = nz(m.group(1));
				String oqs = nz(m.group(2));
				String content = m.group(4);
				String oqa = nz(m.group(5));
				String atts = null;
				Matcher a = SPAN_ATTS.matcher(content);
				if (a.find()) {
					atts = a.group(1);
					content = a.group(2);
				}
				String sh = shelve(pba(atts, ""));
				return sta + oqs + "<" + q.ht() + sh + ">" + content + "</" + q.ht() + ">" + oqa;
			});
		}
		return t;
	}

	private static final Pattern LINK_RE = re("(([\\s\\[{(]|[" + PUNCT + "])?\"(" + C + ")([^\"\n]+?)\\s?(?:\\(([^)]+?)\\)(?=\"))?\":"
			+ "((/|[a-zA-Z]+://|www\\.|mailto:)[" + ALNUM + "_/]\\S+?)(/)?([^" + ALNUM + "_=/;()\\-]*?))(?=<|\\s|$)", Pattern.MULTILINE);

	private String inlineTextileLink(String text) {
		return gsub(LINK_RE, text, m -> {
			String all = m.group(1);
			String pre = nz(m.group(2));
			String linkText = m.group(4);
			String title = m.group(5);
			String url = m.group(6);
			String slash = nz(m.group(8));
			String post = nz(m.group(9));
			if (linkText.contains("<br />")) {
				return all;
			}
			if (url.endsWith(")") && count(url, '(') - count(url, ')') < 0) {
				url = url.substring(0, url.length() - 1);
				post = ")" + post;
			}
			url = htmlesc(url, true);
			if (!uriWithLinkSafeScheme(url)) {
				return all;
			}
			String atts = " href=\"" + url + slash + "\"" + pba(m.group(3), "");
			if (title != null) {
				atts += " title=\"" + htmlesc(title, true) + "\"";
			}
			String sh = shelve(atts);
			String external = url.matches("(?s)https?://.*") ? " class=\"external\"" : "";
			return pre + "<a" + sh + external + ">" + linkText + "</a>" + post;
		});
	}

	private static int count(String s, char c) {
		return (int) s.chars().filter(x -> x == c).count();
	}

	private static final Pattern AUTO_LINK_RE = re("(<\\w+[^>]*?>|[\\s(\\[,;]|^)((?:https?://)|(?:s?ftps?://)|(?:www\\.))(([^<]\\S*?)(/)?)"
			+ "((?:&gt;)?|[^" + ALNUM + "_=/;()\\-]*?)(?=<|\\s|$)", Pattern.MULTILINE);
	private static final Pattern LEADING_A = re("<a\\s", Pattern.CASE_INSENSITIVE);
	private static final Pattern LEADING_IMG = re("![<>=]?");

	/** Redmine's LinksHelper#auto_link!. */
	private static String autoLink(String text) {
		return gsub(AUTO_LINK_RE, text, m -> {
			String leading = nz(m.group(1));
			String proto = m.group(2);
			String url = m.group(3);
			String post = nz(m.group(6));
			if (LEADING_A.matcher(leading).find() || LEADING_IMG.matcher(leading).find()) {
				return m.group();
			}
			if (url.endsWith(")") && count(url, '(') - count(url, ')') < 0) {
				url = url.substring(0, url.length() - 1);
				post = ")" + post;
			}
			String content = proto + url;
			String href = (proto.equals("www.") ? "http://www." : proto) + url;
			return leading + "<a class=\"external\" href=\"" + erbEscape(href) + "\">" + erbEscape(content) + "</a>" + post;
		});
	}

	private static final Pattern MAIL_RE = re("([\\w.!#$%\\-+./]{1,64}@[A-Za-z0-9\\-]{1,63}(\\.[A-Za-z0-9\\-]{1,63})+)");

	/** Redmine's LinksHelper#auto_mailto!. */
	private static String autoMailto(String text) {
		return gsub(MAIL_RE, text, m -> {
			String mail = m.group(1);
			if (re("<a\\b[^>]*>(.*)(" + Pattern.quote(mail) + ")(.*)</a>").matcher(text).find()) {
				return mail;
			}
			return "<a class=\"email\" href=\"mailto:" + erbEscape(mail) + "\">" + erbEscape(mail) + "</a>";
		});
	}

	private static final Pattern RESTORE_WIKI = re("\\[<a href=\"(.*?)\">(.*?)</a>\\]");
	private static final Pattern RESTORE_QUOTED = re("<[^>]*>|(\\w):&quot;([^<>]+?)&quot;");
	private static final Pattern RESTORE_AT = re("[@A]<a(\\sclass=\"email\")? href=\"mailto:(.*?)\">(.*?)</a>");
	private static final Pattern RESTORE_USER = re("\\buser:<a(\\sclass=\"email\")? href=\"mailto:(.*?)\">(.*?)</a>");
	private static final Pattern RESTORE_ATTACHMENT = re("\\battachment:<a(\\sclass=\"email\")? href=\"mailto:(.*?)\">(.*?)</a>");
	private static final Pattern RESTORE_HIRES = re("<a(\\sclass=\"email\")? href=\"mailto:[^\"]+@\\dx\\.(bmp|gif|jpg|jpe|jpeg|png)\">(.*?)</a>");

	/** Redmine's LinksHelper#restore_redmine_links. */
	private static String restoreRedmineLinks(String html) {
		String h = gsub(RESTORE_WIKI, html, m -> "[[" + m.group(2) + "]]");
		h = gsub(RESTORE_QUOTED, h, m -> m.group().startsWith("<") ? m.group() : m.group(1) + ":\"" + m.group(2) + "\"");
		h = gsub(RESTORE_AT, h, m -> "@" + m.group(2));
		h = gsub(RESTORE_USER, h, m -> "user:" + m.group(2));
		h = gsub(RESTORE_ATTACHMENT, h, m -> "attachment:" + m.group(2));
		return gsub(RESTORE_HIRES, h, m -> m.group(3));
	}

	/** ERB::Util.html_escape. */
	private static String erbEscape(String s) {
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
	}

	// ---- glyphs (abbreviations, footnote references) ----------------------------------------------

	private static final Pattern HASTAG_MATCH = re("(</?\\w[^\n]*?>)", Pattern.DOTALL);
	private static final Pattern ALLTAG_MATCH = re("(</?\\w[^\n]*?>)|.*?(?=</?\\w[^\n]*?>|$)", Pattern.DOTALL | Pattern.MULTILINE);
	private static final Pattern OFFTAG_OPEN = re("<(code|pre|kbd|notextile)");
	private static final Pattern OFFTAG_CLOSE = re("</?(code|pre|kbd|notextile)");
	private static final Pattern PGL = re("\\b([A-Z][A-Z0-9]{1,})\\b(?:[(]([^)]*)[)])");
	private static final Pattern FOOTNOTE_REF = re("(?<=[\\p{L}\\p{M}\\p{Nd}\\p{Pc}\\]])\\[([0-9]+?)\\](\\s)?");

	private static String glyphs(String text) {
		if (!HASTAG_MATCH.matcher(text).find()) {
			String t = gsub(PGL, text, m -> "<abbr title=\"" + htmlesc(nz(m.group(2)), true) + "\">" + m.group(1) + "</abbr>");
			return gsub(FOOTNOTE_REF, t, m -> "<sup><a href=\"#fn" + m.group(1) + "\">" + m.group(1) + "</a></sup>" + nz(m.group(2)));
		}
		int[] codepre = { 0 };
		return gsub(ALLTAG_MATCH, text, m -> {
			String line = m.group();
			if (m.group(1) != null) {
				if (OFFTAG_OPEN.matcher(line).find()) {
					codepre[0]++;
				} else if (OFFTAG_CLOSE.matcher(line).find()) {
					codepre[0] = Math.max(0, codepre[0] - 1);
				}
				return line;
			}
			if (codepre[0] == 0) {
				return glyphs(line);
			}
			return htmlesc(line, false);
		});
	}

	// ---- URLs (Redmine::Helpers::URL) -----------------------------------------------------------

	private static final Set<String> SAFE_SCHEMES = Set.of("http", "https", "ftp", "mailto");

	/** uri_with_safe_scheme?: relative, or http(s), ftp, mailto. */
	static boolean uriWithSafeScheme(String uri) {
		if (!uri.contains(":")) {
			return true;
		}
		try {
			String scheme = new URI(uri).getScheme();
			return scheme == null || SAFE_SCHEMES.contains(scheme);
		} catch (URISyntaxException e) {
			return false;
		}
	}

	private static final Pattern LINK_SCHEME = re("\\A\\s*([^/#]*?)(?::|&#0*58|&#x0*3a)", Pattern.CASE_INSENSITIVE);

	/** uri_with_link_safe_scheme?: no data, javascript or vbscript, a valid scheme. */
	static boolean uriWithLinkSafeScheme(String uri) {
		Matcher m = LINK_SCHEME.matcher(uri);
		if (!m.find()) {
			return true;
		}
		String scheme = m.group(1).toLowerCase(Locale.ROOT);
		if (!scheme.matches("[a-z][a-z0-9+.\\-]*")) {
			return false;
		}
		return !Set.of("data", "javascript", "vbscript").contains(scheme);
	}
}
