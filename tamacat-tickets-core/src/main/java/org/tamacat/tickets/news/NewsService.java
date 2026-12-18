/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.news;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.Row;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;

/**
 * Redmine 7.0.3's news (T-601): {@code News}, {@code Comment}, {@code NewsController} and
 * {@code CommentsController} on the tables {@code news} and {@code comments}, in projects with the
 * module {@code news}.
 * <ul>
 * <li>read with {@code view_news}; added, edited and deleted (with their attachments and the
 * comments) with {@code manage_news}; commented with {@code comment_news}; comments deleted with
 * {@code manage_news};</li>
 * <li>a new news is watched by its author ({@code add_author_as_watcher}); signed-in users watch a
 * news (comments) or the project's news module (new news);</li>
 * <li>{@code comments_count} is kept as Rails' counter cache does;</li>
 * <li>new news and new comments are recorded as {@link MailEvents} for the notification mails.</li>
 * </ul>
 */
public final class NewsService {

	public static final String TYPE = "News";
	public static final String COMMENT_TYPE = "Comment";
	public static final String MODULE = "news";

	/** A news with its project and author. */
	public record News(long id, long projectId, String projectIdentifier, String projectName, int projectStatus, String title,
			String summary, String description, Long authorId, String authorName, Instant createdOn, int commentsCount) {
	}

	public record Comment(long id, long newsId, Long authorId, String authorName, String content, Instant createdOn, Instant updatedOn) {
	}

	/** A page of the list, the newest first. */
	public record Page(long total, List<News> items) {
	}

	/** What the viewer may do with a project's news. */
	public record Rights(boolean manage, boolean comment, boolean watch) {
	}

	/** A news saved: its id and the uploads not attached. */
	public record Saved(long id, int failedUploads) {
	}

	private final Database db;
	private final Clock clock;
	private final AttachmentService attachments;

	public NewsService(Database db, Clock clock, AttachmentService attachments) {
		this.db = Objects.requireNonNull(db, "db");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.attachments = attachments;
	}

	// =========================================================================================
	// reading
	// =========================================================================================

	private static final String COLUMNS = "news.id, news.project_id, projects.identifier, projects.name project_name, projects.status,"
			+ " news.title, news.summary, news.description, news.author_id, news.created_on, news.comments_count, u.firstname, u.lastname,"
			+ " u.login";
	private static final String FROM = " from news join projects on projects.id = news.project_id left join users u on u.id = news.author_id";

	private static News news(Row r, UserNames names) throws java.sql.SQLException {
		Long authorId = r.getNullableLong("author_id");
		return new News(r.getLong("id"), r.getLong("project_id"), r.getString("identifier"), r.getString("project_name"), r.getInt("status"),
				r.getString("title"), r.getString("summary"), r.getString("description"), authorId,
				authorId == null || r.getString("login") == null ? null : names.name(r.getString("firstname"), r.getString("lastname"),
						r.getString("login")),
				r.getInstant("created_on"), r.getInt("comments_count"));
	}

	/** {@code News.visible}: the news of the projects where the user has {@code view_news}. */
	private SqlFragment visible(AccessControl access, Long projectId) {
		SqlFragment c = access.projectCondition("view_news");
		return projectId == null ? c : c.and(SqlFragment.of("news.project_id = ?", projectId));
	}

	/** {@code NewsController#index}: the visible news (of a project, or all), the newest first. */
	public Page list(AccessControl access, Long projectId, int offset, int limit) {
		UserNames names = UserNames.of(db);
		SqlFragment where = visible(access, projectId);
		long total = db.queryOne(where.toSql("select count(*)" + FROM + " where"), r -> r.getLong(1)).orElse(0L);
		List<News> items = db.queryList(where.toSql("select " + COLUMNS + FROM + " where").append(
				"order by news.created_on desc, news.id desc limit ? offset ?", limit, offset), r -> news(r, names));
		return new Page(total, items);
	}

	/** {@code News.latest} (the home page) or a project's latest news (the overview: the project's own, without the permission check). */
	public List<News> latest(AccessControl access, Long projectId, int count) {
		UserNames names = UserNames.of(db);
		SqlFragment where = projectId == null ? visible(access, null) : SqlFragment.of("news.project_id = ?", projectId);
		return db.queryList(where.toSql("select " + COLUMNS + FROM + " where").append("order by news.created_on desc, news.id desc limit ?",
				count), r -> news(r, names));
	}

