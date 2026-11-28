/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.format;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.permission.SqlFragment;

/**
 * Redmine's links in texts ({@code parse_wiki_links} and {@code parse_redmine_links}), applied to
 * the text outside {@code pre}, {@code code} and {@code a}: issues ({@code #12}, {@code ##12},
 * {@code #12#note-3}, {@code #note-3}), {@code attachment:name}, users ({@code user:login},
 * {@code user#3}, {@code @login}), {@code project:} / {@code version:} and wiki pages
 * ({@code [[Page]]}). {@code !} before a link keeps the text. Documents, forums, news, messages
 * and repositories (commit, source, r123) come later and stay as text.
 */
final class RedmineLinks {

	/** LINKS_RE without the a-tag alternative (text nodes only). */
	private static final Pattern LINKS = Pattern.compile(
			"(?<leading>[\\s(,\\-\\[>]|^)"
					+ "(?<esc>!)?"
					+ "(?<pp>(?<pi>[a-z0-9\\-_]+):)?"
					+ "(?<prefix>attachment|document|version|forum|news|message|project|commit|source|export|user)?"
					+ "(?:"
					+ "(?:(?:(?<sepa>##?)|(?:(?<rp>(?<ri>[a-z0-9\\-_]+)\\|)?(?<sepb>r)))"
					+ "(?<ida>(?:\\d+|note))(?<cs>(?:#note)?-(?<cid>\\d+))?)"
					+ "|(?:(?<sepc>:)(?<idb>[^\"\\s<>][^\\s<>]*?|\"[^\"]+?\"))"
					+ "|(?:(?<sepd>@)(?<idc>[A-Za-z0-9_\\-@.]*?))"
					+ ")"
					+ "(?=(?=[\\p{P}$+<=>^`|~][^A-Za-z0-9_/])|,|\\s|\\]|<|$)",
			Pattern.MULTILINE);

	private static final Pattern WIKI = Pattern.compile("(!)?(\\[\\[([^\\n|]+?)(\\|([^\\n|]+?))?\\]\\])");

	private final Database db;
	private final FormatContext ctx;

	RedmineLinks(Database db, FormatContext ctx) {
		this.db = db;
		this.ctx = ctx;
	}

	void apply(Element root) {
		List<TextNode> texts = new ArrayList<>();
		collect(root, texts);
		for (TextNode t : texts) {
			replace(t);
		}
	}

	private static void collect(Node node, List<TextNode> out) {
		for (Node child : node.childNodes()) {
			if (child instanceof TextNode t) {
				out.add(t);
			} else if (child instanceof Element e && !e.normalName().equals("pre") && !e.normalName().equals("code")
					&& !e.normalName().equals("a")) {
				collect(e, out);
			}
		}
	}

	/** Rewrites one text node into text and links (HTML built here, then parsed back). */
	private void replace(TextNode t) {
		String text = t.getWholeText();
		if (text.indexOf('#') < 0 && text.indexOf(':') < 0 && text.indexOf('@') < 0 && text.indexOf('[') < 0 && text.indexOf('r') < 0) {
			return;
		}
		StringBuilder html = new StringBuilder();
		boolean changed = false;
		// wiki links first, on the plain text
		Matcher w = WIKI.matcher(text);
		int pos = 0;
		List<Object> parts = new ArrayList<>(); // String (text) or String[]{html}
		while (w.find()) {
			parts.add(text.substring(pos, w.start()));
			String link = w.group(1) == null ? wikiLink(w.group(3), w.group(5)) : null;
			if (link != null) {
				parts.add(new String[] { link });
				changed = true;
			} else {
				parts.add(w.group(2)); // escaped or no wiki: the text without "!"
				changed |= w.group(1) != null;
			}
			pos = w.end();
		}
		parts.add(text.substring(pos));
		for (Object part : parts) {
			if (part instanceof String[] h) {
				html.append(h[0]);
				continue;
			}
			String s = (String) part;
			// "<" stands for the tag that follows the text in Redmine's HTML string
			Matcher m = LINKS.matcher(s + "<");
			int p = 0;
			while (m.find()) {
				if (m.end() > s.length()) {
					break;
				}
				html.append(esc(s.substring(p, m.start())));
				String leading = m.group("leading");
				String link = m.group("esc") == null ? link(m) : null;
				String keep = nz(m.group("pp")) + nz(m.group("prefix")) + nz(m.group("rp")) + nz(sep(m)) + nz(identifier(m)) + nz(m.group("cs"));
				html.append(esc(leading)).append(link != null ? link : esc(keep));
				changed |= link != null || m.group("esc") != null;
				p = m.end();
			}
			html.append(esc(s.substring(p)));
		}
		if (!changed) {
			return;
		}
		Element holder = new Element("span");
		holder.html(html.toString());
		List<Node> nodes = new ArrayList<>(holder.childNodes());
		for (Node n : nodes) {
			t.before(n);
		}
		t.remove();
	}

