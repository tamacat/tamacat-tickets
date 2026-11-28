/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.format;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.wiki.WikiService;

/**
 * Redmine's wiki macros (T-202, {@code Redmine::WikiFormatting::Macros} and
 * {@code ApplicationHelper#catch_macros} / {@code inject_macros}): the macros are taken out of the
 * text before it is formatted ({@code {{macro(n)}}} placeholders), and their output goes back
 * where they were, outside {@code pre} / {@code code} (inside, the macro's own text comes back).
 * A macro that fails shows Redmine's error box. {@code {{toc}}} is not a macro: it is replaced
 * after the headings (see {@link TextFormatter}).
 * <p>
 * Macros: {@code child_pages}, {@code include}, {@code collapse}, {@code thumbnail},
 * {@code issue}, {@code recent_pages}. Not here: {@code hello_world} (a sample) and
 * {@code macro_list}; plugin macros.
 * <p>
 * {@code collapse} gives Redmine's markup without the inline {@code onclick} (the CSP forbids
 * it): the page toggles {@code a.collapsible} itself, and the hidden parts carry {@code hidden}.
 */
final class Macros {

	static final Set<String> NAMES = Set.of("child_pages", "include", "collapse", "thumbnail", "issue", "recent_pages");

	/** MACROS_RE: escape, the whole macro, name, (args), block. */
	static final Pattern MACROS_RE = Pattern.compile("((!)?(\\{\\{(\\w+)(\\(([^\\n\\r]*?)\\))?([\\n\\r].*?[\\n\\r])?\\}\\}))", Pattern.DOTALL);
	static final Pattern MACRO_SUB_RE = Pattern.compile("\\{\\{macro\\((\\d+)\\)\\}\\}");
	private static final char MARK_OPEN = '';
	private static final char MARK_CLOSE = '';
	private static final Pattern MARK = Pattern.compile(MARK_OPEN + "(\\d+)" + MARK_CLOSE);
	private static final SecureRandom RANDOM = new SecureRandom();

	/** The text with placeholders and the macros taken out. */
	record Caught(String text, List<String> macros) {
	}

	/** What one rendering shares with the ones it starts (include): the pages being included. */
	static final class State {
		final Deque<Long> included = new ArrayDeque<>();
	}

	private final Database db;
	private final TextFormatter formatter;

	Macros(Database db, TextFormatter formatter) {
		this.db = db;
		this.formatter = formatter;
	}

	// ---- catch and inject ----------------------------------------------------------------------

	/** catch_macros. */
	static Caught catchMacros(String text) {
		List<String> macros = new ArrayList<>();
		Matcher m = MACROS_RE.matcher(text);
		StringBuilder out = new StringBuilder();
		while (m.find()) {
			String all = m.group(1);
			String name = m.group(4).toLowerCase(java.util.Locale.ROOT);
			if (NAMES.contains(name) || MACRO_SUB_RE.matcher(all).find()) {
				m.appendReplacement(out, Matcher.quoteReplacement("{{macro(" + macros.size() + ")}}"));
				macros.add(all);
			} else {
				m.appendReplacement(out, Matcher.quoteReplacement(all));
			}
		}
		m.appendTail(out);
		return new Caught(out.toString(), macros);
	}

	/**
	 * The placeholders in the formatted text: in {@code pre} / {@code code} the macro's own text,
	 * elsewhere a mark that {@link #inject} replaces with the macro's output.
	 */
	static void mark(Element root, Caught caught) {
		List<TextNode> texts = new ArrayList<>();
		collect(root, false, texts);
		for (TextNode t : texts) {
			String s = t.getWholeText();
			if (!s.contains("{{macro(")) {
				continue;
			}
			boolean inCode = insideCode(t);
			Matcher m = MACRO_SUB_RE.matcher(s);
			StringBuilder out = new StringBuilder();
			while (m.find()) {
				int i = Integer.parseInt(m.group(1));
				String orig = i < caught.macros().size() ? caught.macros().get(i) : null;
				String rep = orig == null ? m.group() : inCode ? orig : MARK_OPEN + String.valueOf(i) + MARK_CLOSE;
				m.appendReplacement(out, Matcher.quoteReplacement(rep));
			}
			m.appendTail(out);
			t.text(out.toString());
		}
	}