	/** A news the user may see: 404 when there is none, 403 without {@code view_news}. */
	public News find(long id, AccessControl access) {
		UserNames names = UserNames.of(db);
		News n = db.queryOne(PreparedSql.of("select " + COLUMNS + FROM + " where news.id = ?", id), r -> news(r, names))
				.orElseThrow(() -> new NotFoundException("news " + id));
		if (!access.allowedTo("view_news", n.projectId())) {
			throw new ForbiddenException();
		}
		return n;
	}

	/** The comments, oldest first (or newest first: the user's {@code comments_sorting} desc). */
	public List<Comment> comments(long newsId, boolean newestFirst) {
		UserNames names = UserNames.of(db);
		return db.queryList(PreparedSql.of("select c.id, c.commented_id, c.author_id, c.content, c.created_on, c.updated_on, u.firstname,"
				+ " u.lastname, u.login from comments c left join users u on u.id = c.author_id where c.commented_type = ? and c.commented_id = ?"
				+ " order by c.created_on " + (newestFirst ? "desc, c.id desc" : "asc, c.id asc"), TYPE, newsId),
				r -> new Comment(r.getLong("id"), r.getLong("commented_id"), r.getNullableLong("author_id"),
						r.getString("login") == null ? null : names.name(r.getString("firstname"), r.getString("lastname"),
								r.getString("login")),
						r.getString("content"), r.getInstant("created_on"), r.getInstant("updated_on")));
	}

	public Rights rights(AccessControl access, UserAccount user, long projectId) {
		return new Rights(access.allowedTo("manage_news", projectId), access.allowedTo("comment_news", projectId), user != null);
	}

	/** The projects where the user may add news ({@code manage_news}), for the form without a project. */
	public List<Long> manageableProjects(AccessControl access) {
		return access.allowedProjectIds("manage_news");
	}

	/** The attachments of a news, oldest first. */
	public List<AttachmentService.Attachment> attachments(long newsId) {
		List<AttachmentService.Attachment> out = new ArrayList<>();
		db.queryList(PreparedSql.of("select id from attachments where container_type = ? and container_id = ? order by created_on, id", TYPE,
				newsId), r -> r.getLong(1)).forEach(id -> attachments.find(id).ifPresent(out::add));
		return out;
	}

	// =========================================================================================
	// watching
	// =========================================================================================

	/** Whether the user watches the news. */
	public boolean watching(long newsId, UserAccount user) {
		return user != null && watched(TYPE, newsId, user.id());
	}

	/** The project's news module ({@code enabled_modules} row), watched for new news. */
	public Optional<Long> moduleId(long projectId) {
		return db.queryOne(PreparedSql.of("select id from enabled_modules where project_id = ? and name = ? order by id", projectId, MODULE),
				r -> r.getLong(1));
	}

	public boolean watchingModule(long projectId, UserAccount user) {
		return user != null && moduleId(projectId).map(m -> watched("EnabledModule", m, user.id())).orElse(false);
	}

	/** {@code WatchersController#watch} / {@code unwatch} of a news the user sees. */
	public void watch(long newsId, UserAccount user, AccessControl access, boolean watch) {
		if (user == null) {
			throw new ForbiddenException();
		}
		find(newsId, access);
		setWatch(TYPE, newsId, user.id(), watch);
	}

	/** Watching the news module of a project (the news list): the user sees the project's news. */
	public void watchModule(long projectId, UserAccount user, AccessControl access, boolean watch) {
		if (user == null || !access.allowedTo("view_news", projectId)) {
			throw new ForbiddenException();
		}
		long module = moduleId(projectId).orElseThrow(() -> new NotFoundException("news module"));
		setWatch("EnabledModule", module, user.id(), watch);
	}

	private boolean watched(String type, long id, long userId) {
		return db.queryOne(PreparedSql.of("select count(*) from watchers where watchable_type = ? and watchable_id = ? and user_id = ?", type,
				id, userId), r -> r.getLong(1)).orElse(0L) > 0;
	}

