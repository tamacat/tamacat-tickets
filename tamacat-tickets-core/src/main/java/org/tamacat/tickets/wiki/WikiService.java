/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.wiki;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.Row;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.user.UserNames;

/**
 * Reading a project's wiki (T-201), as Redmine's {@code Wiki}, {@code WikiPage}, {@code WikiContent}
 * and {@code WikiContentVersion}: finding a page by title (case-insensitive, through
 * {@code wiki_redirects}), the page list, a version, the history and the diff. The texts of
 * versions are read and written as Redmine does ({@code compression} {@code gzip}: zlib deflate).
 */
public final class WikiService {

	/** {@code wikis}. */
	public record Wiki(long id, long projectId, String startPage) {
	}

	/** {@code wiki_pages} with the latest version (without its text). */
	public record Page(long id, long wikiId, String title, Long parentId, boolean isProtected, Instant createdOn, Long contentId,
			Integer version, Instant updatedOn) {

		public String prettyTitle() {
			return WikiService.prettyTitle(title);
		}
	}

	/** A page found by title: {@code redirected} when the title was an old one ({@code page_found_with_redirect?}). */
	public record Found(Page page, boolean redirected) {
	}

	/** A version of a page: the latest is {@code wiki_contents}, the others {@code wiki_content_versions}. */
	public record Version(int version, String text, Long authorId, String authorName, String comments, Instant updatedOn) {
	}

	/** A line of the history (no text). */
	public record HistoryEntry(int version, Long authorId, String authorName, String comments, Instant updatedOn) {
	}

	private final Database db;
	private final ProjectRepository projects;

	public WikiService(Database db) {
		this.db = Objects.requireNonNull(db, "db");
		this.projects = new ProjectRepository(db);
	}

	// ---- names -------------------------------------------------------------------------------

	/** Wiki.titleize: spaces to "_", no {@code ,./?;|:}, the first letter upper case. */
	public static String titleize(String title) {
		if (title == null) {
			return null;
		}
		String t = title.replaceAll("[ \\t\\r\\n\\f\\x0B]+", "_").replaceAll("[,./?;|:]", "");
		return t.isEmpty() ? t : t.substring(0, t.offsetByCodePoints(0, 1)).toUpperCase(Locale.ROOT) + t.substring(t.offsetByCodePoints(0, 1));
	}

	/** WikiPage.pretty_title. */
	public static String prettyTitle(String title) {
		return title == null ? null : title.replace('_', ' ');
	}

	// ---- the texts of versions ----------------------------------------------------------------

	/** WikiContentVersion#text=: deflated when {@code Setting.wiki_compression} is {@code gzip}. */
	public static Stored store(String text, String compression) {
		byte[] plain = text.getBytes(StandardCharsets.UTF_8);
		if ("gzip".equals(compression)) {
			Deflater d = new Deflater(Deflater.BEST_COMPRESSION);
			try {
				d.setInput(plain);
				d.finish();
				java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
				byte[] buf = new byte[8192];
				while (!d.finished()) {
					out.write(buf, 0, d.deflate(buf));
				}
				return new Stored(out.toByteArray(), "gzip");
			} finally {
				d.end();
			}
		}
		return new Stored(plain, "");
	}

	public record Stored(byte[] data, String compression) {
	}

	/** WikiContentVersion#text. */
	public static String read(byte[] data, String compression) {
		if (data == null) {
			return "";
		}
		if (!"gzip".equals(compression)) {
			return new String(data, StandardCharsets.UTF_8);
		}
		Inflater inf = new Inflater();
		try {
			inf.setInput(data);
			java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
			byte[] buf = new byte[8192];
			while (!inf.finished()) {
				int n = inf.inflate(buf);
				if (n == 0 && (inf.needsInput() || inf.needsDictionary())) {
					break;
				}
				out.write(buf, 0, n);
			}
			return out.toString(StandardCharsets.UTF_8);
		} catch (DataFormatException e) {
			throw new IllegalStateException("a wiki version cannot be inflated", e);
		} finally {
			inf.end();
		}
	}

	// ---- finding --------------------------------------------------------------------------------

	/** The project (Redmine's find_wiki: by identifier or id); each action then checks its permission. */
	public Project project(String key, AccessControl access) {
		return projects.find(key).orElseThrow(() -> new NotFoundException("project " + key));
	}

