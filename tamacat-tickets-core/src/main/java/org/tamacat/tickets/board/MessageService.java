/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.board;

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
import org.tamacat.tickets.user.UserRepository;

/**
 * Forum messages (T-602), Redmine's {@code Message} and {@code MessagesController}: topics (messages
 * without a parent) and their replies.
 * <ul>
 * <li>{@code view_messages} to read; {@code add_messages} to post, reply and quote (not in a locked
 * topic); {@code edit_messages} / {@code edit_own_messages} to edit (sticky, locked and the board:
 * {@code edit_messages} only); {@code delete_messages} / {@code delete_own_messages} to delete.</li>
 * <li>The counters are Redmine's: a topic's {@code replies_count} and {@code last_reply_id}, a
 * board's {@code topics_count}, {@code messages_count} and {@code last_message_id}
 * ({@code Board.reset_counters!}).</li>
 * <li>Deleting a topic deletes its replies; each message's attachments, watchers and reactions go
 * too.</li>
 * <li>The author watches the topic; a new message is recorded as {@link MailEvents.MessagePosted}.</li>
 * </ul>
 */
public final class MessageService {

	public static final String TYPE = "Message";

	/** {@code MessagesController::REPLIES_PER_PAGE}. */
	public static final int REPLIES_PER_PAGE = 25;

	private final Database db;
	private final Clock clock;
	private final AttachmentService attachments;
	private final BoardService boards;

	public record Message(long id, long boardId, Long parentId, String subject, String content, Long authorId, String authorName,
			int repliesCount, Long lastReplyId, Instant createdOn, Instant updatedOn, boolean locked, boolean sticky) {

		public long rootId() {
			return parentId == null ? id : parentId;
		}
	}

	public record Page(long total, List<Message> items) {
	}

	/** What the user may do in a topic. */
	public record Rights(boolean reply, boolean editTopic, boolean deleteTopic, boolean manage, boolean viewWatchers, boolean addWatchers,
			boolean deleteWatchers, boolean deleteAttachments) {
	}

	/** A message to quote: its author and text, and whether it is the topic. */
	public record Quote(String subject, String authorName, String content, boolean root, long id) {
	}

	public record Saved(long id, long topicId, int failedUploads) {
	}

	public MessageService(Database db, Clock clock, AttachmentService attachments) {
		this.db = Objects.requireNonNull(db, "db");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.attachments = attachments;
		this.boards = new BoardService(db, attachments);
	}

	private static final String COLUMNS = "m.id, m.board_id, m.parent_id, m.subject, m.content, m.author_id, m.replies_count, m.last_reply_id,"
			+ " m.created_on, m.updated_on, m.locked, m.sticky, u.firstname, u.lastname, u.login";
	private static final String FROM = " from messages m left join users u on u.id = m.author_id";

	private static Message message(Row r, UserNames names) throws java.sql.SQLException {
		return new Message(r.getLong("id"), r.getLong("board_id"), r.getNullableLong("parent_id"), r.getString("subject"), r.getString("content"),
				r.getNullableLong("author_id"), r.getString("login") == null ? null
						: names.name(r.getString("firstname"), r.getString("lastname"), r.getString("login")),
				r.getInt("replies_count"), r.getNullableLong("last_reply_id"), r.getInstant("created_on"), r.getInstant("updated_on"),
				r.getBoolean("locked"), r.getInt("sticky") == 1);
	}

	// =========================================================================================
	// reading
	// =========================================================================================

	/**
	 * {@code BoardsController#show}: the topics of a board, sticky first, then by {@code sort}
	 * ({@code created_on}: the id, {@code replies}, {@code updated_on}: the last reply or the
	 * topic, the default).
	 */
	public Page topics(BoardService.Board board, String sort, boolean desc, int offset, int limit) {
		UserNames names = UserNames.of(db);
		String column = switch (sort == null ? "" : sort) {
		case "created_on" -> "m.id";
		case "replies" -> "m.replies_count";
		default -> "coalesce(m.last_reply_id, m.id)";
		};
		long total = db.queryOne(PreparedSql.of("select count(*) from messages m where m.board_id = ? and m.parent_id is null", board.id()),
				r -> r.getLong(1)).orElse(0L);
		List<Message> items = db.queryList(PreparedSql.of("select " + COLUMNS + FROM + " where m.board_id = ? and m.parent_id is null"
				+ " order by m.sticky desc, " + column + (desc ? " desc" : " asc") + " limit ? offset ?", board.id(), limit, offset),
				r -> message(r, names));
		return new Page(total, items);
	}

