/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.board.BoardService;
import org.tamacat.tickets.board.BoardService.Board;
import org.tamacat.tickets.board.MessageService;
import org.tamacat.tickets.board.MessageService.Message;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.format.FormatContext;
import org.tamacat.tickets.format.TextFormatter;
import org.tamacat.tickets.issue.query.IssueQuery;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.reaction.ReactionService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;
import org.tamacat.tickets.web.Messages;
import org.tamacat.tickets.web.WebSession;

/**
 * Forums (T-602), Redmine's {@code BoardsController}, {@code MessagesController} and the watchers of
 * boards and topics.
 *
 * <pre>
 * GET    /api/boards?project=                       the boards as a tree, with their counters and last messages
 * GET    /api/boards/new?project=                   the parents a new board may have
 * GET    /api/boards/{id}?sort=&amp;desc=&amp;page=&amp;per_page=  a board and a page of its topics
 * GET    /api/boards/{id}/edit                      a board and its possible parents
 * POST   /api/boards?project=                       {"board": {"name", "description", "parent_id"}}
 * PUT    /api/boards/{id}                           {"board": {...}} ("position" moves it)
 * DELETE /api/boards/{id}
 * POST   /api/boards/{id}/watch                     {"watch": true|false}
 * POST   /api/boards/{id}/topics                    {"message": {"subject", "content", "sticky", "locked", "uploads"}}
 * GET    /api/boards/{id}/topics/{mid}?page=&amp;r=     a topic (or the topic of a reply) and a page of replies
 * GET    /api/boards/{id}/topics/{mid}/quote        {"subject", "content"} to reply with
 * POST   /api/boards/{id}/topics/{mid}/replies      {"reply": {"subject", "content", "uploads"}}
 * PUT    /api/boards/{id}/topics/{mid}              {"message": {...}} (a topic or a reply)
 * DELETE /api/boards/{id}/topics/{mid}
 * POST   /api/boards/{id}/topics/{mid}/watch        {"watch": true|false}
 * POST   /api/boards/{id}/topics/{mid}/watchers     {"user_ids": [...]}
 * DELETE /api/boards/{id}/topics/{mid}/watchers/{userId}
 * </pre>
 */