	private static void collect(Node node, boolean unused, List<TextNode> out) {
		for (Node child : node.childNodes()) {
			if (child instanceof TextNode t) {
				out.add(t);
			} else if (child instanceof Element e) {
				collect(e, unused, out);
			}
		}
	}

	private static boolean insideCode(Node n) {
		for (Node p = n.parentNode(); p instanceof Element e; p = p.parentNode()) {
			if (e.normalName().equals("pre") || e.normalName().equals("code")) {
				return true;
			}
		}
		return false;
	}

	/** inject_macros: each mark becomes the macro's output (escaped macros their text). */
	String inject(String html, Caught caught, FormatContext ctx, State state) {
		Matcher m = MARK.matcher(html);
		StringBuilder out = new StringBuilder();
		while (m.find()) {
			String orig = caught.macros().get(Integer.parseInt(m.group(1)));
			m.appendReplacement(out, Matcher.quoteReplacement(run(orig, ctx, state)));
		}
		m.appendTail(out);
		return out.toString();
	}

	private String run(String orig, FormatContext ctx, State state) {
		Matcher m = MACROS_RE.matcher(orig);
		if (!m.matches()) {
			return h(orig);
		}
		String all = m.group(3);
		if (m.group(2) != null) {
			return h(all); // escaped: "!{{x}}" shows "{{x}}"
		}
		String name = m.group(4).toLowerCase(java.util.Locale.ROOT);
		String args = m.group(6) == null ? "" : m.group(6);
		String block = m.group(7) == null ? null : m.group(7).strip();
		if (!NAMES.contains(name)) {
			return h(all);
		}
		try {
			if (block != null && !name.equals("collapse")) {
				throw new MacroError(msg(ctx, "error_macro_does_not_accept_block"));
			}
			List<String> a = splitArgs(args);
			String result = switch (name) {
			case "child_pages" -> childPages(ctx, a);
			case "include" -> include(ctx, a, state);
			case "collapse" -> collapse(ctx, a, block, state);
			case "thumbnail" -> thumbnail(ctx, a);
			case "issue" -> issue(ctx, a);
			case "recent_pages" -> recentPages(ctx, a);
			default -> null;
			};
			return result == null ? h(all) : result;
		} catch (MacroError e) {
			return "<div class=\"flash error\">" + msg(ctx, "error_can_not_execute_macro_html").replace("%{name}", h(name))
					.replace("%{error}", h(e.getMessage())) + "</div>";
		}
	}

	/** A macro's own error (Redmine raises with a translated message). */
	static final class MacroError extends RuntimeException {
		private static final long serialVersionUID = 1L;

		MacroError(String message) {
			super(message);
		}
	}

	// ---- arguments ---------------------------------------------------------------------------------

	/** split_macro_args: "," outside quotes; "a" unquoted, "" an escaped quote. */
	static List<String> splitArgs(String args) {
		int quotesAfter = count(args, '"');
		List<StringBuilder> values = new ArrayList<>();
		values.add(new StringBuilder());
		List<String> tokens = rubySplit(args, Pattern.compile("\\s*,\\s*"));
		for (int i = 0; i < tokens.size(); i++) {
			String token = tokens.get(i);
			if (i % 2 == 0) {
				quotesAfter -= count(token, '"');
				values.get(values.size() - 1).append(token);
			} else if (quotesAfter % 2 == 0) {
				values.add(new StringBuilder());
			} else {
				values.get(values.size() - 1).append(token);
			}
		}
		while (!values.isEmpty() && values.get(values.size() - 1).isEmpty()) {
			values.remove(values.size() - 1);
		}
		List<String> out = new ArrayList<>();
		for (StringBuilder v : values) {
			out.add(v.toString().replaceAll("(?m)^\"(.*)\"$", "$1").replace("\"\"", "\""));
		}
		return out;
	}

	/** String#split with a captured separator: text and separators alternate, trailing empty fields dropped. */
	private static List<String> rubySplit(String s, Pattern sep) {
		List<String> out = new ArrayList<>();
		if (s.isEmpty()) {
			return out;
		}
		Matcher m = sep.matcher(s);
		int last = 0;
		while (m.find()) {
			if (m.end() == 0) {
				continue;
			}
			out.add(s.substring(last, m.start()));
			out.add(m.group());
			last = m.end();
		}
		out.add(s.substring(last));
		while (!out.isEmpty() && out.get(out.size() - 1).isEmpty()) {
			out.remove(out.size() - 1);
		}
		return out;
	}