	/** A message without checking the user (404 when missing). */
	public Message get(long id) {
		UserNames names = UserNames.of(db);
		return db.queryOne(PreparedSql.of("select " + COLUMNS + FROM + " where m.id = ?", id), r -> message(r, names))
				.orElseThrow(() -> new NotFoundException("message " + id));
	}

	/** {@code find_message}: a message of the board the user sees (404 when it is in another board). */
	public Message find(long boardId, long messageId, AccessControl access) {
		boards.find(boardId, access);
		Message m = get(messageId);
		if (m.boardId() != boardId) {
			throw new NotFoundException("message " + messageId);
		}
		return m;
	}

	/** The replies of a topic, oldest first, a page at a time. */
	public Page replies(long topicId, int offset, int limit) {
		UserNames names = UserNames.of(db);
		long total = db.queryOne(PreparedSql.of("select count(*) from messages where parent_id = ?", topicId), r -> r.getLong(1)).orElse(0L);
		List<Message> items = db.queryList(PreparedSql.of("select " + COLUMNS + FROM + " where m.parent_id = ?"
				+ " order by m.created_on asc, m.id asc limit ? offset ?", topicId, limit, offset), r -> message(r, names));
		return new Page(total, items);
	}

	/** {@code show} with {@code r}: the page (from 1) of the reply. */
	public int pageOf(long topicId, long replyId) {
		long before = db.queryOne(PreparedSql.of("select count(*) from messages where parent_id = ? and id < ?", topicId, replyId),
				r -> r.getLong(1)).orElse(0L);
		return 1 + (int) (before / REPLIES_PER_PAGE);
	}

	public Rights rights(Message topic, BoardService.Board board, UserAccount user, AccessControl access) {
		long p = board.projectId();
		return new Rights(!topic.locked() && user != null && access.allowedTo("add_messages", p), editable(topic, user, access, p),
				destroyable(topic, user, access, p), access.allowedTo("manage_boards", p), access.allowedTo("view_message_watchers", p),
				access.allowedTo("add_message_watchers", p), access.allowedTo("delete_message_watchers", p),
				access.allowedTo("edit_messages", p));
	}

	/** {@code editable_by?}: {@code edit_messages}, or the author with {@code edit_own_messages}. */
	public boolean editable(Message m, UserAccount user, AccessControl access, long projectId) {
		return user != null && (access.allowedTo("edit_messages", projectId)
				|| (Objects.equals(m.authorId(), user.id()) && access.allowedTo("edit_own_messages", projectId)));
	}

	/** {@code destroyable_by?}: {@code delete_messages}, or the author with {@code delete_own_messages}. */
	public boolean destroyable(Message m, UserAccount user, AccessControl access, long projectId) {
		return user != null && (access.allowedTo("delete_messages", projectId)
				|| (Objects.equals(m.authorId(), user.id()) && access.allowedTo("delete_own_messages", projectId)));
	}

	/** The attachments of messages, by message id, oldest first. */
	public Map<Long, List<AttachmentService.Attachment>> attachments(List<Long> messageIds) {
		Map<Long, List<AttachmentService.Attachment>> out = new java.util.HashMap<>();
		for (AttachmentService.Attachment a : attachmentsOf(db, attachments, messageIds)) {
			out.computeIfAbsent(a.containerId(), k -> new ArrayList<>()).add(a);
		}
		return out;
	}

	static List<AttachmentService.Attachment> attachmentsOf(Database db, AttachmentService attachments, List<Long> messageIds) {
		List<AttachmentService.Attachment> out = new ArrayList<>();
		if (attachments == null || messageIds.isEmpty()) {
			return out;
		}
		db.queryList(SqlFragment.join("AND", List.of(SqlFragment.of("container_type = ?", TYPE), SqlFragment.in("container_id", messageIds)))
				.toSql("select id from attachments where").append("order by created_on, id"), r -> r.getLong(1))
				.forEach(id -> attachments.find(id).ifPresent(out::add));
		return out;
	}