	private static String sep(Matcher m) {
		for (String g : List.of("sepa", "sepb", "sepc", "sepd")) {
			if (m.group(g) != null) {
				return m.group(g);
			}
		}
		return null;
	}

	private static String identifier(Matcher m) {
		for (String g : List.of("ida", "idb", "idc")) {
			if (m.group(g) != null) {
				return m.group(g);
			}
		}
		return null;
	}

	/** The HTML of a link, or null when Redmine leaves the text. */
	private String link(Matcher m) {
		String prefix = m.group("prefix");
		String sep = sep(m);
		String id = identifier(m);
		String cid = m.group("cid");
		String suffix = nz(m.group("cs"));
		Long project = ctx.projectId();
		if (m.group("pi") != null) {
			project = projectByIdentifier(m.group("pi")).orElse(null);
		}
		if (prefix == null && sep.equals("r")) {
			return null; // repositories: P2
		}
		if (sep.equals("#") || sep.equals("##")) {
			if (prefix == null) {
				if (id.matches("\\d+") && String.valueOf(Long.parseLong(id)).equals(id)) {
					return issueLink(Long.parseLong(id), sep.equals("##"), suffix, cid);
				}
				if (id.equals("note") && cid != null) {
					return "<a href=\"#note-" + cid + "\">" + esc("#note-" + cid) + "</a>";
				}
				return null;
			}
			long oid = id.matches("\\d+") ? Long.parseLong(id) : 0;
			return switch (prefix) {
			case "version" -> versionLink(oid, null, null);
			case "project" -> projectLink("projects.id = ?", oid);
			case "user" -> userLink("id = ?", oid, false);
			default -> null; // document, message, forum, news: P2
			};
		}
		if (sep.equals(":")) {
			String name = id.startsWith("\"") && id.endsWith("\"") && id.length() > 1 ? id.substring(1, id.length() - 1) : id;
			return switch (prefix == null ? "" : prefix) {
			case "attachment" -> attachmentLink(name);
			case "version" -> project == null ? null : versionLink(0, project, name);
			case "project" -> projectLink("(projects.identifier = ? OR lower(projects.name) = ?)", name.toLowerCase(Locale.ROOT),
					name.toLowerCase(Locale.ROOT));
			case "user" -> userLink("lower(login) = ?", name.toLowerCase(Locale.ROOT), false);
			default -> null;
			};
		}
		if (sep.equals("@")) {
			String name = id.startsWith("\"") && id.endsWith("\"") && id.length() > 1 ? id.substring(1, id.length() - 1) : id;
			return userLink("lower(login) = ?", name.toLowerCase(Locale.ROOT), true);
		}
		return null;
	}

	private String issueLink(long id, boolean full, String suffix, String cid) {
		SqlFragment where = SqlFragment.join("AND", List.of(ctx.access().issueVisibleCondition(), SqlFragment.of("issues.id = ?", id)));
		Optional<String[]> issue = db.queryOne(where.toSql("select issues.id, issues.subject, issues.tracker_id, issues.status_id,"
				+ " issues.priority_id, t.name tracker, s.name status, s.is_closed from issues join projects on projects.id = issues.project_id"
				+ " join trackers t on t.id = issues.tracker_id join issue_statuses s on s.id = issues.status_id where"),
				r -> new String[] { r.getString("subject"), String.valueOf(r.getLong("tracker_id")), String.valueOf(r.getLong("status_id")),
						String.valueOf(r.getLong("priority_id")), r.getString("tracker"), r.getString("status"),
						String.valueOf(r.getBoolean("is_closed")) });
		if (issue.isEmpty()) {
			return null;
		}
		String[] i = issue.get();
		String css = "issue tracker-" + i[1] + " status-" + i[2] + " priority-" + i[3] + (Boolean.parseBoolean(i[6]) ? " closed" : "");
		String url = ctx.contextPath() + "/issues/" + id + (cid != null ? "#note-" + cid : "");
		String text = full ? i[4] + " #" + id + suffix + ": " + i[0] : "#" + id + suffix;
		String subject = i[0].length() > 100 ? i[0].substring(0, 97) + "..." : i[0];
		String title = full ? "Status: " + i[5] : i[4] + ": " + subject + " (" + i[5] + ")";
		return "<a class=\"" + css + "\" title=\"" + esc(title) + "\" href=\"" + esc(url) + "\">" + esc(text) + "</a>";
	}

