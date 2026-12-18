/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.board;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.Row;
import org.tamacat.tickets.admin.Positioned;
import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;

/**
 * Forums (T-602), Redmine's {@code Board} and {@code BoardsController}: the boards of a project as a
 * tree ({@code acts_as_tree}, {@code acts_as_positioned} in the project and parent), their counters
 * and watchers.
 * <ul>
 * <li>{@code view_messages} to see a board, {@code manage_boards} to add, edit, move and delete
 * one.</li>
 * <li>Deleting a board deletes its messages (with their attachments, watchers and reactions) and its
 * watchers; the boards below become root boards ({@code :dependent => :nullify}).</li>
 * </ul>
 */
public final class BoardService {

	public static final String TYPE = "Board";

	private static final Positioned POSITIONED = new Positioned("boards", "project_id", "parent_id");

	private final Database db;
	private final AttachmentService attachments;

	public record Board(long id, long projectId, String projectIdentifier, String projectName, int projectStatus, String name,
			String description, Integer position, int topicsCount, int messagesCount, Long lastMessageId, Long parentId) {
	}

	/** A message in a list: the last message of a board or the last reply of a topic. */
	public record LastMessage(long id, long boardId, Long parentId, String subject, Long authorId, String authorName, Instant createdOn) {
	}

	/** A board and its depth in the tree ({@code Board.board_tree}). */
	public record Node(Board board, int level) {
	}

	public BoardService(Database db, AttachmentService attachments) {
		this.db = Objects.requireNonNull(db, "db");
		this.attachments = attachments;
	}

	private static final String COLUMNS = "b.id, b.project_id, p.identifier, p.name project_name, p.status, b.name, b.description, b.position,"
			+ " b.topics_count, b.messages_count, b.last_message_id, b.parent_id";
	private static final String FROM = " from boards b join projects p on p.id = b.project_id";

	private static Board board(Row r) throws java.sql.SQLException {
		return new Board(r.getLong("id"), r.getLong("project_id"), r.getString("identifier"), r.getString("project_name"), r.getInt("status"),
				r.getString("name"), r.getString("description"), r.getNullableInt("position"), r.getInt("topics_count"),
				r.getInt("messages_count"), r.getNullableLong("last_message_id"), r.getNullableLong("parent_id"));
	}

	// =========================================================================================
	// reading
	// =========================================================================================

	/** {@code project.boards}: by position. */
	public List<Board> boards(long projectId) {
		return db.queryList(PreparedSql.of("select " + COLUMNS + FROM + " where b.project_id = ? order by b.position, b.id", projectId),
				BoardService::board);
	}

	/** {@code Board.board_tree}: the roots by position, each followed by its children. */
	public static List<Node> tree(List<Board> boards) {
		List<Node> out = new ArrayList<>();
		tree(boards, null, 0, out, new HashSet<>());
		return out;
	}

	private static void tree(List<Board> boards, Long parentId, int level, List<Node> out, Set<Long> seen) {
		boards.stream().filter(b -> Objects.equals(b.parentId(), parentId))
				.sorted(java.util.Comparator.comparing((Board b) -> b.position() == null ? Integer.MIN_VALUE : b.position()))
				.forEach(b -> {
					if (seen.add(b.id())) {
						out.add(new Node(b, level));
						tree(boards, b.id(), level + 1, out, seen);
					}
				});
	}

	/** A board by id, without checking the user (404 when missing). */
	public Board get(long boardId) {
		return db.queryOne(PreparedSql.of("select " + COLUMNS + FROM + " where b.id = ?", boardId), BoardService::board)
				.orElseThrow(() -> new NotFoundException("board " + boardId));
	}

	/** A board the user may see: 404 when there is none, 403 without {@code view_messages}. */
	public Board find(long boardId, AccessControl access) {
		Board b = get(boardId);
		if (!access.allowedTo("view_messages", b.projectId())) {
			throw new ForbiddenException();
		}
		return b;
	}

	/** {@code find_board_if_available}: a board of the project (404 when it belongs to another). */
	public Board find(long projectId, long boardId, AccessControl access) {
		Board b = find(boardId, access);
		if (b.projectId() != projectId) {
			throw new NotFoundException("board " + boardId);
		}
		return b;
	}