	// =========================================================================================
	// watching
	// =========================================================================================

	public boolean watching(long topicId, UserAccount user) {
		return user != null && BoardService.Watchers.watched(db, TYPE, topicId, user.id());
	}

	/** {@code watcher_link(@topic)}: watching the topic of a message the user sees. */
	public void watch(long boardId, long topicId, UserAccount user, AccessControl access, boolean watch) {
		if (user == null) {
			throw new ForbiddenException();
		}
		Message m = find(boardId, topicId, access);
		BoardService.Watchers.set(db, TYPE, m.rootId(), user.id(), watch);
	}

	/** A watcher of a topic: a user or a group. */
	public record Watcher(long id, String name, boolean group) {
	}

	public List<Watcher> watchers(long topicId) {
		UserNames names = UserNames.of(db);
		return db.queryList(PreparedSql.of("select u.id, u.type, u.firstname, u.lastname, u.login from watchers w join users u on u.id = w.user_id"
				+ " where w.watchable_type = ? and w.watchable_id = ? order by w.id", TYPE, topicId), r -> watcher(r, names));
	}

	/** {@code users_for_new_watcher}: active users and groups of the project not watching yet. */
	public List<Watcher> watcherCandidates(long projectId, long topicId) {
		UserNames names = UserNames.of(db);
		return db.queryList(PreparedSql.of("select distinct u.id, u.type, u.firstname, u.lastname, u.login from members m join users u"
				+ " on u.id = m.user_id where m.project_id = ? and u.status = 1 and u.type in ('User', 'Group') and u.id not in"
				+ " (select w.user_id from watchers w where w.watchable_type = ? and w.watchable_id = ?) order by "
				+ names.principalOrder("u"), projectId, TYPE, topicId),
				r -> watcher(r, names));
	}

	private static Watcher watcher(Row r, UserNames names) throws java.sql.SQLException {
		boolean user = "User".equals(r.getString("type"));
		return new Watcher(r.getLong("id"), user ? names.name(r.getString("firstname"), r.getString("lastname"), r.getString("login"))
				: r.getString("lastname"), !user);
	}

	/** {@code WatchersController#create}: {@code add_message_watchers}; users who see the board, and groups. */
	public void addWatchers(long boardId, long topicId, UserAccount user, AccessControl access, List<Long> principalIds) {
		Message m = find(boardId, topicId, access);
		long projectId = boards.get(boardId).projectId();
		if (user == null || !access.allowedTo("add_message_watchers", projectId)) {
			throw new ForbiddenException();
		}
		java.util.Set<Long> allowed = new java.util.HashSet<>(watcherCandidates(projectId, m.rootId()).stream().map(Watcher::id).toList());
		for (long id : principalIds.stream().distinct().sorted().toList()) {
			if (!allowed.contains(id)) {
				continue;
			}
			// valid_watcher?: a user must see the message
			Optional<UserAccount> w = new UserRepository(db).findById(id);
			if (w.isPresent() && !AccessControl.forUser(db, w.get()).allowedTo("view_messages", projectId)) {
				continue;
			}
			BoardService.Watchers.set(db, TYPE, m.rootId(), id, true);
		}
	}

	/** {@code WatchersController#destroy}: {@code delete_message_watchers}. */
	public void removeWatcher(long boardId, long topicId, UserAccount user, AccessControl access, long principalId) {
		Message m = find(boardId, topicId, access);
		if (user == null || !access.allowedTo("delete_message_watchers", boards.get(boardId).projectId())) {
			throw new ForbiddenException();
		}
		BoardService.Watchers.set(db, TYPE, m.rootId(), principalId, false);
	}

	// =========================================================================================
	// writing
	// =========================================================================================