	private static int count(String s, char c) {
		int n = 0;
		for (int i = 0; i < s.length(); i++) {
			if (s.charAt(i) == c) {
				n++;
			}
		}
		return n;
	}

	/** extract_macro_options: trailing "key=value" arguments for the given keys. */
	static Map<String, String> options(List<String> args, String... keys) {
		Map<String, String> options = new LinkedHashMap<>();
		Pattern kv = Pattern.compile("^(.+?)=(.+)$");
		while (!args.isEmpty()) {
			Matcher m = kv.matcher(args.get(args.size() - 1).strip());
			if (!m.find() || !List.of(keys).contains(m.group(1).toLowerCase(java.util.Locale.ROOT))) {
				break;
			}
			options.put(m.group(1).toLowerCase(java.util.Locale.ROOT), m.group(2).replaceAll("^\"(.*)\"$", "$1"));
			args.remove(args.size() - 1);
		}
		return options;
	}

	private static boolean present(String s) {
		return s != null && !s.isBlank();
	}

	/** Ruby's to_i. */
	private static long toI(String s) {
		Matcher m = Pattern.compile("^\\s*[-+]?\\d+").matcher(s == null ? "" : s);
		return m.find() ? Long.parseLong(m.group().strip().replace("+", "")) : 0;
	}

	// ---- wiki pages ------------------------------------------------------------------------------

	private record WikiPage(WikiService.Page page, long projectId, String projectIdentifier) {
	}

	/** Wiki.find_page(title, project:): "project:title" another project's page; only pages with a content. */
	private Optional<WikiPage> findPage(String title, Long projectId) {
		String t = title == null ? "" : title;
		Long pid = projectId;
		Matcher m = Pattern.compile("^([^:]+):(.*)$").matcher(t);
		if (m.find()) {
			String ident = m.group(1);
			t = m.group(2);
			pid = db.queryOne(PreparedSql.of("select id from projects where identifier = ? order by id limit 1", ident), r -> r.getLong(1))
					.or(() -> db.queryOne(PreparedSql.of("select id from projects where name = ? order by id limit 1", ident), r -> r.getLong(1)))
					.orElse(null);
		}
		if (pid == null) {
			return Optional.empty();
		}
		WikiService wikis = new WikiService(db);
		Optional<WikiService.Wiki> wiki = wikis.wiki(pid);
		if (wiki.isEmpty()) {
			return Optional.empty();
		}
		long p = pid;
		String ident = db.queryOne(PreparedSql.of("select identifier from projects where id = ?", p), r -> r.getString(1)).orElse("");
		return wikis.find(wiki.get(), t, true).map(WikiService.Found::page).filter(x -> x.contentId() != null)
				.map(x -> new WikiPage(x, wikiProject(x.wikiId()).orElse(p), ident));
	}

	private Optional<Long> wikiProject(long wikiId) {
		return db.queryOne(PreparedSql.of("select project_id from wikis where id = ?", wikiId), r -> r.getLong(1));
	}

	private String projectIdentifier(long projectId) {
		return db.queryOne(PreparedSql.of("select identifier from projects where id = ?", projectId), r -> r.getString(1)).orElse("");
	}

	private String pagePath(FormatContext ctx, long projectId, String title) {
		return ctx.contextPath() + "/projects/" + segment(projectIdentifier(projectId)) + "/wiki/" + segment(title);
	}