	/** The last messages of boards (or the last replies of topics), by id. */
	public Map<Long, LastMessage> messages(List<Long> ids) {
		UserNames names = UserNames.of(db);
		Map<Long, LastMessage> out = new java.util.HashMap<>();
		List<Long> l = ids.stream().filter(Objects::nonNull).distinct().toList();
		if (l.isEmpty()) {
			return out;
		}
		db.queryList(org.tamacat.tickets.permission.SqlFragment.in("m.id", l).toSql("select m.id, m.board_id, m.parent_id, m.subject,"
				+ " m.author_id, m.created_on, u.firstname, u.lastname, u.login from messages m left join users u on u.id = m.author_id where"),
				r -> new LastMessage(r.getLong("id"), r.getLong("board_id"), r.getNullableLong("parent_id"), r.getString("subject"),
						r.getNullableLong("author_id"), r.getString("login") == null ? null
								: names.name(r.getString("firstname"), r.getString("lastname"), r.getString("login")),
						r.getInstant("created_on")))
				.forEach(m -> out.put(m.id(), m));
		return out;
	}

	// =========================================================================================
	// watching
	// =========================================================================================

	public boolean watching(long boardId, UserAccount user) {
		return user != null && Watchers.watched(db, TYPE, boardId, user.id());
	}

	/** {@code WatchersController#watch} / {@code unwatch} of a board the user sees. */
	public void watch(long boardId, UserAccount user, AccessControl access, boolean watch) {
		if (user == null) {
			throw new ForbiddenException();
		}
		find(boardId, access);
		Watchers.set(db, TYPE, boardId, user.id(), watch);
	}

	// =========================================================================================
	// managing (the project's settings)
	// =========================================================================================

	/**
	 * {@code BoardsController#create}: {@code manage_boards}; {@code params}: {@code name},
	 * {@code description}, {@code parent_id}, {@code position}.
	 */
	public long create(long projectId, UserAccount user, AccessControl access, Map<String, Object> params) {
		manageable(projectId, user, access);
		String name = str(params, "name");
		String description = str(params, "description");
		Long parentId = parentId(params);
		Integer position = position(params);
		validate(projectId, null, name, description, parentId, parentId != null);
		return db.inTransaction(tx -> {
			Map<String, Object> scope = POSITIONED.scope(projectId, parentId);
			int pos = position != null ? position : POSITIONED.defaultPosition(tx, scope, true);
			long id = tx.insertAndGetKey(PreparedSql.of("insert into boards (project_id, name, description, position, topics_count,"
					+ " messages_count, parent_id) values (?, ?, ?, ?, 0, 0, ?)", projectId, name, description, pos, nullableId(parentId)));
			POSITIONED.afterSave(tx, id, true, scope, scope, null, pos);
			return id;
		});
	}

	/** {@code BoardsController#update}: the attributes given ({@code position} alone moves the board). */
	public void update(long projectId, long boardId, UserAccount user, AccessControl access, Map<String, Object> params) {
		manageable(projectId, user, access);
		Board b = find(projectId, boardId, access);
		String name = params.containsKey("name") ? str(params, "name") : b.name();
		String description = params.containsKey("description") ? str(params, "description") : b.description();
		Long parentId = params.containsKey("parent_id") ? parentId(params) : b.parentId();
		Integer position = params.containsKey("position") ? position(params) : b.position();
		validate(projectId, b.id(), name, description, parentId, !Objects.equals(parentId, b.parentId()));
		db.inTransaction(tx -> {
			Map<String, Object> scope = POSITIONED.scope(projectId, parentId);
			Map<String, Object> was = POSITIONED.scope(projectId, b.parentId());
			Integer pos = position == null ? Integer.valueOf(POSITIONED.defaultPosition(tx, scope, false)) : position;
			tx.update(PreparedSql.of("update boards set name = ?, description = ?, parent_id = ?, position = ? where id = ?", name, description,
					nullableId(parentId), pos, b.id()));
			POSITIONED.afterSave(tx, b.id(), false, scope, was, b.position(), pos);
			return null;
		});
	}