	/** Attachment.latest_attach: the newest attachment with this name (case-insensitive). */
	private String attachmentLink(String name) {
		return ctx.attachments().stream().filter(a -> a.filename().equalsIgnoreCase(name))
				.max(Comparator.comparing((FormatContext.AttachmentRef a) -> a.createdOn() == null ? java.time.Instant.EPOCH : a.createdOn())
						.thenComparing(FormatContext.AttachmentRef::id))
				.map(a -> "<a class=\"attachment\" href=\"" + esc(ctx.contextPath() + "/attachments/" + a.id()) + "\">" + esc(a.filename())
						+ "</a>")
				.orElse(null);
	}

	/** User.visible: active users (all for an administrator); a link when active. */
	private String userLink(String condition, Object arg, boolean mention) {
		boolean admin = ctx.access().admin();
		Optional<String[]> u = db.queryOne(PreparedSql.of("select id, firstname, lastname, login, status from users where type = 'User' and "
				+ condition + (admin ? "" : " and status = 1") + " order by id", arg), r -> new String[] { String.valueOf(r.getLong("id")),
						r.getString("firstname"), r.getString("lastname"), r.getString("login"), String.valueOf(r.getInt("status")) });
		if (u.isEmpty() || !usersVisible(Long.parseLong(u.get()[0]))) {
			return null;
		}
		String[] x = u.get();
		String name = ((x[1] == null ? "" : x[1]) + " " + (x[2] == null ? "" : x[2])).strip();
		if (name.isEmpty()) {
			name = x[3];
		}
		if (mention) {
			name = "@" + name;
		}
		if (!"1".equals(x[4]) && !admin) {
			return esc(name);
		}
		String status = switch (x[4]) {
		case "1" -> "active";
		case "2" -> "registered";
		case "3" -> "locked";
		default -> "";
		};
		return "<a class=\"user " + status + (mention ? " user-mention" : "") + "\" href=\"" + esc(ctx.contextPath() + "/users/" + x[0])
				+ "\">" + esc(name) + "</a>";
	}

	/** Principal.visible: everyone when a role says "all", else the user and members of visible projects. */
	private boolean usersVisible(long userId) {
		if (ctx.access().admin() || ctx.user() != null && ctx.user().id() == userId) {
			return true;
		}
		Long me = ctx.user() == null ? null : ctx.user().id();
		boolean all;
		if (me != null && !ctx.access().memberProjectIds().isEmpty()) {
			all = db.queryOne(PreparedSql.of("select count(*) from members m join member_roles mr on mr.member_id = m.id join roles r"
					+ " on r.id = mr.role_id where m.user_id = ? and r.users_visibility = 'all'", me), r -> r.getLong(1)).orElse(0L) > 0;
		} else {
			all = db.queryOne(PreparedSql.of("select users_visibility from roles where builtin = ?", me == null ? 2 : 1),
					r -> r.getString(1)).map("all"::equals).orElse(false);
		}
		if (all) {
			return true;
		}
		SqlFragment visible = ctx.access().projectCondition("view_project");
		return db.queryOne(visible.toSql("select count(*) from members m join projects on projects.id = m.project_id where")
				.append("and m.user_id = ?", userId), r -> r.getLong(1)).orElse(0L) > 0;
	}

	private String projectLink(String condition, Object... args) {
		SqlFragment where = SqlFragment.join("AND", List.of(ctx.access().projectCondition("view_project"),
				SqlFragment.of(condition, args)));
		return db.queryOne(where.toSql("select projects.identifier, projects.name from projects where").append("order by projects.id"),
				r -> "<a class=\"project\" href=\"" + esc(ctx.contextPath() + "/projects/" + r.getString(1)) + "\">" + esc(r.getString(2))
						+ "</a>")
				.orElse(null);
	}

	private Optional<Long> projectByIdentifier(String identifier) {
		SqlFragment where = SqlFragment.join("AND", List.of(ctx.access().projectCondition("view_project"),
				SqlFragment.of("projects.identifier = ?", identifier)));
		return db.queryOne(where.toSql("select projects.id from projects where"), r -> r.getLong(1));
	}

	/** Version.visible (issues viewable in its project), by id or by name in a project. */
	private String versionLink(long id, Long projectId, String name) {
		SqlFragment by = name == null ? SqlFragment.of("versions.id = ?", id)
				: SqlFragment.of("versions.project_id = ? AND versions.name = ?", projectId, name);
		SqlFragment where = SqlFragment.join("AND", List.of(ctx.access().projectCondition("view_issues"), by));
		return db.queryOne(where.toSql("select versions.id, versions.name from versions join projects on projects.id = versions.project_id"
				+ " where").append("order by versions.id"), r -> "<a class=\"version\" href=\""
						+ esc(ctx.contextPath() + "/versions/" + r.getLong(1)) + "\">" + esc(r.getString(2)) + "</a>")
				.orElse(null);
	}