	public Optional<Wiki> wiki(long projectId) {
		return db.queryOne(PreparedSql.of("select id, project_id, start_page from wikis where project_id = ? order by id limit 1", projectId),
				r -> new Wiki(r.getLong("id"), r.getLong("project_id"), r.getString("start_page")));
	}

	public Optional<Wiki> wikiById(long wikiId) {
		return db.queryOne(PreparedSql.of("select id, project_id, start_page from wikis where id = ?", wikiId),
				r -> new Wiki(r.getLong("id"), r.getLong("project_id"), r.getString("start_page")));
	}

	static final String PAGE_COLUMNS = "p.id, p.wiki_id, p.title, p.parent_id, p.protected, p.created_on, c.id as content_id, c.version,"
			+ " c.updated_on";
	static final String PAGE_FROM = " from wiki_pages p left join wiki_contents c on c.page_id = p.id";

	static Page page(Row r) throws java.sql.SQLException {
		return new Page(r.getLong("id"), r.getLong("wiki_id"), r.getString("title"), r.getNullableLong("parent_id"), r.getBoolean("protected"),
				r.getInstant("created_on"), r.getNullableLong("content_id"), r.getNullableInt("version"), r.getInstant("updated_on"));
	}

	public Optional<Page> page(long pageId) {
		return db.queryOne(PreparedSql.of("select " + PAGE_COLUMNS + PAGE_FROM + " where p.id = ?", pageId), WikiService::page);
	}

	/** Wiki#find_page: blank is the start page; else by title, then by a redirect. */
	public Optional<Found> find(Wiki wiki, String title, boolean withRedirect) {
		String t = titleize(title == null || title.isBlank() ? wiki.startPage() : title);
		Optional<Page> p = db.queryOne(PreparedSql.of("select " + PAGE_COLUMNS + PAGE_FROM + " where p.wiki_id = ? and lower(p.title) = lower(?)"
				+ " order by p.id limit 1", wiki.id(), t), WikiService::page);
		if (p.isPresent() || !withRedirect) {
			return p.map(x -> new Found(x, false));
		}
		record R(long toWiki, String to) {
		}
		Optional<R> redirect = db.queryOne(PreparedSql.of("select redirects_to_wiki_id, redirects_to from wiki_redirects where wiki_id = ?"
				+ " and lower(title) = lower(?) order by id limit 1", wiki.id(), t), r -> new R(r.getLong(1), r.getString(2)));
		return redirect.flatMap(r -> wikiById(r.toWiki()).flatMap(w -> find(w, r.to(), false))).map(x -> new Found(x.page(), true));
	}

	/** The pages of a wiki ({@code LOWER(title)} order), with their latest version. */
	public List<Page> pages(long wikiId) {
		return db.queryList(PreparedSql.of("select " + PAGE_COLUMNS + PAGE_FROM + " where p.wiki_id = ? order by lower(p.title), p.id", wikiId),
				WikiService::page);
	}

	/** Parents up to the root (acts_as_tree ancestors), the nearest first. */
	public List<Page> ancestors(Page page) {
		List<Page> out = new ArrayList<>();
		Long parent = page.parentId();
		while (parent != null && out.size() < 100) {
			Optional<Page> p = page(parent);
			if (p.isEmpty()) {
				break;
			}
			out.add(p.get());
			parent = p.get().parentId();
		}
		return out;
	}

	/** The pages below (children, their children, ...). */
	public List<Page> descendants(Page page) {
		List<Page> out = new ArrayList<>();
		List<Long> level = List.of(page.id());
		while (!level.isEmpty() && out.size() < 10_000) {
			List<Long> next = new ArrayList<>();
			for (long id : level) {
				for (Page c : children(id)) {
					out.add(c);
					next.add(c.id());
				}
			}
			level = next;
		}
		return out;
	}

	public List<Page> children(long pageId) {
		return db.queryList(PreparedSql.of("select " + PAGE_COLUMNS + PAGE_FROM + " where p.parent_id = ? order by p.title, p.id", pageId),
				WikiService::page);
	}

	// ---- versions ---------------------------------------------------------------------------------