	/**
	 * {@code MessagesController#new}: {@code add_messages}; {@code params}: {@code subject},
	 * {@code content}, {@code sticky} / {@code locked} (with {@code edit_messages}), {@code uploads}.
	 */
	public Saved create(long boardId, UserAccount user, AccessControl access, Map<String, Object> params) {
		BoardService.Board b = boards.find(boardId, access);
		if (user == null || !access.allowedTo("add_messages", b.projectId())) {
			throw new ForbiddenException();
		}
		boolean edit = access.allowedTo("edit_messages", b.projectId());
		String subject = str(params, "subject");
		String content = str(params, "content");
		validate(subject, content, false);
		boolean sticky = edit && flag(params.get("sticky"));
		boolean locked = edit && flag(params.get("locked"));
		Instant now = clock.instant();
		long id = db.inTransaction(tx -> {
			long m = tx.insertAndGetKey(PreparedSql.of("insert into messages (board_id, parent_id, subject, content, author_id, replies_count,"
					+ " created_on, updated_on, locked, sticky) values (?, null, ?, ?, ?, 0, ?, ?, ?, ?)", boardId, subject, content, user.id(),
					now, now, locked, sticky ? 1 : 0));
			afterCreate(tx, m, null, boardId, user.id());
			return m;
		});
		int failed = attach(id, params.get("uploads"));
		MailEvents.add(new MailEvents.MessagePosted(id));
		return new Saved(id, id, failed);
	}

	/** {@code MessagesController#reply}: {@code add_messages}, not in a locked topic. */
	public Saved reply(long boardId, long topicId, UserAccount user, AccessControl access, Map<String, Object> params) {
		Message m = find(boardId, topicId, access);
		Message topic = m.parentId() == null ? m : get(m.parentId());
		BoardService.Board b = boards.get(boardId);
		if (user == null || !access.allowedTo("add_messages", b.projectId())) {
			throw new ForbiddenException();
		}
		String subject = str(params, "subject");
		String content = str(params, "content");
		validate(subject, content, topic.locked());
		Instant now = clock.instant();
		long id = db.inTransaction(tx -> {
			long r = tx.insertAndGetKey(PreparedSql.of("insert into messages (board_id, parent_id, subject, content, author_id, replies_count,"
					+ " created_on, updated_on, locked, sticky) values (?, ?, ?, ?, ?, 0, ?, ?, ?, 0)", boardId, topic.id(), subject, content,
					user.id(), now, now, false));
			afterCreate(tx, r, topic.id(), boardId, user.id());
			return r;
		});
		int failed = attach(id, params.get("uploads"));
		MailEvents.add(new MailEvents.MessagePosted(id));
		return new Saved(id, topic.id(), failed);
	}

	/**
	 * {@code MessagesController#edit}: {@code editable_by?}; {@code subject}, {@code content}, and with
	 * {@code edit_messages} {@code sticky}, {@code locked} and {@code board_id} (another board of the
	 * project; the topic and its replies move).
	 */
	public Saved update(long boardId, long messageId, UserAccount user, AccessControl access, Map<String, Object> params) {
		Message m = find(boardId, messageId, access);
		BoardService.Board b = boards.get(boardId);
		if (!editable(m, user, access, b.projectId())) {
			throw new ForbiddenException();
		}
		boolean edit = access.allowedTo("edit_messages", b.projectId());
		String subject = params.containsKey("subject") ? str(params, "subject") : m.subject();
		String content = params.containsKey("content") ? str(params, "content") : m.content();
		boolean sticky = edit && params.containsKey("sticky") ? flag(params.get("sticky")) : m.sticky();
		boolean locked = edit && params.containsKey("locked") ? flag(params.get("locked")) : m.locked();
		long newBoard = boardId;
		if (edit && params.get("board_id") != null && !String.valueOf(params.get("board_id")).isBlank()) {
			try {
				newBoard = Long.parseLong(String.valueOf(params.get("board_id")).strip());
			} catch (NumberFormatException e) {
				newBoard = -1;
			}
		}
		validate(subject, content, false);
		final long target = newBoard;
		if (target != boardId && boards.boards(b.projectId()).stream().noneMatch(x -> x.id() == target)) {
			throw ValidationException.of("board_id", "error.invalid"); // belongs_to :board (another project's board: not found)
		}
		boolean changed = !Objects.equals(subject, m.subject()) || !Objects.equals(content, m.content()) || sticky != m.sticky()
				|| locked != m.locked() || target != boardId;
		Instant now = clock.instant();
		db.inTransaction(tx -> {
			if (changed) {
				tx.update(PreparedSql.of("update messages set subject = ?, content = ?, sticky = ?, locked = ?, board_id = ?, updated_on = ?"
						+ " where id = ?", subject, content, sticky ? 1 : 0, locked, target, now, m.id()));
			}
			if (target != boardId) {
				// update_messages_board: the topic and its replies, then both boards' counters
				tx.update(PreparedSql.of("update messages set board_id = ? where id = ? or parent_id = ?", target, m.rootId(), m.rootId()));
				resetBoard(tx, boardId);
				resetBoard(tx, target);
			}
			return null;
		});
		return new Saved(m.id(), m.rootId(), attach(m.id(), params.get("uploads")));
	}