	/** parse_wiki_links for one [[page|title]]; null when the project or its wiki is not there. */
	private String wikiLink(String page, String title) {
		if (page.startsWith("#") && page.length() > 1) {
			String anchor = TextFormatter.anchorName(page.substring(1));
			return "<a class=\"wiki-page\" href=\"#" + esc(anchor) + "\">" + (title != null && !title.isEmpty() ? esc(title) : esc(page))
					+ "</a>";
		}
		Long project = ctx.projectId();
		String identifier = null;
		Matcher pm = Pattern.compile("^([^:]+):(.*)$").matcher(page);
		if (pm.matches()) {
			identifier = pm.group(1);
			page = pm.group(2);
			String ident = identifier;
			project = db.queryOne(PreparedSql.of("select id from projects where identifier = ? order by id", ident), r -> r.getLong(1))
					.or(() -> db.queryOne(PreparedSql.of("select id from projects where name = ? order by id", ident), r -> r.getLong(1)))
					.orElse(null);
			if (page.isBlank() && title == null) {
				title = identifier;
			}
		}
		if (project == null || !ctx.access().allowedTo("view_wiki_pages", project)) {
			return null;
		}
		long pid = project;
		Optional<Long> wiki = db.queryList(PreparedSql.of("select id from wikis where project_id = ? order by id", pid), r -> r.getLong(1))
				.stream().findFirst();
		if (wiki.isEmpty()) {
			return null;
		}
		String anchor = null;
		Matcher am = Pattern.compile("^(.+?)#(.+)$").matcher(page);
		if (am.matches()) {
			page = am.group(1);
			anchor = TextFormatter.anchorName(am.group(2));
		}
		String titleized = page.isBlank() ? null : titleize(page);
		String lookup = titleized != null ? titleized
				: db.queryOne(PreparedSql.of("select start_page from wikis where id = ?", wiki.get()), r -> r.getString(1)).map(RedmineLinks::titleize)
						.orElse("Wiki");
		// find_page: by title, else through a redirect (the page it leads to)
		Optional<Long> found = db.queryOne(PreparedSql.of("select id from wiki_pages where wiki_id = ? and lower(title) = lower(?) order by id"
				+ " limit 1", wiki.get(), lookup), r -> r.getLong(1));
		if (found.isEmpty()) {
			found = db.queryOne(PreparedSql.of("select p.id from wiki_redirects r join wiki_pages p on p.wiki_id = r.redirects_to_wiki_id"
					+ " and lower(p.title) = lower(r.redirects_to) where r.wiki_id = ? and lower(r.title) = lower(?) order by r.id, p.id limit 1",
					wiki.get(), lookup), r -> r.getLong(1));
		}
		boolean exists = found.isPresent();
		FormatContext.WikiPageRef self = ctx.wikiPage();
		if (anchor != null && !anchor.isEmpty() && exists && self != null && found.get() == self.id()) {
			return "<a class=\"wiki-page\" href=\"#" + esc(anchor) + "\">" + (title != null && !title.isEmpty() ? esc(title) : esc(page)) + "</a>";
		}
		String ident = db.queryOne(PreparedSql.of("select identifier from projects where id = ?", pid), r -> r.getString(1)).orElseThrow();
		// parent: a missing page linked from the current version of a page of the same project
		String parent = !exists && self != null && self.currentVersion() && Objects.equals(ctx.projectId(), project) ? self.title() : null;
		String url = ctx.contextPath() + "/projects/" + ident + "/wiki" + (titleized == null ? "" : "/" + urlPart(titleized))
				+ (parent == null ? "" : "?parent=" + URLEncoder.encode(parent, StandardCharsets.UTF_8))
				+ (anchor == null || anchor.isEmpty() ? "" : "#" + anchor);
		String text = title != null && !title.isEmpty() ? esc(title) : esc(page);
		return "<a class=\"wiki-page" + (exists ? "" : " new") + "\" href=\"" + esc(url) + "\">" + text + "</a>";
	}

	/** Wiki.titleize. */
	static String titleize(String title) {
		String t = title.replaceAll("\\s+", "_").replaceAll("[,./?;|:]", "");
		return t.isEmpty() ? t : t.substring(0, 1).toUpperCase(Locale.ROOT) + t.substring(1);
	}

	private static String urlPart(String s) {
		return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
	}

	static String esc(String s) {
		if (s == null) {
			return "";
		}
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}
}