	private static final String USER_COLUMNS = "u.firstname, u.lastname, u.login";

	private static String userName(Row r, UserNames names) throws java.sql.SQLException {
		String login = r.getString("login");
		if (login == null && r.getString("lastname") == null) {
			return null;
		}
		return names.name(r.getString("firstname"), r.getString("lastname"), login);
	}

	/** WikiPage#content_for_version: the latest ({@code wiki_contents}) or one of {@code wiki_content_versions}. */
	public Optional<Version> version(Page page, Integer version) {
		UserNames names = UserNames.of(db);
		if (page.contentId() == null) {
			return Optional.empty();
		}
		if (version == null) {
			return db.queryOne(PreparedSql.of("select c.version, c.text, c.author_id, c.comments, c.updated_on, " + USER_COLUMNS
					+ " from wiki_contents c left join users u on u.id = c.author_id where c.id = ?", page.contentId()),
					r -> new Version(r.getInt("version"), r.getString("text") == null ? "" : r.getString("text"),
							r.getNullableLong("author_id"), userName(r, names), r.getString("comments"), r.getInstant("updated_on")));
		}
		return db.queryOne(PreparedSql.of("select v.version, v.data, v.compression, v.author_id, v.comments, v.updated_on, " + USER_COLUMNS
				+ " from wiki_content_versions v left join users u on u.id = v.author_id where v.wiki_content_id = ? and v.version = ?"
				+ " order by v.id limit 1", page.contentId(), version),
				r -> new Version(r.getInt("version"), read(r.getBytes("data"), r.getString("compression")), r.getNullableLong("author_id"),
						userName(r, names), r.getString("comments"), r.getInstant("updated_on")));
	}

	/** The version just before / after one ({@code previous} / {@code next}). */
	public Optional<Integer> neighbour(Page page, int version, boolean previous) {
		if (page.contentId() == null) {
			return Optional.empty();
		}
		return db.queryOne(PreparedSql.of("select version from wiki_content_versions where wiki_content_id = ? and version " + (previous ? "<" : ">")
				+ " ? order by version " + (previous ? "desc" : "asc") + " limit 1", page.contentId(), version), r -> r.getInt(1));
	}

	/** The number of versions (the history's count). */
	public long versionCount(Page page) {
		return page.contentId() == null ? 0 : db.queryOne(PreparedSql.of("select count(*) from wiki_content_versions where wiki_content_id = ?",
				page.contentId()), r -> r.getLong(1)).orElse(0L);
	}

	/** WikiController#history: the versions, the latest first, without the texts. */
	public List<HistoryEntry> history(Page page, int offset, int limit) {
		UserNames names = UserNames.of(db);
		if (page.contentId() == null) {
			return List.of();
		}
		return db.queryList(PreparedSql.of("select v.version, v.author_id, v.comments, v.updated_on, " + USER_COLUMNS
				+ " from wiki_content_versions v left join users u on u.id = v.author_id where v.wiki_content_id = ?"
				+ " order by v.version desc limit ? offset ?", page.contentId(), limit, offset),
				r -> new HistoryEntry(r.getInt("version"), r.getNullableLong("author_id"), userName(r, names), r.getString("comments"),
						r.getInstant("updated_on")));
	}

	/** The diff between two versions. */
	public record Diff(Version to, Version from, String html) {
	}

	/**
	 * WikiPage#diff: {@code version} (default the latest) against {@code versionFrom} (default the
	 * one before); the older is always "from". Empty when one of them is not there.
	 */
	public Optional<Diff> diff(Page page, Integer version, Integer versionFrom) {
		if (page.contentId() == null) {
			return Optional.empty();
		}
		Integer v = version != null ? version : page.version();
		Optional<Version> to = version(page, v);
		Optional<Version> from = versionFrom != null ? version(page, versionFrom)
				: to.flatMap(t -> neighbour(page, t.version(), true)).flatMap(p -> version(page, p));
		if (to.isEmpty() || from.isEmpty()) {
			return Optional.empty();
		}
		Version a = to.get();
		Version b = from.get();
		if (b.version() > a.version()) {
			Version x = a;
			a = b;
			b = x;
		}
		return Optional.of(new Diff(a, b, WikiDiff.toHtml(a.text(), b.text())));
	}

}