	/** {{child_pages}}, {{child_pages(Foo)}}, {{child_pages(Foo, parent=1)}}, {{child_pages(depth=2)}}. */
	private String childPages(FormatContext ctx, List<String> args) {
		Map<String, String> o = options(args, "parent", "depth");
		int depth = present(o.get("depth")) ? (int) toI(o.get("depth")) : 0;
		WikiService wikis = new WikiService(db);
		WikiService.Page page;
		long projectId;
		if (!args.isEmpty()) {
			WikiPage found = findPage(args.get(0), ctx.projectId()).orElse(null);
			page = found == null ? null : found.page();
			projectId = found == null ? 0 : found.projectId();
		} else if (ctx.wikiPage() != null) {
			page = wikis.page(ctx.wikiPage().id()).orElse(null);
			projectId = page == null ? 0 : wikiProject(page.wikiId()).orElse(0L);
		} else {
			throw new MacroError(msg(ctx, "error_childpages_macro_no_argument"));
		}
		if (page == null || !ctx.access().allowedTo("view_wiki_pages", projectId)) {
			throw new MacroError(msg(ctx, "error_page_not_found"));
		}
		// self_and_descendants(depth).group_by(&:parent_id)
		List<WikiService.Page> list = new ArrayList<>();
		list.add(page);
		descendants(wikis, page, depth, list);
		Map<Long, List<WikiService.Page>> byParent = new LinkedHashMap<>();
		for (WikiService.Page p : list) {
			byParent.computeIfAbsent(p.parentId() == null ? -1L : p.parentId(), k -> new ArrayList<>()).add(p);
		}
		Long node = o.containsKey("parent") ? page.parentId() : Long.valueOf(page.id());
		return hierarchy(ctx, byParent, node == null ? -1L : node, projectId);
	}

	/** acts_as_tree descendants(depth): 0 is all levels. */
	private static void descendants(WikiService wikis, WikiService.Page page, int depth, List<WikiService.Page> out) {
		List<WikiService.Page> children = wikis.children(page.id());
		out.addAll(children);
		if (depth != 1) {
			for (WikiService.Page c : children) {
				descendants(wikis, c, depth - 1, out);
			}
		}
	}

	/** render_page_hierarchy. */
	private String hierarchy(FormatContext ctx, Map<Long, List<WikiService.Page>> pages, long node, long projectId) {
		StringBuilder s = new StringBuilder();
		List<WikiService.Page> list = pages.get(node);
		if (list != null) {
			s.append("<ul class=\"pages-hierarchy\">\n");
			for (WikiService.Page p : list) {
				long pid = wikiProject(p.wikiId()).orElse(projectId);
				s.append("<li>").append("<a href=\"").append(h(pagePath(ctx, pid, p.title()))).append("\">").append(h(p.prettyTitle()))
						.append("</a>");
				if (pages.containsKey(p.id())) {
					s.append("\n").append(hierarchy(ctx, pages, p.id(), projectId));
				}
				s.append("</li>\n");
			}
			s.append("</ul>\n");
		}
		return s.toString();
	}

	/** {{include(Foo)}}, {{include(project:Foo)}}: the page's text, rendered without heading anchors. */
	private String include(FormatContext ctx, List<String> args, State state) {
		WikiPage found = findPage(args.isEmpty() ? "" : args.get(0), ctx.projectId()).orElse(null);
		if (found == null || !ctx.access().allowedTo("view_wiki_pages", found.projectId())) {
			throw new MacroError(msg(ctx, "error_page_not_found"));
		}
		WikiService.Page page = found.page();
		if (state.included.contains(page.id())) {
			throw new MacroError(msg(ctx, "error_circular_inclusion"));
		}
		state.included.push(page.id());
		try {
			String text = new WikiService(db).version(page, (Integer) null).map(WikiService.Version::text).orElse("");
			List<FormatContext.AttachmentRef> atts = db.queryList(PreparedSql.of("select id, filename, description, created_on from attachments"
					+ " where container_type = 'WikiPage' and container_id = ? order by id", page.id()),
					r -> new FormatContext.AttachmentRef(r.getLong("id"), r.getString("filename"), r.getString("description"),
							r.getInstant("created_on")));
			FormatContext inner = ctx.forObject(atts, new FormatContext.WikiPageRef(page.id(), page.title(), true));
			if (inner.projectId() == null) {
				inner = new FormatContext(inner.access(), inner.user(), found.projectId(), atts, inner.contextPath(), inner.wikiPage(),
						inner.locale());
			}
			return formatter.render(text, inner, state, false);
		} finally {
			state.included.pop();
		}
	}