	/** {@code MessagesController#destroy}: {@code destroyable_by?}; the topic id when a reply was deleted, else null. */
	public Long destroy(long boardId, long messageId, UserAccount user, AccessControl access) {
		Message m = find(boardId, messageId, access);
		BoardService.Board b = boards.get(boardId);
		if (!destroyable(m, user, access, b.projectId())) {
			throw new ForbiddenException();
		}
		List<Long> ids = new ArrayList<>(db.queryList(PreparedSql.of("select id from messages where parent_id = ?", m.id()), r -> r.getLong(1)));
		ids.add(m.id());
		List<AttachmentService.Attachment> files = attachmentsOf(db, attachments, ids);
		db.inTransaction(tx -> {
			deleteRows(tx, ids);
			if (m.parentId() != null) {
				resetTopic(tx, m.parentId());
			}
			resetBoard(tx, m.boardId());
			return null;
		});
		if (attachments != null) {
			files.forEach(attachments::deleteFileIfUnused);
		}
		return m.parentId();
	}

	/** {@code MessagesController#quote}: {@code add_messages}, not in a locked topic. */
	public Quote quote(long boardId, long messageId, UserAccount user, AccessControl access) {
		Message m = find(boardId, messageId, access);
		// MessagesController#quote: add_messages (the lock only hides the link)
		if (user == null || !access.allowedTo("add_messages", boards.get(boardId).projectId())) {
			throw new ForbiddenException();
		}
		String subject = m.subject() == null ? "" : m.subject();
		return new Quote(subject.startsWith("RE:") ? subject : "RE: " + subject, m.authorName() == null ? "" : m.authorName(),
				m.content(), m.parentId() == null, m.id());
	}

	/**
	 * {@code build_quote}: the header and the text, each line prefixed with "&gt; ", {@code <pre>}
	 * blocks shortened to "[...]", then a blank line.
	 */
	public static String quoteText(String header, String text, String partial) {
		String q = partial != null && !partial.isBlank() ? partial
				: java.util.regex.Pattern.compile("<pre>(.*?)</pre>", java.util.regex.Pattern.DOTALL).matcher(text == null ? "" : text.strip())
						.replaceAll("[...]");
		return header + "\n> " + q.replaceAll("(\\r?\\n|\\r\\n?)", "\n> ") + "\n\n";
	}

	/** Deletes an attachment of a message ({@code acts_as_attachable}: {@code edit_messages}). */
	public void deleteAttachment(long attachmentId, UserAccount user, AccessControl access) {
		AttachmentService.Attachment a = attachments.find(attachmentId).orElseThrow(() -> new NotFoundException("attachment " + attachmentId));
		if (!TYPE.equals(a.containerType()) || a.containerId() == null) {
			throw new IllegalArgumentException("not a message attachment");
		}
		Message m = get(a.containerId());
		BoardService.Board b = boards.find(m.boardId(), access);
		if (user == null || !access.allowedTo("edit_messages", b.projectId())) {
			throw new ForbiddenException();
		}
		db.update(PreparedSql.of("delete from attachments where id = ?", attachmentId));
		attachments.deleteFileIfUnused(a);
	}