@WebServlet(urlPatterns = { "/api/boards", "/api/boards/*" })
public class BoardsApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	private BoardService boards() {
		return new BoardService(app().db(), app().attachments());
	}

	private MessageService messages() {
		return new MessageService(app().db(), app().clock(), app().attachments());
	}

	private Project project(String key, AccessControl access) {
		return new ProjectOverviewService(app().db(), app().settings()).visibleProject(key == null ? "" : key, access);
	}

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		String[] seg = segments(req);
		if (seg.length == 0) {
			index(req, res, access);
		} else if (seg.length == 1 && seg[0].equals("new")) {
			Project p = project(req.getParameter("project"), access);
			if (!access.allowedTo("manage_boards", p.id())) {
				throw new ForbiddenException();
			}
			ApiSupport.ok(res, Json.createObjectBuilder().add("project", projectJson(p.id(), p.identifier(), p.name()))
					.add("parents", nodes(boards().validParents(p.id(), null))).build());
		} else if (seg.length == 1) {
			show(req, res, user, access, id(seg[0]));
		} else if (seg.length == 2 && seg[1].equals("edit")) {
			Board b = boards().find(id(seg[0]), access);
			if (!access.allowedTo("manage_boards", b.projectId())) {
				throw new ForbiddenException();
			}
			ApiSupport.ok(res, Json.createObjectBuilder().add("board", boardJson(b)).add("project", projectJson(b))
					.add("parents", nodes(boards().validParents(b.projectId(), b.id()))).build());
		} else if (seg.length == 4 && seg[1].equals("topics") && seg[3].equals("quote")) {
			quote(res, user, access, id(seg[0]), id(seg[2]));
		} else if (seg.length == 3 && seg[1].equals("topics")) {
			topic(req, res, user, access, id(seg[0]), id(seg[2]));
		} else {
			throw new NotFoundException(req.getPathInfo());
		}
	}

	/** {@code BoardsController#index}: the project's boards as a tree. */
	private void index(HttpServletRequest req, HttpServletResponse res, AccessControl access) throws IOException {
		Project p = project(req.getParameter("project"), access);
		if (!access.allowedTo("view_messages", p.id())) {
			throw new ForbiddenException();
		}
		BoardService s = boards();
		List<BoardService.Node> tree = BoardService.tree(s.boards(p.id()));
		Map<Long, BoardService.LastMessage> last = s.messages(tree.stream().map(n -> n.board().lastMessageId()).toList());
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (BoardService.Node n : tree) {
			JsonObjectBuilder o = boardJson(n.board()).add("level", n.level());
			BoardService.LastMessage m = n.board().lastMessageId() == null ? null : last.get(n.board().lastMessageId());
			if (m == null) {
				o.addNull("lastMessage");
			} else {
				o.add("lastMessage", lastJson(m));
			}
			a.add(o);
		}
		ApiSupport.ok(res, Json.createObjectBuilder().add("project", projectJson(p.id(), p.identifier(), p.name())).add("boards", a)
				.add("manage", access.allowedTo("manage_boards", p.id())).build());
	}

	/** {@code BoardsController#show}: the board, its topics (sticky first), the rights. */
	private void show(HttpServletRequest req, HttpServletResponse res, UserAccount user, AccessControl access, long id) throws IOException {
		BoardService s = boards();
		Board b = s.find(id, access);
		int perPage = parseInt(req.getParameter("per_page"), IssueQuery.PER_PAGE_OPTIONS.get(0));
		if (!IssueQuery.PER_PAGE_OPTIONS.contains(perPage)) {
			perPage = IssueQuery.PER_PAGE_OPTIONS.get(0);
		}
		int page = Math.max(1, parseInt(req.getParameter("page"), 1));
		String sort = req.getParameter("sort");
		if (sort == null || !List.of("created_on", "replies", "updated_on").contains(sort)) {
			sort = "updated_on";
		}
		boolean desc = !"false".equals(req.getParameter("desc"));
		MessageService.Page topics = messages().topics(b, sort, desc, (page - 1) * perPage, perPage);
		Map<Long, BoardService.LastMessage> last = s.messages(topics.items().stream().map(Message::lastReplyId).toList());
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (Message m : topics.items()) {
			JsonObjectBuilder o = messageJson(m);
			BoardService.LastMessage r = m.lastReplyId() == null ? null : last.get(m.lastReplyId());
			if (r == null) {
				o.addNull("lastReply");
			} else {
				o.add("lastReply", lastJson(r));
			}
			a.add(o);
		}
		ApiSupport.ok(res, Json.createObjectBuilder().add("board", boardJson(b)).add("project", projectJson(b)).add("topics", a)
				.add("total", topics.total()).add("page", page).add("perPage", perPage).add("sort", sort).add("desc", desc)
				.add("watching", s.watching(b.id(), user))
				.add("rights", Json.createObjectBuilder().add("add", user != null && access.allowedTo("add_messages", b.projectId()))
						.add("edit", access.allowedTo("edit_messages", b.projectId())).add("manage", access.allowedTo("manage_boards", b.projectId()))
						.add("watch", user != null))
				.build());
	}

	/** {@code MessagesController#show}: the topic, a page of replies (the page of {@code r} when given). */
	private void topic(HttpServletRequest req, HttpServletResponse res, UserAccount user, AccessControl access, long boardId, long messageId)
			throws IOException {
		MessageService s = messages();
		Message found = s.find(boardId, messageId, access);
		Message topic = found.parentId() == null ? found : s.get(found.parentId());
		Board b = boards().get(boardId);
		int page;
		if (req.getParameter("page") == null && req.getParameter("r") != null) {
			page = s.pageOf(topic.id(), parseLong(req.getParameter("r")));
		} else {
			page = Math.max(1, parseInt(req.getParameter("page"), 1));
		}
		MessageService.Page replies = s.replies(topic.id(), (page - 1) * MessageService.REPLIES_PER_PAGE, MessageService.REPLIES_PER_PAGE);
		List<Long> ids = new ArrayList<>();
		ids.add(topic.id());
		replies.items().forEach(m -> ids.add(m.id()));
		Map<Long, List<AttachmentService.Attachment>> files = s.attachments(ids);
		MessageService.Rights rights = s.rights(topic, b, user, access);
		ReactionService reactions = ReactionsApi.service(app());
		boolean reactionsOn = reactions.enabled();
		boolean reactionEditable = reactionsOn && reactions.editable(access, user, ReactionService.MESSAGE, topic.id());
		Map<Long, ReactionService.Detail> details = reactionsOn ? reactions.details(access, user, ReactionService.MESSAGE, ids) : Map.of();
		Map<Long, String> authors = new HashMap<>();
		JsonObjectBuilder t = messageBody(req, access, user, b, topic, files.getOrDefault(topic.id(), List.of()), authors)
				.add("editable", s.editable(topic, user, access, b.projectId())).add("destroyable", s.destroyable(topic, user, access, b.projectId()));
		if (reactionsOn) {
			t.add("reaction", ReactionsApi.json(details.getOrDefault(topic.id(), ReactionService.Detail.EMPTY), reactionEditable));
		}
		JsonArrayBuilder rs = Json.createArrayBuilder();
		for (Message m : replies.items()) {
			JsonObjectBuilder o = messageBody(req, access, user, b, m, files.getOrDefault(m.id(), List.of()), authors)
					.add("editable", s.editable(m, user, access, b.projectId())).add("destroyable", s.destroyable(m, user, access, b.projectId()));
			if (reactionsOn) {
				o.add("reaction", ReactionsApi.json(details.getOrDefault(m.id(), ReactionService.Detail.EMPTY), reactionEditable));
			}
			rs.add(o);
		}
		JsonObjectBuilder out = Json.createObjectBuilder().add("board", boardJson(b)).add("project", projectJson(b)).add("topic", t)
				.add("replies", rs).add("replyCount", replies.total()).add("page", page).add("perPage", MessageService.REPLIES_PER_PAGE)
				.add("thumbnails", ApiSupport.thumbnails(app().attachments().thumbnails())).add("watching", s.watching(topic.id(), user))
				.add("rights", Json.createObjectBuilder().add("reply", rights.reply()).add("edit", rights.editTopic())
						.add("delete", rights.deleteTopic()).add("editMessages", access.allowedTo("edit_messages", b.projectId()))
						.add("watch", user != null).add("addWatchers", rights.addWatchers()).add("deleteWatchers", rights.deleteWatchers())
						.add("deleteAttachments", rights.deleteAttachments()));
		List<MessageService.Watcher> watchers = s.watchers(topic.id());
		// the watchers' box: add_message_watchers, or some watchers and view_message_watchers
		if (rights.addWatchers() || (!watchers.isEmpty() && rights.viewWatchers())) {
			JsonArrayBuilder w = Json.createArrayBuilder();
			watchers.forEach(x -> w.add(watcherJson(x)));
			out.add("watchers", w);
		} else {
			out.addNull("watchers");
		}
		if (rights.addWatchers()) {
			JsonArrayBuilder c = Json.createArrayBuilder();
			s.watcherCandidates(b.projectId(), topic.id()).forEach(x -> c.add(watcherJson(x)));
			out.add("watcherCandidates", c);
		}
		if (access.allowedTo("edit_messages", b.projectId())) {
			out.add("boards", nodes(BoardService.tree(boards().boards(b.projectId()))));
		}
		ApiSupport.ok(res, out.build());
	}

	/** {@code MessagesController#quote}: "RE: subject" and the quoted text ({@code default_language}'s "X wrote"). */
	private void quote(HttpServletResponse res, UserAccount user, AccessControl access, long boardId, long messageId) throws IOException {
		MessageService.Quote q = messages().quote(boardId, messageId, user, access);
		String lang = app().settings().raw("default_language").map(String::strip).filter(x -> !x.isEmpty()).orElse("en");
		String header = q.root() ? Messages.get(lang, "mail.userWrote").replace("{value}", q.authorName())
				: Messages.get(lang, "message.userWroteIn").replace("{value}", q.authorName()).replace("{link}", "message#" + q.id());
		ApiSupport.ok(res, Json.createObjectBuilder().add("subject", q.subject())
				.add("content", MessageService.quoteText(header, q.content(), null)).build());
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		String[] seg = segments(req);
		JsonObject body = ApiSupport.readObject(req);
		if (seg.length == 0) {
			Project p = project(req.getParameter("project"), access);
			long id = boards().create(p.id(), user, access, params(body, "board"));
			ApiSupport.write(res, HttpServletResponse.SC_CREATED, Json.createObjectBuilder().add("id", id).build());
		} else if (seg.length == 2 && seg[1].equals("watch")) {
			boolean watch = body.getBoolean("watch", true);
			boards().watch(id(seg[0]), user, access, watch);
			ApiSupport.ok(res, Json.createObjectBuilder().add("watching", watch).build());
		} else if (seg.length == 2 && seg[1].equals("topics")) {
			MessageService.Saved saved = messages().create(id(seg[0]), user, access, params(body, "message"));
			ApiSupport.write(res, HttpServletResponse.SC_CREATED, savedJson(saved));
		} else if (seg.length == 4 && seg[1].equals("topics") && seg[3].equals("replies")) {
			MessageService s = messages();
			MessageService.Saved saved = s.reply(id(seg[0]), id(seg[2]), user, access, params(body, "reply"));
			ApiSupport.write(res, HttpServletResponse.SC_CREATED, savedJson(saved));
		} else if (seg.length == 4 && seg[1].equals("topics") && seg[3].equals("watch")) {
			boolean watch = body.getBoolean("watch", true);
			messages().watch(id(seg[0]), id(seg[2]), user, access, watch);
			ApiSupport.ok(res, Json.createObjectBuilder().add("watching", watch).build());
		} else if (seg.length == 4 && seg[1].equals("topics") && seg[3].equals("watchers")) {
			List<Long> ids = new ArrayList<>();
			if (body.containsKey("user_ids")) {
				body.getJsonArray("user_ids").forEach(v -> ids.add(Long.parseLong(v.toString().replace("\"", ""))));
			}
			messages().addWatchers(id(seg[0]), id(seg[2]), user, access, ids);
			ApiSupport.ok(res, Json.createObjectBuilder().add("id", id(seg[2])).build());
		} else {
			throw new NotFoundException(req.getPathInfo());
		}
	}

	@Override
	protected void doPut(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		String[] seg = segments(req);
		JsonObject body = ApiSupport.readObject(req);
		if (seg.length == 1) {
			Board b = boards().find(id(seg[0]), access);
			boards().update(b.projectId(), b.id(), user, access, params(body, "board"));
			ApiSupport.ok(res, Json.createObjectBuilder().add("id", b.id()).build());
		} else if (seg.length == 3 && seg[1].equals("topics")) {
			ApiSupport.ok(res, savedJson(messages().update(id(seg[0]), id(seg[2]), user, access, params(body, "message"))));
		} else {
			throw new NotFoundException(req.getPathInfo());
		}
	}

	@Override
	protected void doDelete(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		String[] seg = segments(req);
		if (seg.length == 1) {
			Board b = boards().find(id(seg[0]), access);
			boards().destroy(b.projectId(), b.id(), user, access);
			ApiSupport.ok(res, Json.createObjectBuilder().add("id", b.id()).add("project", b.projectIdentifier()).build());
		} else if (seg.length == 3 && seg[1].equals("topics")) {
			Long topic = messages().destroy(id(seg[0]), id(seg[2]), user, access);
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", id(seg[2])).add("board", id(seg[0]));
			if (topic == null) {
				o.addNull("topic");
			} else {
				o.add("topic", topic);
			}
			ApiSupport.ok(res, o.build());
		} else if (seg.length == 5 && seg[1].equals("topics") && seg[3].equals("watchers")) {
			messages().removeWatcher(id(seg[0]), id(seg[2]), user, access, id(seg[4]));
			ApiSupport.ok(res, Json.createObjectBuilder().add("id", id(seg[2])).build());
		} else {
			throw new NotFoundException(req.getPathInfo());
		}
	}

	// ---- JSON -----------------------------------------------------------------------------------

	private static Map<String, Object> params(JsonObject body, String key) {
		JsonObject o = body.getJsonObject(key);
		return o == null ? new HashMap<>() : IssuesApi.params(o);
	}

	private static JsonObject savedJson(MessageService.Saved saved) {
		return Json.createObjectBuilder().add("id", saved.id()).add("topic", saved.topicId()).add("failedUploads", saved.failedUploads()).build();
	}

	private static JsonObjectBuilder projectJson(long id, String identifier, String name) {
		return Json.createObjectBuilder().add("id", id).add("identifier", identifier).add("name", name);
	}

	private static JsonObjectBuilder projectJson(Board b) {
		return projectJson(b.projectId(), b.projectIdentifier(), b.projectName());
	}

	static JsonObjectBuilder boardJson(Board b) {
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", b.id()).add("name", b.name() == null ? "" : b.name())
				.add("description", b.description() == null ? "" : b.description()).add("topicsCount", b.topicsCount())
				.add("messagesCount", b.messagesCount());
		if (b.parentId() == null) {
			o.addNull("parentId");
		} else {
			o.add("parentId", b.parentId());
		}
		if (b.position() == null) {
			o.addNull("position");
		} else {
			o.add("position", b.position());
		}
		return o;
	}

	private static JsonArrayBuilder nodes(List<BoardService.Node> nodes) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		nodes.forEach(n -> a.add(boardJson(n.board()).add("level", n.level())));
		return a;
	}

	private static JsonObjectBuilder lastJson(BoardService.LastMessage m) {
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", m.id()).add("boardId", m.boardId())
				.add("topicId", m.parentId() == null ? m.id() : m.parentId()).add("subject", m.subject() == null ? "" : m.subject());
		ApiSupport.addNullable(o, "author", m.authorName());
		ApiSupport.addInstant(o, "createdOn", m.createdOn());
		return o;
	}

	private static JsonObjectBuilder messageJson(Message m) {
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", m.id()).add("boardId", m.boardId()).add("subject", m.subject() == null ? "" : m.subject())
				.add("repliesCount", m.repliesCount()).add("locked", m.locked()).add("sticky", m.sticky());
		if (m.parentId() == null) {
			o.addNull("parentId");
		} else {
			o.add("parentId", m.parentId());
		}
		if (m.authorId() == null) {
			o.addNull("authorId");
		} else {
			o.add("authorId", m.authorId());
		}
		ApiSupport.addNullable(o, "author", m.authorName());
		ApiSupport.addInstant(o, "createdOn", m.createdOn());
		ApiSupport.addInstant(o, "updatedOn", m.updatedOn());
		return o;
	}

	/** A message with its content (and as HTML) and attachments. */
	private JsonObjectBuilder messageBody(HttpServletRequest req, AccessControl access, UserAccount user, Board b, Message m,
			List<AttachmentService.Attachment> files, Map<Long, String> authors) {
		List<FormatContext.AttachmentRef> refs = files.stream()
				.map(a -> new FormatContext.AttachmentRef(a.id(), a.filename(), a.description(), a.createdOn())).toList();
		String html = new TextFormatter(app().db(), app().settings()).toHtml(m.content() == null ? "" : m.content(),
				new FormatContext(access, user, b.projectId(), refs, req.getContextPath()).withLocale(WebSession.locale(req)));
		UserNames names = UserNames.of(app().db());
		JsonArrayBuilder atts = Json.createArrayBuilder();
		for (AttachmentService.Attachment a : files) {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", a.id()).add("filename", a.filename()).add("filesize", a.filesize());
			ApiSupport.addNullable(o, "description", a.description());
			ApiSupport.addNullable(o, "author", authors.computeIfAbsent(a.authorId(),
					x -> app().users().findById(x).map(u -> u.displayName(names)).orElse(null)));
			ApiSupport.addInstant(o, "createdOn", a.createdOn());
			o.add("thumbnail", org.tamacat.tickets.attachment.Thumbnails.thumbnailable(a.filename()));
			atts.add(o);
		}
		return messageJson(m).add("content", m.content() == null ? "" : m.content()).add("html", html).add("attachments", atts);
	}

	private static JsonObjectBuilder watcherJson(MessageService.Watcher w) {
		return Json.createObjectBuilder().add("id", w.id()).add("name", w.name() == null ? "" : w.name()).add("group", w.group());
	}

	private static int parseInt(String s, int def) {
		try {
			return s == null ? def : Integer.parseInt(s.strip());
		} catch (NumberFormatException e) {
			return def;
		}
	}

	private static long parseLong(String s) {
		try {
			return Long.parseLong(s.strip());
		} catch (NumberFormatException e) {
			return 0;
		}
	}
}