	/** {{collapse(Show, Hide)\ntext\n}}: links that show / hide the text (rendered without heading anchors). */
	private String collapse(FormatContext ctx, List<String> args, String text, State state) {
		byte[] b = new byte[4];
		RANDOM.nextBytes(b);
		String id = "collapse-" + HexFormat.of().formatHex(b);
		String show = !args.isEmpty() ? args.get(0) : msg(ctx, "button_show");
		String hide = args.size() > 1 ? args.get(1) : !args.isEmpty() ? args.get(0) : msg(ctx, "button_hide");
		return "<a id=\"" + id + "-show\" class=\"icon icon-collapsed collapsible\" href=\"#\"><span class=\"icon-label\">" + h(show)
				+ "</span></a>" + "<a id=\"" + id + "-hide\" class=\"icon icon-expanded collapsible\" style=\"display:none;\" hidden href=\"#\">"
				+ "<span class=\"icon-label\">" + h(hide) + "</span></a>" + "<div id=\"" + id
				+ "\" class=\"collapsed-text\" style=\"display:none;\" hidden>" + formatter.render(text, ctx, state, false) + "</div>";
	}

	/** {{thumbnail(image.png, size=300, title=Thumbnail)}}: a link to the attachment with its thumbnail. */
	private String thumbnail(FormatContext ctx, List<String> args) {
		Map<String, String> o = options(args, "size", "title");
		String filename = args.isEmpty() ? null : args.get(0);
		if (!present(filename)) {
			throw new MacroError(msg(ctx, "error_filename_required"));
		}
		String size = o.get("size");
		if (size != null && !size.matches("\\d+")) {
			throw new MacroError(msg(ctx, "error_invalid_size_parameter"));
		}
		long s = size == null ? 0 : toI(size);
		if (s <= 0) {
			s = 200;
		}
		long px = s;
		return ctx.attachments().stream().filter(a -> a.filename().equalsIgnoreCase(filename))
				.max(Comparator.comparing((FormatContext.AttachmentRef a) -> a.createdOn() == null ? Instant.EPOCH : a.createdOn())
						.thenComparing(FormatContext.AttachmentRef::id))
				.map(a -> {
					String title = o.containsKey("title") ? o.get("title")
							: a.filename() + (present(a.description()) ? " (" + a.description() + ")" : "");
					return "<a class=\"thumbnail\" title=\"" + h(title) + "\" href=\"" + h(ctx.contextPath() + "/attachments/" + a.id())
							+ "\"><img alt=\"" + h(a.filename()) + "\" src=\"" + h(ctx.contextPath() + "/attachments/thumbnail/" + a.id() + "/" + px)
							+ "\" /></a>";
				})
				.orElseThrow(() -> new MacroError(msg(ctx, "error_attachment_not_found").replace("%{name}", filename)));
	}

	/** {{issue(123, project=true, subject=false, tracker=false)}}: link_to_issue, or "#123" when not visible. */
	private String issue(FormatContext ctx, List<String> args) {
		Map<String, String> o = options(args, "project", "subject", "tracker");
		String id = args.isEmpty() ? "" : args.get(0);
		long n = toI(id);
		SqlFragment where = SqlFragment.join("AND", List.of(ctx.access().issueVisibleCondition(), SqlFragment.of("issues.id = ?", n)));
		Optional<String[]> issue = db.queryOne(where.toSql("select issues.id, issues.subject, issues.tracker_id, issues.status_id,"
				+ " issues.priority_id, t.name tracker, s.is_closed, projects.name pname from issues join projects on projects.id ="
				+ " issues.project_id join trackers t on t.id = issues.tracker_id join issue_statuses s on s.id = issues.status_id where"),
				r -> new String[] { String.valueOf(r.getLong("id")), r.getString("subject"), String.valueOf(r.getLong("tracker_id")),
						String.valueOf(r.getLong("status_id")), String.valueOf(r.getLong("priority_id")), r.getString("tracker"),
						String.valueOf(r.getBoolean("is_closed")), r.getString("pname") });
		if (issue.isEmpty()) {
			return h("#" + id);
		}
		String[] i = issue.get();
		boolean tracker = !"false".equals(o.get("tracker"));
		boolean subject = !"false".equals(o.get("subject"));
		boolean project = "true".equals(o.get("project"));
		String text = tracker ? i[5] + " #" + i[0] : "#" + i[0];
		String title = subject ? null : truncate(i[1], 60);
		String css = "issue tracker-" + i[2] + " status-" + i[3] + " priority-" + i[4] + (Boolean.parseBoolean(i[6]) ? " closed" : "");
		String s = "<a class=\"" + css + "\"" + (title == null ? "" : " title=\"" + h(title) + "\"") + " href=\""
				+ h(ctx.contextPath() + "/issues/" + i[0]) + "\">" + h(text) + "</a>" + (subject ? h(": " + i[1]) : "");
		return project ? h(i[7] + " - ") + s : s;
	}