	/** after_create: the author watches the topic, then {@code reset_counters!}. */
	private static void afterCreate(SqlOperations tx, long id, Long parentId, long boardId, long authorId) {
		long root = parentId == null ? id : parentId;
		if (tx.queryOne(PreparedSql.of("select count(*) from watchers where watchable_type = ? and watchable_id = ? and user_id = ?", TYPE, root,
				authorId), r -> r.getLong(1)).orElse(0L) == 0) {
			tx.insertAndGetKey(PreparedSql.of("insert into watchers (watchable_type, watchable_id, user_id) values (?, ?, ?)", TYPE, root,
					authorId));
		}
		if (parentId != null) {
			resetTopic(tx, parentId);
		}
		resetBoard(tx, boardId);
	}

	/** The topic's {@code replies_count} (counter cache) and {@code last_reply_id}. */
	private static void resetTopic(SqlOperations tx, long topicId) {
		// read first: MySQL refuses a subquery on the table being updated
		record Counts(long count, Long max) {
		}
		Counts c = tx.queryOne(PreparedSql.of("select count(*), max(id) from messages where parent_id = ?", topicId),
				r -> new Counts(r.getLong(1), r.getLong(1) == 0 ? null : Long.valueOf(r.getLong(2)))).orElseThrow();
		tx.update(PreparedSql.of("update messages set replies_count = ?, last_reply_id = ? where id = ?", c.count(),
				BoardService.nullableId(c.max()), topicId));
	}

	/** {@code Board.reset_counters!}. */
	static void resetBoard(SqlOperations tx, long boardId) {
		tx.update(PreparedSql.of("update boards set topics_count = (select count(*) from messages where board_id = ? and parent_id is null),"
				+ " messages_count = (select count(*) from messages where board_id = ?), last_message_id = (select max(id) from messages"
				+ " where board_id = ?) where id = ?", boardId, boardId, boardId, boardId));
	}

	/** The rows of messages and what belongs to them: attachments, watchers, reactions. */
	static void deleteRows(SqlOperations tx, List<Long> ids) {
		if (ids.isEmpty()) {
			return;
		}
		tx.update(SqlFragment.join("AND", List.of(SqlFragment.of("container_type = ?", TYPE), SqlFragment.in("container_id", ids)))
				.toSql("delete from attachments where"));
		tx.update(SqlFragment.join("AND", List.of(SqlFragment.of("watchable_type = ?", TYPE), SqlFragment.in("watchable_id", ids)))
				.toSql("delete from watchers where"));
		tx.update(SqlFragment.join("AND", List.of(SqlFragment.of("reactable_type = ?", TYPE), SqlFragment.in("reactable_id", ids)))
				.toSql("delete from reactions where"));
		// replies before topics (parent_id)
		tx.update(SqlFragment.join("AND", List.of(SqlFragment.of("parent_id is not null"), SqlFragment.in("id", ids)))
				.toSql("delete from messages where"));
		tx.update(SqlFragment.in("id", ids).toSql("delete from messages where"));
	}

	/**
	 * {@code validates_presence_of :subject, :content}, the subject's length (255), then
	 * {@code cannot_reply_to_locked_topic}.
	 */
	static void validate(String subject, String content, boolean lockedTopic) {
		ValidationException.Collector c = new ValidationException.Collector();
		c.check(subject != null && !subject.isBlank(), "subject", "error.blank");
		c.check(content != null && !content.isBlank(), "content", "error.blank");
		c.check(subject == null || subject.codePointCount(0, subject.length()) <= 255, "subject", "error.tooLong");
		c.check(!lockedTopic, "base", "error.message.locked");
		c.throwIfAny();
	}

	/** {@code save_attachments}: each upload by its token; the failed ones are counted. */
	private int attach(long messageId, Object uploads) {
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
				AttachmentService.attach(tx, p, messageId, TYPE);
				return null;
			});
		}
		return failed;
	}

	/** {@code sticky=}: true or "1". */
	private static boolean flag(Object v) {
		return v instanceof Boolean b ? b : v != null && (String.valueOf(v).equals("1") || String.valueOf(v).equals("true"));
	}

	private static String str(Map<String, Object> params, String key) {
		Object v = params.get(key);
		return v == null ? null : String.valueOf(v);
	}
}
