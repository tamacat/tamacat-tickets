/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.wiki;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.wiki.WikiService.Page;
import org.tamacat.tickets.wiki.WikiService.Wiki;

/**
 * Changing a wiki (T-201), as Redmine's {@code WikiController} and the models behind it:
 * <ul>
 * <li>{@link #save}: {@code update} — a new page or a new version ({@code wiki_contents.version}
 * is the lock: a stale version is a conflict), the parent, the start page, attachments added and
 * deleted. Nothing is written when the text did not change (only the page's own changes).</li>
 * <li>{@link #rename}: the title, the parent, the start page, another project's wiki; old titles
 * redirect ({@code wiki_redirects}) unless asked not to.</li>
 * <li>{@link #protect}, {@link #destroy} (children kept as root pages, deleted or given another
 * parent), {@link #destroyVersion} and attachments ({@link #addAttachments},
 * {@link #deleteAttachment}).</li>
 * </ul>
 * New and changed contents are recorded as {@link org.tamacat.tickets.mail.MailEvents} for the notification mails (T-303).
 */
public final class WikiEditService {

	private final Database db;
	private final SettingsRepository settings;
	private final Clock clock;
	private final AttachmentService attachments;
	private final WikiService wikis;

	public WikiEditService(Database db, SettingsRepository settings, Clock clock, AttachmentService attachments) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.attachments = attachments;
		this.wikis = new WikiService(db);
	}

	/** The result of a save: the page (its title may differ from the one asked: titleized, redirected). */
	public record Saved(long pageId, String title, int version, boolean created, int failedUploads) {
	}

	/** What a user may do on a page ({@code editable?} and the permissions of the actions). */
	public record Rights(boolean view, boolean viewEdits, boolean edit, boolean rename, boolean delete, boolean protect,
			boolean manage, boolean deleteAttachments, boolean export) {
	}

	/** The rights on a page (or a new page, {@code page} null) of a project. */
	public static Rights rights(AccessControl access, long projectId, Page page) {
		boolean editable = page == null || !page.isProtected() || access.allowedTo("protect_wiki_pages", projectId);
		return new Rights(access.allowedTo("view_wiki_pages", projectId), access.allowedTo("view_wiki_edits", projectId),
				editable && access.allowedTo("edit_wiki_pages", projectId),
				editable && (access.allowedTo("rename_wiki_pages", projectId) || access.allowedTo("manage_wiki", projectId)),
				editable && access.allowedTo("delete_wiki_pages", projectId), access.allowedTo("protect_wiki_pages", projectId),
				access.allowedTo("manage_wiki", projectId),
				editable && access.allowedTo("delete_wiki_pages_attachments", projectId), access.allowedTo("export_wiki_pages", projectId));
	}

	private record Ctx(UserAccount user, AccessControl access, Project project, Wiki wiki) {
	}

	private Ctx ctx(String projectKey, UserAccount user, String permission) {
		AccessControl access = AccessControl.forUser(db, user);
		Project p = wikis.project(projectKey, access);
		Wiki wiki = wikis.wiki(p.id()).orElseThrow(() -> new NotFoundException("wiki of " + projectKey));
		if (!access.allowedTo(permission, p.id())) {
			throw new ForbiddenException();
		}
		return new Ctx(user, access, p, wiki);
	}

	private Page existing(Ctx c, String title) {
		return wikis.find(c.wiki(), title, true).map(WikiService.Found::page).orElseThrow(() -> new NotFoundException("wiki page " + title));
	}

	private static boolean editable(Ctx c, Page page) {
		return page == null || !page.isProtected() || c.access().allowedTo("protect_wiki_pages", c.project().id());
	}

	private Instant now() {
		return clock.instant().truncatedTo(ChronoUnit.SECONDS);
	}

	// =========================================================================================
	// save (update)
	// =========================================================================================

	/**
	 * Creates or updates a page. {@code params}: {@code text}, {@code comments}, {@code version}
	 * (the version the text was edited from), {@code parent_id}, {@code is_start_page},
	 * {@code deleted_attachment_ids}, {@code uploads} ([{token, filename, description}]).
	 */
	public Saved save(String projectKey, String title, UserAccount user, Map<String, Object> params) {
		Ctx c = ctx(projectKey, user, "edit_wiki_pages");
		Optional<Page> found = wikis.find(c.wiki(), title, true).map(WikiService.Found::page);
		Page page = found.orElse(null);
		if (!editable(c, page)) {
			throw new ForbiddenException();
		}
		boolean created = page == null;
		String newTitle = created ? WikiService.titleize(title == null || title.isBlank() ? c.wiki().startPage() : title) : page.title();
		long projectId = c.project().id();

		// safe attributes of the page
		Long parentId = page == null ? null : page.parentId();
		boolean renameAllowed = created || c.access().allowedTo("rename_wiki_pages", projectId);
		if (renameAllowed && params.containsKey("parent_id")) {
			parentId = idOrNull(params.get("parent_id"));
		}
		Boolean startPage = null;
		if (params.containsKey("is_start_page") && c.access().allowedTo("manage_wiki", projectId)) {
			startPage = truthy(params.get("is_start_page"));
		}
		List<AttachmentService.Attachment> deleted = new ArrayList<>();
		boolean attachmentsDeletable = editable(c, page) && c.access().allowedTo("delete_wiki_pages_attachments", projectId);
		if (page != null && attachments != null && attachmentsDeletable && params.get("deleted_attachment_ids") instanceof Collection<?> ids) {
			for (Object x : ids) {
				Long v = idOrNull(x);
				if (v != null) {
					attachments.find(v).filter(a -> "WikiPage".equals(a.containerType()) && Long.valueOf(page.id()).equals(a.containerId()))
							.filter(a -> deleted.stream().noneMatch(d -> d.id() == a.id())).ifPresent(deleted::add);
				}
			}
		}

		String text = params.get("text") == null ? null : String.valueOf(params.get("text"));
		String comments = params.get("comments") == null ? null : String.valueOf(params.get("comments"));
		Integer lockVersion = params.get("version") == null || String.valueOf(params.get("version")).isBlank() ? null
				: (int) toI(String.valueOf(params.get("version")));

		// validation (the page, then validates_associated :content)
		ValidationException.Collector pageErrors = new ValidationException.Collector();
		validateParent(pageErrors, c.wiki(), page, parentId, page != null && !Objects.equals(parentId, page.parentId()));
		WikiService.Version current = page == null ? null : wikis.version(page, (Integer) null).orElse(null);
		boolean textChanged = current == null || !Objects.equals(text, current.text());
		ValidationException.Collector errors = new ValidationException.Collector();
		if (text == null || text.isBlank()) {
			errors.add("text", "error.blank");
		}
		if (comments != null && comments.length() > 1024) {
			errors.add("comments", "error.tooLong");
		}
		pageErrors.throwIfAny();
		if (created) {
			// save_with_content: Redmine saves the new page first, then the content fails and the
			// transaction is rolled back (the page's id is used up, as in Redmine)
			try {
				errors.throwIfAny();
			} catch (ValidationException invalid) {
				Long p0 = parentId;
				try {
					db.inTransaction(tx -> {
						tx.insertAndGetKey(PreparedSql.of("insert into wiki_pages (wiki_id, title, created_on, protected, parent_id)"
								+ " values (?, ?, ?, ?, ?)", c.wiki().id(), newTitle, now(), WikiPage.defaultProtected(newTitle),
								nullableLong(p0)));
						throw invalid;
					});
				} catch (ValidationException rolledBack) {
					throw rolledBack;
				}
			}
		}
		errors.throwIfAny();

		Instant now = now();
		Boolean start = startPage;
		Long parent = parentId;
		long pageId = db.inTransaction(tx -> {
			long id;
			if (created) {
				id = tx.insertAndGetKey(PreparedSql.of("insert into wiki_pages (wiki_id, title, created_on, protected, parent_id)"
						+ " values (?, ?, ?, ?, ?)", c.wiki().id(), newTitle, now, WikiPage.defaultProtected(newTitle), nullableLong(parent)));
			} else {
				id = page.id();
				if (!Objects.equals(parent, page.parentId())) {
					tx.update(PreparedSql.of("update wiki_pages set parent_id = ? where id = ?", nullableLong(parent), id));
				}
			}
			if (Boolean.TRUE.equals(start) || (start == null && !created && newTitle.equals(c.wiki().startPage()))) {
				updateStartPage(tx, c.wiki(), newTitle);
			}
			for (AttachmentService.Attachment a : deleted) {
				tx.update(PreparedSql.of("delete from attachments where id = ?", a.id()));
			}
			if (textChanged) {
				saveContent(tx, id, page, current, text, comments, lockVersion, user.id(), now);
			}
			return id;
		});
		deleted.forEach(attachments::deleteFileIfUnused);
		int failed = attach(pageId, params.get("uploads"));
		Page saved = wikis.page(pageId).orElseThrow();
		return new Saved(pageId, saved.title(), saved.version() == null ? 0 : saved.version(), created, failed);
	}

	/** WikiPage::DEFAULT_PROTECTED_PAGES. */
	static final class WikiPage {
		static boolean defaultProtected(String title) {
			return "sidebar".equals(title.toLowerCase(java.util.Locale.ROOT));
		}
	}

	/** The content row (optimistic lock on {@code version}) and a new {@code wiki_content_versions} row. */
	private void saveContent(SqlOperations tx, long pageId, Page page, WikiService.Version current, String text, String comments,
			Integer lockVersion, long authorId, Instant now) {
		long contentId;
		int version;
		if (current == null) {
			version = 1;
			contentId = tx.insertAndGetKey(PreparedSql.of("insert into wiki_contents (page_id, author_id, text, comments, updated_on, version)"
					+ " values (?, ?, ?, ?, ?, ?)", pageId, authorId, text, nullableString(comments), now, version));
		} else {
			int from = lockVersion != null ? lockVersion : current.version();
			version = from + 1;
			contentId = page.contentId();
			int n = tx.update(PreparedSql.of("update wiki_contents set author_id = ?, text = ?, comments = ?, updated_on = ?, version = ?"
					+ " where id = ? and version = ?", authorId, text, nullableString(comments), now, version, contentId, from));
			if (n != 1) {
				throw new ConflictException("error.wiki.stale");
			}
		}
		WikiService.Stored stored = WikiService.store(text, settings.raw("wiki_compression").orElse(""));
		tx.insertAndGetKey(PreparedSql.of("insert into wiki_content_versions (wiki_content_id, page_id, author_id, data, compression, comments,"
				+ " updated_on, version) values (?, ?, ?, ?, ?, ?, ?, ?)", contentId, pageId, authorId, stored.data(), stored.compression(),
				nullableString(comments), now, version));
		// after_create_commit / after_update_commit (the text changed)
		org.tamacat.tickets.mail.MailEvents.add(current == null ? new org.tamacat.tickets.mail.MailEvents.WikiContentAdded(contentId)
				: new org.tamacat.tickets.mail.MailEvents.WikiContentUpdated(contentId, current.text()));
	}

	private void updateStartPage(SqlOperations tx, Wiki wiki, String title) {
		if (!title.equals(wiki.startPage())) {
			tx.update(PreparedSql.of("update wikis set start_page = ? where id = ?", title, wiki.id()));
		}
	}

	/** validate_parent_title: in the same wiki, not the page itself or one of its descendants. */
	private void validateParent(ValidationException.Collector errors, Wiki wiki, Page page, Long parentId, boolean changed) {
		if (parentId == null) {
			return;
		}
		Optional<Page> parent = wikis.page(parentId);
		if (parent.isEmpty()) {
			return; // belongs_to without a row: Redmine keeps the id
		}
		if (page != null) {
			if (parent.get().id() == page.id() || wikis.ancestors(parent.get()).stream().anyMatch(a -> a.id() == page.id())) {
				errors.add("parent_title", "error.wiki.circular");
				return;
			}
		}
		if ((page == null || changed) && parent.get().wikiId() != wiki.id()) {
			errors.add("parent_title", "error.wiki.notSameProject");
		}
	}

	// =========================================================================================
	// rename / move
	// =========================================================================================

	/**
	 * {@code rename}: {@code title}, {@code parent_id}, {@code redirect_existing_links} ("0" keeps no
	 * redirect), {@code wiki_id} (another project's wiki, rename_wiki_pages there), {@code is_start_page}.
	 */
	public Saved rename(String projectKey, String title, UserAccount user, Map<String, Object> params) {
		AccessControl access = AccessControl.forUser(db, user);
		Project p = wikis.project(projectKey, access);
		if (!access.allowedTo("rename_wiki_pages", p.id()) && !access.allowedTo("manage_wiki", p.id())) {
			throw new ForbiddenException();
		}
		Wiki wiki = wikis.wiki(p.id()).orElseThrow(() -> new NotFoundException("wiki"));
		Ctx c = new Ctx(user, access, p, wiki);
		Page page = existing(c, title);
		if (!editable(c, page)) {
			throw new ForbiddenException();
		}
		boolean renameAllowed = access.allowedTo("rename_wiki_pages", p.id());
		String newTitle = page.title();
		Long parentId = page.parentId();
		long wikiId = page.wikiId();
		String redirectExisting = "1"; // @page.redirect_existing_links = true
		if (renameAllowed) {
			if (params.containsKey("title")) {
				newTitle = WikiService.titleize(params.get("title") == null ? "" : String.valueOf(params.get("title")));
			}
			if (params.containsKey("parent_id")) {
				parentId = idOrNull(params.get("parent_id"));
			}
			if (params.containsKey("redirect_existing_links")) {
				redirectExisting = String.valueOf(params.get("redirect_existing_links"));
				if ("false".equals(redirectExisting)) {
					redirectExisting = "0";
				}
			}
			Long w = idOrNull(params.get("wiki_id"));
			if (w != null) {
				Optional<Wiki> target = wikis.wikiById(w);
				if (target.isPresent() && access.allowedTo("rename_wiki_pages", target.get().projectId())) {
					wikiId = target.get().id();
				}
			}
		}
		Boolean startPage = null;
		if (params.containsKey("is_start_page") && access.allowedTo("manage_wiki", p.id())) {
			startPage = truthy(params.get("is_start_page"));
		}
		Wiki targetWiki = wikis.wikiById(wikiId).orElseThrow();
		ValidationException.Collector errors = new ValidationException.Collector();
		validateTitle(errors, targetWiki.id(), newTitle, page.id());
		boolean moved = wikiId != page.wikiId();
		// handle_rename_or_move: the parent stays only in the same wiki
		if (moved && parentId != null && parentId.equals(page.parentId())) {
			Optional<Page> parent = wikis.page(parentId);
			if (parent.isPresent() && parent.get().wikiId() != wikiId) {
				parentId = null;
			}
		}
		validateParent(errors, targetWiki, page, parentId, !Objects.equals(parentId, page.parentId()));
		errors.throwIfAny();

		String t = newTitle;
		Long parent = parentId;
		long w = wikiId;
		Boolean start = startPage;
		String redirect = redirectExisting;
		Instant now = now();
		db.inTransaction(tx -> {
			movePage(tx, page, t, w, parent, redirect, now);
			boolean isStart = start != null ? start : page.title().equals(wiki.startPage());
			if (isStart) {
				Wiki of = wikis.wikiById(w).orElseThrow();
				updateStartPage(tx, of, t);
			}
			if (w != page.wikiId()) {
				moveChildren(tx, page.id(), w, redirect, now);
			}
			return null;
		});
		Page saved = wikis.page(page.id()).orElseThrow();
		return new Saved(saved.id(), saved.title(), saved.version() == null ? 0 : saved.version(), false, 0);
	}

	private void validateTitle(ValidationException.Collector errors, long wikiId, String title, Long selfId) {
		if (title == null || title.isEmpty()) {
			errors.add("title", "error.blank");
			return;
		}
		if (title.matches("(?s).*[,./?;|\\s].*")) {
			errors.add("title", "error.invalid");
		}
		if (title.length() > 255) {
			errors.add("title", "error.tooLong");
		}
		long same = db.queryOne(PreparedSql.of("select count(*) from wiki_pages where wiki_id = ? and lower(title) = lower(?) and id <> ?",
				wikiId, title, selfId == null ? -1L : selfId), r -> r.getLong(1)).orElse(0L);
		if (same > 0) {
			errors.add("title", "error.taken");
		}
	}

	/** before_save handle_rename_or_move and the row itself. */
	private void movePage(SqlOperations tx, Page page, String title, long wikiId, Long parentId, String redirectExisting, Instant now) {
		boolean renamed = !title.equals(page.title()) || wikiId != page.wikiId();
		if (renamed) {
			// redirects to the old title follow the page; one that would point to itself goes
			record R(long id, long wikiId, String title) {
			}
			for (R r : tx.queryList(PreparedSql.of("select id, wiki_id, title from wiki_redirects where redirects_to = ? and"
					+ " redirects_to_wiki_id = ? order by id", page.title(), page.wikiId()), x -> new R(x.getLong(1), x.getLong(2), x.getString(3)))) {
				if (title.equals(r.title()) && wikiId == r.wikiId()) {
					tx.update(PreparedSql.of("delete from wiki_redirects where id = ?", r.id()));
				} else {
					tx.update(PreparedSql.of("update wiki_redirects set redirects_to = ?, redirects_to_wiki_id = ? where id = ?", title, wikiId,
							r.id()));
				}
			}
			tx.update(PreparedSql.of("delete from wiki_redirects where wiki_id = ? and title = ?", wikiId, title));
			if (!"0".equals(redirectExisting)) {
				tx.insertAndGetKey(PreparedSql.of("insert into wiki_redirects (wiki_id, title, redirects_to, created_on, redirects_to_wiki_id)"
						+ " values (?, ?, ?, ?, ?)", page.wikiId(), page.title(), title, now, wikiId));
			}
		}
		if (renamed || !Objects.equals(parentId, page.parentId())) {
			tx.update(PreparedSql.of("update wiki_pages set title = ?, wiki_id = ?, parent_id = ? where id = ?", title, wikiId,
					nullableLong(parentId), page.id()));
		}
	}

	/** after_save handle_children_move: the children go to the same wiki (a child that cannot loses its parent). */
	private void moveChildren(SqlOperations tx, long pageId, long wikiId, String redirectExisting, Instant now) {
		for (Page child : tx.queryList(PreparedSql.of("select " + WikiService.PAGE_COLUMNS + WikiService.PAGE_FROM + " where p.parent_id = ?"
				+ " order by p.title, p.id", pageId), WikiService::page)) {
			long taken = tx.queryOne(PreparedSql.of("select count(*) from wiki_pages where wiki_id = ? and lower(title) = lower(?) and id <> ?",
					wikiId, child.title(), child.id()), r -> r.getLong(1)).orElse(0L);
			if (taken > 0) {
				tx.update(PreparedSql.of("update wiki_pages set parent_id = null where id = ?", child.id()));
				continue;
			}
			movePage(tx, child, child.title(), wikiId, child.parentId(), redirectExisting, now);
			moveChildren(tx, child.id(), wikiId, redirectExisting, now);
		}
	}

	// =========================================================================================
	// protect, destroy, destroy_version
	// =========================================================================================

	/** {@code protect}: protect_wiki_pages. */
	public void protect(String projectKey, String title, UserAccount user, boolean isProtected) {
		Ctx c = ctx(projectKey, user, "protect_wiki_pages");
		Page page = existing(c, title);
		if (page.isProtected() != isProtected) {
			db.update(PreparedSql.of("update wiki_pages set protected = ? where id = ?", isProtected, page.id()));
		}
	}

	/** What to do with the children of a page that is deleted. */
	public enum Todo {
		NULLIFY, DESTROY, REASSIGN
	}

	/** The children decision is needed: the number of pages below. */
	public static final class ChildrenException extends RuntimeException {
		private static final long serialVersionUID = 1L;
		private final int descendants;

		public ChildrenException(int descendants) {
			super(descendants + " pages below");
			this.descendants = descendants;
		}

		public int descendants() {
			return descendants;
		}
	}

	/**
	 * {@code destroy}: the page, its versions, attachments, watchers and the redirects to it; the
	 * pages below become root pages ({@code NULLIFY}), are deleted ({@code DESTROY}) or get
	 * {@code reassignTo} as parent ({@code REASSIGN}). Without a decision when there are pages
	 * below: {@link ChildrenException}.
	 */
	public void destroy(String projectKey, String title, UserAccount user, Todo todo, Long reassignTo) {
		Ctx c = ctx(projectKey, user, "delete_wiki_pages");
		Page page = existing(c, title);
		if (!editable(c, page)) {
			throw new ForbiddenException();
		}
		List<Page> descendants = wikis.descendants(page);
		List<AttachmentService.Attachment> removed = new ArrayList<>();
		if (!descendants.isEmpty()) {
			if (todo == null) {
				throw new ChildrenException(descendants.size());
			}
			if (todo == Todo.REASSIGN) {
				Set<Long> excluded = new LinkedHashSet<>();
				excluded.add(page.id());
				descendants.forEach(d -> excluded.add(d.id()));
				Optional<Page> target = reassignTo == null ? Optional.empty() : wikis.page(reassignTo).filter(t -> t.wikiId() == c.wiki().id());
				if (target.isEmpty()) {
					throw ValidationException.of("reassign_to_id", "error.invalid");
				}
				db.inTransaction(tx -> {
					for (Page child : wikis.children(page.id())) {
						tx.update(PreparedSql.of("update wiki_pages set parent_id = ? where id = ?", target.get().id(), child.id()));
					}
					return null;
				});
			}
		}
		db.inTransaction(tx -> {
			if (todo == Todo.DESTROY) {
				for (Page d : descendants) {
					destroyPage(tx, d, removed);
				}
			}
			destroyPage(tx, page, removed);
			return null;
		});
		removed.forEach(attachments::deleteFileIfUnused);
	}

	/** WikiPage#destroy and its dependents. */
	private void destroyPage(SqlOperations tx, Page page, List<AttachmentService.Attachment> removed) {
		if (tx.queryOne(PreparedSql.of("select count(*) from wiki_pages where id = ?", page.id()), r -> r.getLong(1)).orElse(0L) == 0) {
			return;
		}
		Page p = tx.queryOne(PreparedSql.of("select " + WikiService.PAGE_COLUMNS + WikiService.PAGE_FROM + " where p.id = ?", page.id()),
				WikiService::page).orElseThrow();
		tx.update(PreparedSql.of("delete from wiki_redirects where redirects_to_wiki_id = ? and redirects_to = ?", p.wikiId(), p.title()));
		if (p.contentId() != null) {
			tx.update(PreparedSql.of("delete from wiki_content_versions where wiki_content_id = ?", p.contentId()));
			tx.update(PreparedSql.of("delete from wiki_contents where id = ?", p.contentId()));
		}
		for (long aid : tx.queryList(PreparedSql.of("select id from attachments where container_type = 'WikiPage' and container_id = ?"
				+ " order by id", p.id()), r -> r.getLong(1))) {
			attachments.find(aid).ifPresent(removed::add);
			tx.update(PreparedSql.of("delete from attachments where id = ?", aid));
		}
		tx.update(PreparedSql.of("delete from watchers where watchable_type = 'WikiPage' and watchable_id = ?", p.id()));
		tx.update(PreparedSql.of("update wiki_pages set parent_id = null where parent_id = ?", p.id()));
		tx.update(PreparedSql.of("delete from wiki_pages where id = ?", p.id()));
	}

	/**
	 * {@code destroy_version}: removes one version; when it was the latest the page shows the one
	 * before ({@code revert_to!}), when it was the only one the page goes.
	 */
	public void destroyVersion(String projectKey, String title, UserAccount user, int version) {
		Ctx c = ctx(projectKey, user, "delete_wiki_pages");
		Page page = existing(c, title);
		if (!editable(c, page)) {
			throw new ForbiddenException();
		}
		if (page.contentId() == null) {
			throw new NotFoundException("version");
		}
		Long versionId = db.queryOne(PreparedSql.of("select id from wiki_content_versions where wiki_content_id = ? and version = ? order by id limit 1",
				page.contentId(), version), r -> r.getLong(1)).orElseThrow(() -> new NotFoundException("version " + version));
		List<AttachmentService.Attachment> removed = new ArrayList<>();
		db.inTransaction(tx -> {
			tx.update(PreparedSql.of("delete from wiki_content_versions where id = ?", versionId));
			record L(int version, Long authorId, byte[] data, String compression, String comments, Instant updatedOn) {
			}
			Optional<L> latest = tx.queryOne(PreparedSql.of("select version, author_id, data, compression, comments, updated_on from"
					+ " wiki_content_versions where wiki_content_id = ? order by version desc limit 1", page.contentId()),
					r -> new L(r.getInt(1), r.getNullableLong(2), r.getBytes(3), r.getString(4), r.getString(5), r.getInstant("updated_on")));
			if (latest.isPresent() && latest.get().version() != page.version()) {
				L l = latest.get();
				tx.update(PreparedSql.of("update wiki_contents set author_id = ?, text = ?, comments = ?, version = ?, updated_on = ? where id = ?",
						nullableLong(l.authorId()), WikiService.read(l.data(), l.compression()), nullableString(l.comments()), l.version(),
						l.updatedOn(), page.contentId()));
			} else if (latest.isEmpty()) {
				destroyPage(tx, page, removed);
			}
			return null;
		});
		removed.forEach(attachments::deleteFileIfUnused);
	}

	// =========================================================================================
	// attachments
	// =========================================================================================

	/** {@code add_attachment}: edit_wiki_pages on an editable page. The number of uploads not attached. */
	public int addAttachments(String projectKey, String title, UserAccount user, Object uploads) {
		Ctx c = ctx(projectKey, user, "edit_wiki_pages");
		Page page = existing(c, title);
		if (!editable(c, page)) {
			throw new ForbiddenException();
		}
		return attach(page.id(), uploads);
	}

	/** Attachment.attach_files: each upload by its token; the failed ones are counted. */
	private int attach(long pageId, Object uploads) {
		if (attachments == null || !(uploads instanceof Collection<?> list)) {
			return 0;
		}
		int failed = 0;
		for (Object x : list) {
			if (!(x instanceof Map<?, ?> m) || m.isEmpty() || m.get("token") == null || String.valueOf(m.get("token")).isBlank()) {
				continue;
			}
			Optional<AttachmentService.Attachment> a = attachments.findByToken(String.valueOf(m.get("token")));
			if (a.isEmpty()) {
				failed++;
				continue;
			}
			AttachmentService.Attachment p = attachments.prepared(a.get(), new AttachmentService.Upload(String.valueOf(m.get("token")),
					m.get("filename") == null ? null : String.valueOf(m.get("filename")),
					m.get("description") == null ? null : String.valueOf(m.get("description")),
					m.get("content_type") == null ? null : String.valueOf(m.get("content_type"))));
			if (p == null) {
				failed++;
				continue;
			}
			db.inTransaction(tx -> {
				AttachmentService.attach(tx, p, pageId, "WikiPage");
				return null;
			});
		}
		return failed;
	}

	/**
	 * Deletes an attachment of a page ({@code AttachmentsController#destroy}): the page visible,
	 * editable and delete_wiki_pages_attachments.
	 */
	public void deleteAttachment(long attachmentId, UserAccount user) {
		AttachmentService.Attachment a = attachments.find(attachmentId).orElseThrow(() -> new NotFoundException("attachment " + attachmentId));
		if (!"WikiPage".equals(a.containerType()) || a.containerId() == null) {
			throw new IllegalArgumentException("not a wiki attachment");
		}
		Page page = wikis.page(a.containerId()).orElseThrow(() -> new NotFoundException("wiki page"));
		Wiki wiki = wikis.wikiById(page.wikiId()).orElseThrow(() -> new NotFoundException("wiki"));
		AccessControl access = AccessControl.forUser(db, user);
		if (!access.allowedTo("view_wiki_pages", wiki.projectId())) {
			throw new ForbiddenException();
		}
		boolean editable = !page.isProtected() || access.allowedTo("protect_wiki_pages", wiki.projectId());
		if (!editable || !access.allowedTo("delete_wiki_pages_attachments", wiki.projectId())) {
			throw new ForbiddenException();
		}
		db.update(PreparedSql.of("delete from attachments where id = ?", attachmentId));
		attachments.deleteFileIfUnused(a);
	}

	// =========================================================================================
	// helpers
	// =========================================================================================

	private static Long idOrNull(Object v) {
		if (v == null) {
			return null;
		}
		String s = String.valueOf(v).strip();
		if (s.isEmpty()) {
			return null;
		}
		long n = toI(s);
		return n == 0 ? null : n;
	}

	private static boolean truthy(Object v) {
		return v instanceof Boolean b ? b : "1".equals(String.valueOf(v)) || "true".equals(String.valueOf(v));
	}

	/** Ruby's to_i. */
	private static long toI(String s) {
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\s*[-+]?\\d+").matcher(s);
		return m.find() ? Long.parseLong(m.group().strip().replace("+", "")) : 0;
	}

	private static Object nullableLong(Long v) {
		return v == null ? BindValue.ofNull(java.sql.Types.INTEGER) : v;
	}

	private static Object nullableString(String v) {
		return v == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : v;
	}
}