	/** String#truncate: at most n characters, "..." included. */
	private static String truncate(String s, int n) {
		return s.length() <= n ? s : s.substring(0, n - 3) + "...";
	}

	/** {{recent_pages(days=3, limit=5, time=true, project=x, include_subprojects=true)}}. */
	private String recentPages(FormatContext ctx, List<String> args) {
		Map<String, String> o = options(args, "days", "limit", "time", "project", "include_subprojects");
		Long project;
		if (present(o.get("project"))) {
			project = db.queryOne(PreparedSql.of("select id from projects where identifier = ? order by id limit 1", o.get("project")),
					r -> r.getLong(1)).orElse(null);
		} else {
			project = ctx.projectId();
		}
		if (project == null) {
			return "";
		}
		long days = present(o.get("days")) ? toI(o.get("days")) : 7;
		Long limit = o.containsKey("limit") && present(o.get("limit")) ? toI(o.get("limit")) : null;
		boolean time = "true".equals(o.get("time"));
		List<Long> ids = new ArrayList<>();
		if ("true".equals(o.get("include_subprojects"))) {
			long p = project;
			db.queryList(PreparedSql.of("select c.id from projects p join projects c on c.lft >= p.lft and c.rgt <= p.rgt where p.id = ?"
					+ " order by c.lft", p), r -> r.getLong(1)).stream().filter(id -> ctx.access().allowedTo("view_wiki_pages", id)).forEach(ids::add);
		} else if (ctx.access().allowedTo("view_wiki_pages", project)) {
			ids.add(project);
		}
		if (ids.isEmpty()) {
			return "";
		}
		Instant since = Instant.now().minus(Duration.ofDays(days));
		String in = String.join(",", ids.stream().map(x -> "?").toList());
		List<Object> params = new ArrayList<>(ids);
		params.add(since);
		record R(String title, long projectId, Instant updatedOn) {
		}
		List<R> pages = db.queryList(PreparedSql.of("select p.title, w.project_id, c.updated_on from wiki_pages p join wikis w on w.id ="
				+ " p.wiki_id join wiki_contents c on c.page_id = p.id where w.project_id in (" + in + ") and c.updated_on >= ?"
				+ " order by c.updated_on desc, p.id desc" + (limit == null ? "" : " limit " + Math.max(0, limit)), params.toArray()),
				r -> new R(r.getString("title"), r.getLong("project_id"), r.getInstant("updated_on")));
		StringBuilder s = new StringBuilder("<ul>");
		for (R p : pages) {
			s.append("<li><a href=\"").append(h(pagePath(ctx, p.projectId(), p.title()))).append("\">")
					.append(h(WikiService.prettyTitle(p.title()))).append("</a>");
			if (time) {
				s.append(" (").append(h(timeAgo(ctx, p.updatedOn()))).append(")");
			}
			s.append("</li>");
		}
		return s.append("</ul>").toString();
	}

	/** time_ago_in_words (Rails' distance_of_time_in_words, without seconds). */
	static String timeAgo(FormatContext ctx, Instant from) {
		long minutes = Math.round(Duration.between(from, Instant.now()).abs().getSeconds() / 60.0);
		boolean ja = ctx.locale().startsWith("ja");
		if (minutes <= 1) {
			return minutes == 0 ? (ja ? "1分以内" : "less than a minute") : (ja ? "1分" : "1 minute");
		}
		if (minutes < 45) {
			return ja ? minutes + "分" : minutes + " minutes";
		}
		if (minutes < 90) {
			return ja ? "約1時間" : "about 1 hour";
		}
		if (minutes < 1440) {
			long h = Math.round(minutes / 60.0);
			return ja ? "約" + h + "時間" : "about " + h + " hours";
		}
		if (minutes < 2520) {
			return ja ? "1日" : "1 day";
		}
		if (minutes < 43200) {
			long d = Math.round(minutes / 1440.0);
			return ja ? d + "日" : d + " days";
		}
		if (minutes < 86400) {
			long mo = Math.round(minutes / 43200.0);
			return ja ? "約" + mo + "ヶ月" : "about " + mo + " month" + (mo == 1 ? "" : "s");
		}
		if (minutes < 525600) {
			long mo = Math.round(minutes / 43200.0);
			return ja ? mo + "ヶ月" : mo + " months";
		}
		long years = minutes / 525600;
		long rest = minutes % 525600;
		if (rest < 131400) {
			return ja ? "約" + years + "年" : "about " + years + " year" + (years == 1 ? "" : "s");
		}
		if (rest < 394200) {
			return ja ? years + "年以上" : "over " + years + " year" + (years == 1 ? "" : "s");
		}
		return ja ? "約" + (years + 1) + "年" : "almost " + (years + 1) + " years";
	}