	private void setWatch(String type, long id, long userId, boolean watch) {
		if (!watch) {
			db.update(PreparedSql.of("delete from watchers where watchable_type = ? and watchable_id = ? and user_id = ?", type, id, userId));
		} else if (!watched(type, id, userId)) {
			db.insertAndGetKey(PreparedSql.of("insert into watchers (watchable_type, watchable_id, user_id) values (?, ?, ?)", type, id,
					userId));
		}
	}

	// =========================================================================================
	// writing
	// =========================================================================================

	/**
	 * {@code NewsController#create}: {@code manage_news} in the project; {@code params}:
	 * {@code title}, {@code summary}, {@code description}, {@code uploads} ([{token, filename,
	 * description}]). ValidationException in Rails' order.
	 */
	public Saved create(long projectId, UserAccount user, AccessControl access, Map<String, Object> params) {
		if (user == null || !access.allowedTo("manage_news", projectId)) {
			throw new ForbiddenException();
		}
		String title = str(params, "title", null);
		String summary = str(params, "summary", null);
		String description = str(params, "description", null);
		validate(title, summary, description);
		Instant now = clock.instant();
		long id = db.inTransaction(tx -> {
			long newsId = tx.insertAndGetKey(PreparedSql.of("insert into news (project_id, title, summary, description, author_id, created_on,"
					+ " comments_count) values (?, ?, ?, ?, ?, ?, 0)", projectId, title, summary == null ? "" : summary, description, user.id(),
					now));
			// after_create :add_author_as_watcher
			tx.insertAndGetKey(PreparedSql.of("insert into watchers (watchable_type, watchable_id, user_id) values (?, ?, ?)", TYPE, newsId,
					user.id()));
			return newsId;
		});
		int failed = attach(id, params.get("uploads"));
		MailEvents.add(new MailEvents.NewsAdded(id));
		return new Saved(id, failed);
	}

	/** {@code NewsController#update}: {@code manage_news}; the attributes given, and uploads. */
	public Saved update(long id, UserAccount user, AccessControl access, Map<String, Object> params) {
		News n = manageable(id, user, access);
		String title = params.containsKey("title") ? str(params, "title", null) : n.title();
		String summary = params.containsKey("summary") ? str(params, "summary", null) : n.summary();
		String description = params.containsKey("description") ? str(params, "description", null) : n.description();
		validate(title, summary, description);
		db.update(PreparedSql.of("update news set title = ?, summary = ?, description = ? where id = ?", title, summary == null ? "" : summary,
				description, id));
		return new Saved(id, attach(id, params.get("uploads")));
	}

	/**
	 * {@code NewsController#destroy}: the news, its comments ({@code delete_all}: their reactions
	 * stay, as in Redmine), attachments, watchers and reactions.
	 */
	public long destroy(long id, UserAccount user, AccessControl access) {
		News n = manageable(id, user, access);
		List<AttachmentService.Attachment> removed = attachments(id);
		db.inTransaction(tx -> {
			tx.update(PreparedSql.of("delete from comments where commented_type = ? and commented_id = ?", TYPE, id));
			tx.update(PreparedSql.of("delete from attachments where container_type = ? and container_id = ?", TYPE, id));
			tx.update(PreparedSql.of("delete from watchers where watchable_type = ? and watchable_id = ?", TYPE, id));
			tx.update(PreparedSql.of("delete from reactions where reactable_type = ? and reactable_id = ?", TYPE, id));
			tx.update(PreparedSql.of("delete from news where id = ?", id));
			return null;
		});
		if (attachments != null) {
			removed.forEach(attachments::deleteFileIfUnused);
		}
		return n.projectId();
	}

	/** {@code CommentsController#create}: {@code comment_news}; the comment's id. */
	public long addComment(long newsId, UserAccount user, AccessControl access, String content) {
		News n = find(newsId, access);
		if (user == null || !access.allowedTo("comment_news", n.projectId())) {
			throw new ForbiddenException();
		}
		if (content == null || content.isBlank()) {
			throw ValidationException.of("content", "error.blank");
		}
		Instant now = clock.instant();
		long id = db.inTransaction(tx -> {
			long c = tx.insertAndGetKey(PreparedSql.of("insert into comments (commented_type, commented_id, author_id, content, created_on,"
					+ " updated_on) values (?, ?, ?, ?, ?, ?)", TYPE, newsId, user.id(), content, now, now));
			counter(tx, newsId);
			return c;
		});
		MailEvents.add(new MailEvents.NewsCommentAdded(id));
		return id;
	}