	/** {@code BoardsController#destroy}. */
	public void destroy(long projectId, long boardId, UserAccount user, AccessControl access) {
		manageable(projectId, user, access);
		Board b = find(projectId, boardId, access);
		List<Long> messageIds = db.queryList(PreparedSql.of("select id from messages where board_id = ?", b.id()), r -> r.getLong(1));
		List<AttachmentService.Attachment> files = MessageService.attachmentsOf(db, attachments, messageIds);
		db.inTransaction(tx -> {
			MessageService.deleteRows(tx, messageIds);
			tx.update(PreparedSql.of("update boards set parent_id = null where parent_id = ?", b.id()));
			tx.update(PreparedSql.of("delete from watchers where watchable_type = ? and watchable_id = ?", TYPE, b.id()));
			tx.update(PreparedSql.of("delete from boards where id = ?", b.id()));
			POSITIONED.afterDestroy(tx, b.id(), POSITIONED.scope(projectId, b.parentId()), b.position());
			return null;
		});
		if (attachments != null) {
			files.forEach(attachments::deleteFileIfUnused);
		}
	}

	private void manageable(long projectId, UserAccount user, AccessControl access) {
		if (user == null || !access.allowedTo("manage_boards", projectId)) {
			throw new ForbiddenException();
		}
	}

	/**
	 * {@code validates_presence_of :name, :description}, the lengths (30, 255), then
	 * {@code validate_board}: a changed parent must be another board of the project, not below this one.
	 */
	private void validate(long projectId, Long boardId, String name, String description, Long parentId, boolean parentChanged) {
		ValidationException.Collector c = new ValidationException.Collector();
		c.check(name != null && !name.isBlank(), "name", "error.blank");
		c.check(description != null && !description.isBlank(), "description", "error.blank");
		c.check(name == null || name.codePointCount(0, name.length()) <= 30, "name", "error.tooLong");
		c.check(description == null || description.codePointCount(0, description.length()) <= 255, "description", "error.tooLong");
		if (parentId != null && parentChanged) {
			c.check(validParents(projectId, boardId).stream().anyMatch(n -> n.board().id() == parentId), "parent_id", "error.invalid");
		}
		c.throwIfAny();
	}

	/** {@code valid_parents}: the project's boards except this one and those below it. */
	public List<Node> validParents(long projectId, Long boardId) {
		List<Board> boards = boards(projectId);
		Set<Long> excluded = new HashSet<>();
		if (boardId != null) {
			excluded.add(boardId);
			boolean added = true;
			while (added) {
				added = false;
				for (Board x : boards) {
					if (x.parentId() != null && excluded.contains(x.parentId()) && excluded.add(x.id())) {
						added = true;
					}
				}
			}
		}
		return tree(boards.stream().filter(b -> !excluded.contains(b.id())).toList());
	}

	private static Long parentId(Map<String, Object> params) {
		Object v = params.get("parent_id");
		if (v == null || String.valueOf(v).isBlank()) {
			return null;
		}
		try {
			return Long.valueOf(String.valueOf(v).strip());
		} catch (NumberFormatException e) {
			return -1L; // no such board: invalid
		}
	}

	private static Integer position(Map<String, Object> params) {
		Object v = params.get("position");
		if (v == null || String.valueOf(v).isBlank()) {
			return null;
		}
		try {
			return Integer.valueOf(String.valueOf(v).strip());
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static String str(Map<String, Object> params, String key) {
		Object v = params.get(key);
		return v == null ? null : String.valueOf(v);
	}

	/** Shared watcher rows (boards and topics). */
	static final class Watchers {
		private Watchers() {
		}

		static boolean watched(Database db, String type, long id, long userId) {
			return db.queryOne(PreparedSql.of("select count(*) from watchers where watchable_type = ? and watchable_id = ? and user_id = ?",
					type, id, userId), r -> r.getLong(1)).orElse(0L) > 0;
		}

		static void set(Database db, String type, long id, long userId, boolean watch) {
			if (!watch) {
				db.update(PreparedSql.of("delete from watchers where watchable_type = ? and watchable_id = ? and user_id = ?", type, id,
						userId));
			} else if (!watched(db, type, id, userId)) {
				db.insertAndGetKey(PreparedSql.of("insert into watchers (watchable_type, watchable_id, user_id) values (?, ?, ?)", type, id,
						userId));
			}
		}
	}

	/** A nullable id column's value ({@code null} needs its type). */
	static Object nullableId(Long id) {
		return id == null ? org.tamacat.dao.BindValue.ofNull(java.sql.Types.INTEGER) : id;
	}
}