	// ---- messages and escaping -----------------------------------------------------------------------

	private static final Map<String, String> EN = Map.ofEntries(
			Map.entry("error_can_not_execute_macro_html", "Error executing the <strong>%{name}</strong> macro (%{error})"),
			Map.entry("error_macro_does_not_accept_block", "This macro does not accept a block of text"),
			Map.entry("error_childpages_macro_no_argument", "With no argument, this macro can be called from wiki pages only"),
			Map.entry("error_circular_inclusion", "Circular inclusion detected"),
			Map.entry("error_page_not_found", "Page not found"),
			Map.entry("error_filename_required", "Filename required"),
			Map.entry("error_invalid_size_parameter", "Invalid size parameter"),
			Map.entry("error_attachment_not_found", "Attachment %{name} not found"),
			Map.entry("label_table_of_contents", "Table of contents"),
			Map.entry("button_show", "Show"),
			Map.entry("button_hide", "Hide"));

	private static final Map<String, String> JA = Map.ofEntries(
			Map.entry("error_can_not_execute_macro_html", "マクロ <strong>%{name}</strong> の実行中にエラーが発生しました (%{error})"),
			Map.entry("error_macro_does_not_accept_block", "このマクロにはテキストブロックを渡せません"),
			Map.entry("error_childpages_macro_no_argument", "Wikiページ以外から呼び出す場合は引数が必要です"),
			Map.entry("error_circular_inclusion", "挿入対象ページの循環参照"),
			Map.entry("error_page_not_found", "ページが見つかりません"),
			Map.entry("error_filename_required", "ファイル名が必要です"),
			Map.entry("error_invalid_size_parameter", "sizeパラメータが無効です"),
			Map.entry("error_attachment_not_found", "添付ファイル %{name} が見つかりません"),
			Map.entry("label_table_of_contents", "目次"),
			Map.entry("button_show", "表示"),
			Map.entry("button_hide", "隠す"));

	/** Redmine's message in the viewer's language (English for others). */
	static String msg(FormatContext ctx, String key) {
		Map<String, String> m = ctx.locale().startsWith("ja") ? JA : EN;
		return Objects.requireNonNullElse(m.get(key), EN.get(key));
	}

	/** ERB::Util.html_escape. */
	static String h(String s) {
		if (s == null) {
			return "";
		}
		StringBuilder b = new StringBuilder(s.length());
		for (char c : s.toCharArray()) {
			switch (c) {
			case '&' -> b.append("&amp;");
			case '<' -> b.append("&lt;");
			case '>' -> b.append("&gt;");
			case '"' -> b.append("&quot;");
			case '\'' -> b.append("&#39;");
			default -> b.append(c);
			}
		}
		return b.toString();
	}

	/** A path segment as Rails' url_for writes it: unreserved, sub-delims, ":" and "@" kept. */
	static String segment(String s) {
		StringBuilder b = new StringBuilder();
		for (byte x : s.getBytes(StandardCharsets.UTF_8)) {
			char c = (char) (x & 0xff);
			if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || "-._~!$&'()*+,;=:@".indexOf(c) >= 0) {
				b.append(c);
			} else {
				b.append('%').append(String.format("%02X", x & 0xff));
			}
		}
		return b.toString();
	}

	/** A query value as Rails writes it (spaces as "+"). */
	static String query(String s) {
		return URLEncoder.encode(s, StandardCharsets.UTF_8);
	}
}