	/** {@code CommentsController#destroy}: {@code manage_news}; the comment and its reactions. */
	public void deleteComment(long newsId, long commentId, UserAccount user, AccessControl access) {
		manageable(newsId, user, access);
		db.inTransaction(tx -> {
			if (tx.update(PreparedSql.of("delete from comments where id = ? and commented_type = ? and commented_id = ?", commentId, TYPE,
					newsId)) == 0) {
				throw new NotFoundException("comment " + commentId);
			}
			tx.update(PreparedSql.of("delete from reactions where reactable_type = ? and reactable_id = ?", COMMENT_TYPE, commentId));
			counter(tx, newsId);
			return null;
		});
	}

	/** Deletes an attachment of a news ({@code acts_as_attachable :delete_permission => :manage_news}). */
	public void deleteAttachment(long attachmentId, UserAccount user, AccessControl access) {
		AttachmentService.Attachment a = attachments.find(attachmentId).orElseThrow(() -> new NotFoundException("attachment " + attachmentId));
		if (!TYPE.equals(a.containerType()) || a.containerId() == null) {
			throw new IllegalArgumentException("not a news attachment");
		}
		manageable(a.containerId(), user, access);
		db.update(PreparedSql.of("delete from attachments where id = ?", attachmentId));
		attachments.deleteFileIfUnused(a);
	}

	private News manageable(long id, UserAccount user, AccessControl access) {
		News n = find(id, access);
		if (user == null || !access.allowedTo("manage_news", n.projectId())) {
			throw new ForbiddenException();
		}
		return n;
	}

	/** Rails' counter cache, written as the count (increments and decrements give the same). */
	private static void counter(SqlOperations tx, long newsId) {
		tx.update(PreparedSql.of("update news set comments_count = (select count(*) from comments where commented_type = ?"
				+ " and commented_id = ?) where id = ?", TYPE, newsId, newsId));
	}

	/** {@code validates_presence_of :title, :description}, then the lengths (title 60, summary 255). */
	static void validate(String title, String summary, String description) {
		ValidationException.Collector c = new ValidationException.Collector();
		c.check(!blank(title), "title", "error.blank");
		c.check(!blank(description), "description", "error.blank");
		c.check(title == null || title.codePointCount(0, title.length()) <= 60, "title", "error.tooLong");
		c.check(summary == null || summary.codePointCount(0, summary.length()) <= 255, "summary", "error.tooLong");
		c.throwIfAny();
	}

	/** {@code save_attachments}: each upload by its token; the failed ones are counted. */
	private int attach(long newsId, Object uploads) {
		if (attachments == null || !(uploads instanceof Collection<?> list)) {
			return 0;
		}
		int failed = 0;
		for (Object x : list) {
			if (!(x instanceof Map<?, ?> m) || m.get("token") == null || String.valueOf(m.get("token")).isBlank()) {
				continue;
			}
			Optional<AttachmentService.Attachment> a = attachments.findByToken(String.valueOf(m.get("token")));
			AttachmentService.Attachment p = a.isEmpty() ? null : attachments.prepared(a.get(), new AttachmentService.Upload(
					String.valueOf(m.get("token")), m.get("filename") == null ? null : String.valueOf(m.get("filename")),
					m.get("description") == null ? null : String.valueOf(m.get("description")),
					m.get("content_type") == null ? null : String.valueOf(m.get("content_type"))));
			if (p == null) {
				failed++;
				continue;
			}
			db.inTransaction(tx -> {
				AttachmentService.attach(tx, p, newsId, TYPE);
				return null;
			});
		}
		return failed;
	}

	private static boolean blank(String s) {
		return s == null || s.isBlank();
	}

	private static String str(Map<String, Object> params, String key, String def) {
		Object v = params.get(key);
		return v == null ? def : String.valueOf(v);
	}
}
