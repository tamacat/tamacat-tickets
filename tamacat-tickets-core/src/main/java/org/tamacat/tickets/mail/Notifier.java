/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.mail;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.mail.MailEvents.AccountActivated;
import org.tamacat.tickets.mail.MailEvents.ActivationRequest;
import org.tamacat.tickets.mail.MailEvents.Event;
import org.tamacat.tickets.mail.MailEvents.IssueAdded;
import org.tamacat.tickets.mail.MailEvents.JournalAdded;
import org.tamacat.tickets.mail.MailEvents.LostPassword;
import org.tamacat.tickets.mail.MailEvents.PasswordUpdated;
import org.tamacat.tickets.mail.MailEvents.Register;
import org.tamacat.tickets.mail.MailEvents.WikiContentAdded;
import org.tamacat.tickets.mail.MailEvents.WikiContentUpdated;
import org.tamacat.tickets.mail.Recipients.IssueInfo;
import org.tamacat.tickets.mail.Recipients.Person;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;

/**
 * The notification mails (DESIGN.md 5.21): Redmine 7.0.3's {@code Mailer.deliver_issue_add},
 * {@code deliver_issue_edit}, {@code deliver_wiki_content_added} and
 * {@code deliver_wiki_content_updated}, one mail per recipient in the recipient's language, put
 * in the {@link MailQueue}. Recipients follow Redmine (COMPATIBILITY.md C-10); the header fields
 * Redmine's users filter on ({@code X-Redmine-*}, {@code List-Id}) and the {@code Message-ID} /
 * {@code References} tokens (so replies thread with mails Redmine sent before) are the same.
 */
public final class Notifier {

	private static final Logger LOG = LoggerFactory.getLogger(Notifier.class);
	private static final DateTimeFormatter TOKEN_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);
	private static final Pattern NAME_ADDR = Pattern.compile("\\A\\s*(.*?)\\s*<([^<>]+)>\\s*\\z", Pattern.DOTALL);
	private static final Pattern ADDR_COMMENT = Pattern.compile("\\A\\s*([^\\s()]+)\\s*\\((.*)\\)\\s*\\z", Pattern.DOTALL);
	private static final Pattern INT = Pattern.compile("\\A\\s*[+-]?\\d+");
	private static final Pattern ATOM_PHRASE = Pattern.compile("[A-Za-z0-9!#$%&'*+/=?^_`{|}~\\- ]+");

	private final Database db;
	private final SettingsRepository settings;
	private final MailTexts texts;
	private final MailQueue queue;
	private final Clock clock;
	private final MailBody body;

	public Notifier(Database db, SettingsRepository settings, MailTexts texts, MailQueue queue, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.texts = Objects.requireNonNull(texts, "texts");
		this.queue = Objects.requireNonNull(queue, "queue");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.body = new MailBody(db, settings, texts);
	}

	public MailQueue queue() {
		return queue;
	}

	/** Builds and queues the mails of the events; a failure is logged and the other events go on. */
	public void dispatch(List<Event> events) {
		for (Event e : events) {
			try {
				List<MailMessage> mails = build(e);
				if (!mails.isEmpty()) {
					queue.enqueue(mails, clock.instant());
				}
			} catch (RuntimeException ex) {
				LOG.error("Notification of {} failed", e, ex);
			}
		}
	}

	/** The mails of an event (none when the event is not notified, {@code notified_events}). */
	public List<MailMessage> build(Event e) {
		MailSettings s = MailSettings.load(settings);
		return switch (e) {
		case IssueAdded a -> s.notified("issue_added") ? issueAdd(a.issueId(), s) : List.of();
		case JournalAdded j -> issueEdit(j.journalId(), s);
		case WikiContentAdded w -> s.notified("wiki_content_added") ? wikiContent(w.contentId(), null, false, s) : List.of();
		case WikiContentUpdated w -> s.notified("wiki_content_updated") ? wikiContent(w.contentId(), w.oldText(), true, s) : List.of();
		case MailEvents.NewsAdded n -> s.notified("news_added") ? newsAdded(n.newsId(), s) : List.of();
		case MailEvents.NewsCommentAdded c -> s.notified("news_comment_added") ? newsCommentAdded(c.commentId(), s) : List.of();
		case MailEvents.MessagePosted m -> s.notified("message_posted") ? messagePosted(m.messageId(), s) : List.of();
		case MailEvents.DocumentAdded d -> s.notified("document_added") ? documentAdded(d.documentId(), d.authorId(), s) : List.of();
		// files of a document (document_added) or of a project / version (file_added)
		case MailEvents.AttachmentsAdded a -> attachmentsAdded(a.attachmentIds(), s);
		// the account mails are always sent (not in notified_events)
		case LostPassword l -> toOne("lost_password", l.userId(), l.recipient(), s, (lang, u) -> body.lostPassword(lang, s,
				s.baseUrl() + "/account/lost_password?token=" + l.token(), u.login()));
		case Register g -> toOne("register", g.userId(), null, s, (lang, u) -> body.register(lang, s, s.baseUrl() + "/account/activate?token="
				+ g.token()));
		case AccountActivated a -> toOne("account_activated", a.userId(), null, s, (lang, u) -> body.accountActivated(lang, s,
				s.baseUrl() + "/login", u.login()));
		case ActivationRequest a -> activationRequest(a.newUserId(), s);
		case PasswordUpdated p -> passwordUpdated(p, s);
		case MailEvents.Twofa t -> twofa(t, s);
		case MailEvents.SettingsUpdated u -> settingsUpdated(u, s);
		};
	}

	// ---- issues ---------------------------------------------------------------------------------

	record IssueRow(long id, long projectId, String projectName, String projectIdentifier, String trackerName, String statusName,
			String subject, String description, long authorId, Long assignedToId, Long priorityId, String priorityName, Instant createdOn) {

		IssueInfo info() {
			return new IssueInfo(id, projectId, authorId, assignedToId, priorityId);
		}
	}

	private Optional<IssueRow> issue(long id) {
		return db.queryOne(PreparedSql.of("select i.id, i.project_id, p.name p_name, p.identifier, t.name t_name, s.name s_name, i.subject,"
				+ " i.description, i.author_id, i.assigned_to_id, i.priority_id, e.name e_name, i.created_on from issues i"
				+ " join projects p on p.id = i.project_id join trackers t on t.id = i.tracker_id join issue_statuses s on s.id = i.status_id"
				+ " left join enumerations e on e.id = i.priority_id where i.id = ?", id),
				r -> new IssueRow(r.getLong("id"), r.getLong("project_id"), r.getString("p_name"), r.getString("identifier"),
						r.getString("t_name"), r.getString("s_name"), r.getString("subject"), r.getString("description"),
						r.getLong("author_id"), r.getNullableLong("assigned_to_id"), r.getNullableLong("priority_id"), r.getString("e_name"),
						r.getInstant("created_on")));
	}

	/** {@code Mailer.deliver_issue_add} */
	List<MailMessage> issueAdd(long issueId, MailSettings s) {
		Optional<IssueRow> found = issue(issueId);
		if (found.isEmpty()) {
			return List.of();
		}
		IssueRow i = found.get();
		Recipients r = new Recipients(db);
		Predicate<Person> visible = p -> r.issueVisible(i.id(), p.id());
		Map<Long, Person> users = new LinkedHashMap<>();
		r.issueNotifiedUsers(i.info(), null).forEach(p -> users.putIfAbsent(p.id(), p));
		r.notifiedWatchers("Issue", i.id(), visible).forEach(p -> users.putIfAbsent(p.id(), p));
		r.mentioned(Mentions.added(null, i.description(), s.textFormatting()), i.authorId(), visible).forEach(p -> users.putIfAbsent(p.id(), p));

		String subject = "[" + i.projectName() + " - " + i.trackerName() + " #" + i.id() + "]"
				+ (s.statusInSubject() ? " (" + i.statusName() + ")" : "") + " " + i.subject();
		Optional<Person> author = r.principal(i.authorId());
		List<MailMessage> out = new ArrayList<>();
		for (Person u : users.values()) {
			String token = token("issue", i.id(), i.createdOn(), u.id(), s);
			compose("issue_add", u, author, i.projectIdentifier(), issueHeaders(i, r), token, List.of(token), subject, s, r, null,
					lang -> body.issueAdd(i.id(), u, author.map(Person::name).orElse(""), lang, s, r)).ifPresent(out::add);
		}
		return out;
	}

	private Map<String, String> issueHeaders(IssueRow i, Recipients r) {
		Map<String, String> h = new LinkedHashMap<>();
		h.put("X-Redmine-Project", i.projectIdentifier());
		h.put("X-Redmine-Issue-Tracker", i.trackerName());
		h.put("X-Redmine-Issue-Id", String.valueOf(i.id()));
		h.put("X-Redmine-Issue-Author", r.principal(i.authorId()).map(Person::login).orElse(""));
		r.principal(i.assignedToId()).ifPresent(a -> h.put("X-Redmine-Issue-Assignee", a.user() ? a.login() : "Group (" + groupName(a) + ")"));
		if (i.priorityName() != null) {
			h.put("X-Redmine-Issue-Priority", i.priorityName());
		}
		return h;
	}

	/** A group's name is its {@code lastname}. */
	private static String groupName(Person g) {
		return g.lastname() == null ? "" : g.lastname();
	}

	record JournalRow(long id, long issueId, Long userId, String notes, boolean privateNotes, Instant createdOn) {

		boolean hasNotes() {
			return notes != null && !notes.isBlank();
		}
	}

	record DetailRow(String property, String propKey, String oldValue, String value) {
	}

	/** {@code Journal#send_notification} and {@code Mailer.deliver_issue_edit} */
	List<MailMessage> issueEdit(long journalId, MailSettings s) {
		Optional<JournalRow> found = db.queryOne(PreparedSql.of("select id, journalized_id, user_id, notes, private_notes, created_on"
				+ " from journals where id = ? and journalized_type = 'Issue'", journalId), r -> new JournalRow(r.getLong("id"),
						r.getLong("journalized_id"), r.getNullableLong("user_id"), r.getString("notes"), r.getBoolean("private_notes"),
						r.getInstant("created_on")));
		if (found.isEmpty()) {
			return List.of();
		}
		JournalRow j = found.get();
		List<DetailRow> details = db.queryList(PreparedSql.of("select property, prop_key, old_value, `value` from journal_details"
				+ " where journal_id = ? order by id", journalId), r -> new DetailRow(r.getString("property"), r.getString("prop_key"),
						r.getString("old_value"), r.getString("value")));
		if (!notified(j, details, s)) {
			return List.of();
		}
		Optional<IssueRow> issueFound = issue(j.issueId());
		if (issueFound.isEmpty()) {
			return List.of();
		}
		IssueRow i = issueFound.get();
		Recipients r = new Recipients(db);
		Predicate<Person> visible = p -> r.issueVisible(i.id(), p.id());
		Predicate<Person> privateOk = p -> !j.privateNotes() || r.allowedTo(p.id(), "view_private_notes", i.projectId());
		long actor = j.userId() == null ? 0 : j.userId();
		Long previousAssignee = detail(details, "assigned_to_id").map(d -> d.oldValue() == null || d.oldValue().isBlank() ? null
				: toLong(d.oldValue())).orElse(null);

		Map<Long, Person> users = new LinkedHashMap<>();
		r.issueNotifiedUsers(i.info(), previousAssignee).stream().filter(privateOk).forEach(p -> users.putIfAbsent(p.id(), p));
		r.notifiedWatchers("Issue", i.id(), visible).stream().filter(privateOk).forEach(p -> users.putIfAbsent(p.id(), p));
		r.mentioned(Mentions.added(null, j.notes(), s.textFormatting()), actor, visible).stream().filter(privateOk)
				.forEach(p -> users.putIfAbsent(p.id(), p));
		detail(details, "description").filter(d -> "attr".equals(d.property())).ifPresent(d -> r
				.mentioned(Mentions.added(d.oldValue(), d.value(), s.textFormatting()), actor, visible).forEach(p -> users.putIfAbsent(p.id(), p)));

		MasterRepository masters = new MasterRepository(db);
		String subject = "[" + i.projectName() + " - " + i.trackerName() + " #" + i.id() + "] "
				+ (newValue(details, "status_id").isPresent() && s.statusInSubject() ? "(" + i.statusName() + ") " : "") + i.subject();
		Optional<Person> author = r.principal(j.userId());
		List<MailMessage> out = new ArrayList<>();
		for (Person u : users.values()) {
			// users.select! {|user| journal.notes? || journal.visible_details(user).any?}
			if (!j.hasNotes() && details.stream().noneMatch(d -> detailVisible(d, i, u, r, masters))) {
				continue;
			}
			compose("issue_edit", u, author, i.projectIdentifier(), issueHeaders(i, r), token("journal", j.id(), j.createdOn(), u.id(), s),
					List.of(token("issue", i.id(), i.createdOn(), u.id(), s)), subject, s, r, null,
					lang -> body.issueEdit(i.id(), j.id(), j.privateNotes(), j.notes(), u, author.map(Person::name).orElse(""), lang, s, r))
					.ifPresent(out::add);
		}
		return out;
	}

	private static boolean notified(JournalRow j, List<DetailRow> details, MailSettings s) {
		return s.notified("issue_updated") || (s.notified("issue_note_added") && j.hasNotes())
				|| (s.notified("issue_status_updated") && newValue(details, "status_id").isPresent())
				|| (s.notified("issue_assigned_to_updated") && detail(details, "assigned_to_id").isPresent())
				|| (s.notified("issue_priority_updated") && newValue(details, "priority_id").isPresent())
				|| (s.notified("issue_fixed_version_updated") && detail(details, "fixed_version_id").isPresent())
				|| (s.notified("issue_attachment_added") && details.stream().anyMatch(d -> "attachment".equals(d.property()) && d.value() != null));
	}

	/** {@code detail_for_attribute}: the first detail with the key (any property). */
	private static Optional<DetailRow> detail(List<DetailRow> details, String propKey) {
		return details.stream().filter(d -> propKey.equals(d.propKey())).findFirst();
	}

	/** {@code new_value_for(...).present?} */
	private static Optional<String> newValue(List<DetailRow> details, String propKey) {
		return detail(details, propKey).map(DetailRow::value).filter(v -> !v.isBlank());
	}

	/** {@code Journal#visible_details(user)} for one detail. */
	private boolean detailVisible(DetailRow d, IssueRow i, Person u, Recipients r, MasterRepository masters) {
		if ("cf".equals(d.property())) {
			long cfId = toLong(d.propKey());
			return masters.customFields("IssueCustomField").stream().filter(c -> c.id() == cfId).findFirst()
					.map(cf -> masters.visibleBy(cf, i.projectId(), r.access(u.id()))).orElse(false);
		}
		if ("relation".equals(d.property())) {
			String other = d.value() != null ? d.value() : d.oldValue();
			long otherId = toLong(other);
			return db.queryOne(PreparedSql.of("select id from issues where id = ?", otherId), x -> x.getLong(1)).isPresent()
					&& r.issueVisible(otherId, u.id());
		}
		return true;
	}

	// ---- wiki -----------------------------------------------------------------------------------

	record ContentRow(long id, long pageId, String title, long wikiId, long projectId, String projectName, String projectIdentifier,
			Long authorId, String text, String comments, int version, Instant updatedOn) {

		String prettyTitle() {
			return title.replace('_', ' ');
		}
	}

	/** {@code Mailer.deliver_wiki_content_added} / {@code deliver_wiki_content_updated} */
	List<MailMessage> wikiContent(long contentId, String oldText, boolean updated, MailSettings s) {
		Optional<ContentRow> found = db.queryOne(PreparedSql.of("select c.id, c.page_id, p.title, w.id wiki_id, pr.id project_id,"
				+ " pr.name, pr.identifier, c.author_id, c.text, c.comments, c.version, c.updated_on from wiki_contents c"
				+ " join wiki_pages p on p.id = c.page_id join wikis w on w.id = p.wiki_id join projects pr on pr.id = w.project_id"
				+ " where c.id = ?", contentId), r -> new ContentRow(r.getLong("id"), r.getLong("page_id"), r.getString("title"),
						r.getLong("wiki_id"), r.getLong("project_id"), r.getString("name"), r.getString("identifier"),
						r.getNullableLong("author_id"), r.getString("text"), r.getString("comments"), r.getInt("version"),
						r.getInstant("updated_on")));
		if (found.isEmpty()) {
			return List.of();
		}
		ContentRow c = found.get();
		Recipients r = new Recipients(db);
		Predicate<Person> visible = p -> r.allowedTo(p.id(), "view_wiki_pages", c.projectId());
		Map<Long, Person> users = new LinkedHashMap<>();
		r.projectNotified(c.projectId()).stream().filter(visible).forEach(p -> users.putIfAbsent(p.id(), p));
		if (updated) {
			r.notifiedWatchers("WikiPage", c.pageId(), visible).forEach(p -> users.putIfAbsent(p.id(), p));
		}
		r.notifiedWatchers("Wiki", c.wikiId(), visible).forEach(p -> users.putIfAbsent(p.id(), p));
		r.mentioned(Mentions.added(oldText, c.text(), s.textFormatting()), c.authorId() == null ? 0 : c.authorId(), visible)
				.forEach(p -> users.putIfAbsent(p.id(), p));

		Optional<Person> author = r.principal(c.authorId());
		String event = updated ? "wiki_content_updated" : "wiki_content_added";
		Map<String, String> h = new LinkedHashMap<>();
		h.put("X-Redmine-Project", c.projectIdentifier());
		h.put("X-Redmine-Wiki-Page-Id", String.valueOf(c.pageId()));
		List<MailMessage> out = new ArrayList<>();
		for (Person u : users.values()) {
			compose(event, u, author, c.projectIdentifier(), h, token("wiki_content", c.id(), c.updatedOn(), u.id(), s), List.of(),
					null, s, r, null, lang -> body.wikiContent(c, updated, u, author.map(Person::name).orElse(""), lang, s))
					.ifPresent(out::add);
		}
		return out;
	}

	// ---- news (T-601) ---------------------------------------------------------------------------

	record NewsRow(long id, long projectId, String projectName, String projectIdentifier, boolean projectPublic, String title,
			String description, Long authorId, Instant createdOn) {
	}

	private Optional<NewsRow> newsRow(long id) {
		return db.queryOne(PreparedSql.of("select n.id, n.project_id, p.name, p.identifier, p.is_public, n.title, n.description, n.author_id,"
				+ " n.created_on from news n join projects p on p.id = n.project_id where n.id = ?", id),
				r -> new NewsRow(r.getLong(1), r.getLong(2), r.getString(3), r.getString(4), r.getBoolean(5), r.getString(6), r.getString(7),
						r.getNullableLong("author_id"), r.getInstant("created_on")));
	}

	/** {@code News#notified_users}: the project's active users notified of something (not blank, not none) who see news. */
	private List<Person> newsNotified(NewsRow n, Recipients r) {
		return r.projectUsers(n.projectId()).stream().filter(p -> p.mailNotification() != null && !p.mailNotification().isBlank()
				&& !"none".equals(p.mailNotification())).filter(p -> r.allowedTo(p.id(), "view_news", n.projectId())).toList();
	}

	/** {@code Mailer.deliver_news_added}: notified users and the watchers of the news module (members only in a private project). */
	List<MailMessage> newsAdded(long newsId, MailSettings s) {
		Optional<NewsRow> found = newsRow(newsId);
		if (found.isEmpty()) {
			return List.of();
		}
		NewsRow n = found.get();
		Recipients r = new Recipients(db);
		Map<Long, Person> users = new LinkedHashMap<>();
		newsNotified(n, r).forEach(p -> users.putIfAbsent(p.id(), p));
		Optional<Long> module = db.queryOne(PreparedSql.of("select id from enabled_modules where project_id = ? and name = 'news' order by id",
				n.projectId()), x -> x.getLong(1));
		if (module.isPresent()) {
			java.util.Set<Long> members = new java.util.HashSet<>(r.projectUsers(n.projectId()).stream().map(Person::id).toList());
			r.notifiedWatchers("EnabledModule", module.get(), p -> n.projectPublic() || members.contains(p.id()))
					.forEach(p -> users.putIfAbsent(p.id(), p));
		}
		Optional<Person> author = r.principal(n.authorId());
		Map<String, String> h = new LinkedHashMap<>();
		h.put("X-Redmine-Project", n.projectIdentifier());
		List<MailMessage> out = new ArrayList<>();
		for (Person u : users.values()) {
			String id = token("news", n.id(), n.createdOn(), u.id(), s);
			compose("news_added", u, author, n.projectIdentifier(), h, id, List.of(id), null, s, r, null,
					lang -> body.newsAdded(n, u, r, author.map(Person::name).orElse(""), lang, s)).ifPresent(out::add);
		}
		return out;
	}

	/** {@code Mailer.deliver_news_comment_added}: notified users and the news' watchers. */
	List<MailMessage> newsCommentAdded(long commentId, MailSettings s) {
		record C(long id, long newsId, Long authorId, String content, Instant createdOn) {
		}
		Optional<C> found = db.queryOne(PreparedSql.of("select id, commented_id, author_id, content, created_on from comments where id = ?"
				+ " and commented_type = 'News'", commentId), x -> new C(x.getLong(1), x.getLong(2), x.getNullableLong("author_id"),
						x.getString(4), x.getInstant("created_on")));
		Optional<NewsRow> news = found.flatMap(c -> newsRow(c.newsId()));
		if (news.isEmpty()) {
			return List.of();
		}
		C c = found.get();
		NewsRow n = news.get();
		Recipients r = new Recipients(db);
		Map<Long, Person> users = new LinkedHashMap<>();
		newsNotified(n, r).forEach(p -> users.putIfAbsent(p.id(), p));
		r.notifiedWatchers("News", n.id(), p -> r.allowedTo(p.id(), "view_news", n.projectId())).forEach(p -> users.putIfAbsent(p.id(), p));
		Optional<Person> author = r.principal(c.authorId());
		Map<String, String> h = new LinkedHashMap<>();
		h.put("X-Redmine-Project", n.projectIdentifier());
		List<MailMessage> out = new ArrayList<>();
		for (Person u : users.values()) {
			compose("news_comment_added", u, author, n.projectIdentifier(), h, token("comment", c.id(), c.createdOn(), u.id(), s),
					List.of(token("news", n.id(), n.createdOn(), u.id(), s)), null, s, r, null,
					lang -> body.newsComment(n, c.content(), u, r, author.map(Person::name).orElse(""), lang, s)).ifPresent(out::add);
		}
		return out;
	}

	// ---- forum messages (T-602) ------------------------------------------------------------------

	record MessageRow(long id, long boardId, Long parentId, String subject, String content, Long authorId, Instant createdOn,
			Instant rootCreatedOn, String boardName, long projectId, String projectName, String projectIdentifier) {

		long rootId() {
			return parentId == null ? id : parentId;
		}
	}

	/**
	 * {@code Mailer.deliver_message_posted}: the project's notified users ({@code Project#notified_users})
	 * who see the forum, the topic's watchers and the board's watchers.
	 */
	List<MailMessage> messagePosted(long messageId, MailSettings s) {
		Optional<MessageRow> found = db.queryOne(PreparedSql.of("select m.id, m.board_id, m.parent_id, m.subject, m.content, m.author_id,"
				+ " m.created_on, coalesce(t.created_on, m.created_on) root_created_on, b.name, p.id project_id, p.name project_name, p.identifier"
				+ " from messages m join boards b on b.id = m.board_id join projects p on p.id = b.project_id"
				+ " left join messages t on t.id = m.parent_id where m.id = ?", messageId),
				x -> new MessageRow(x.getLong("id"), x.getLong("board_id"), x.getNullableLong("parent_id"), x.getString("subject"),
						x.getString("content"), x.getNullableLong("author_id"), x.getInstant("created_on"), x.getInstant("root_created_on"),
						x.getString("name"), x.getLong("project_id"), x.getString("project_name"), x.getString("identifier")));
		if (found.isEmpty()) {
			return List.of();
		}
		MessageRow m = found.get();
		Recipients r = new Recipients(db);
		Predicate<Person> visible = p -> r.allowedTo(p.id(), "view_messages", m.projectId());
		Map<Long, Person> users = new LinkedHashMap<>();
		r.projectNotified(m.projectId()).stream().filter(visible).forEach(p -> users.putIfAbsent(p.id(), p));
		r.notifiedWatchers("Message", m.rootId(), visible).forEach(p -> users.putIfAbsent(p.id(), p));
		r.notifiedWatchers("Board", m.boardId(), visible).forEach(p -> users.putIfAbsent(p.id(), p));
		Optional<Person> author = r.principal(m.authorId());
		Map<String, String> h = new LinkedHashMap<>();
		h.put("X-Redmine-Project", m.projectIdentifier());
		h.put("X-Redmine-Topic-Id", String.valueOf(m.rootId()));
		List<MailMessage> out = new ArrayList<>();
		for (Person u : users.values()) {
			compose("message_posted", u, author, m.projectIdentifier(), h, token("message", m.id(), m.createdOn(), u.id(), s),
					List.of(token("message", m.rootId(), m.rootCreatedOn(), u.id(), s)), null, s, r, null,
					lang -> body.messagePosted(m, u, r, author.map(Person::name).orElse(""), lang, s)).ifPresent(out::add);
		}
		return out;
	}

	// ---- documents (T-603) ----------------------------------------------------------------------

	record DocumentRow(long id, String title, String description, String categoryName, long projectId, String projectName,
			String projectIdentifier) {
	}

	private Optional<DocumentRow> documentRow(long documentId) {
		return db.queryOne(PreparedSql.of("select d.id, d.title, d.description, e.name, p.id, p.name, p.identifier from documents d"
				+ " join projects p on p.id = d.project_id left join enumerations e on e.id = d.category_id where d.id = ?", documentId),
				x -> new DocumentRow(x.getLong(1), x.getString(2), x.getString(3), x.getString(4), x.getLong(5), x.getString(6), x.getString(7)));
	}

	/** {@code Document#notified_users}: the project's notified users who see documents. */
	private List<Person> documentNotified(DocumentRow d, Recipients r) {
		return r.projectNotified(d.projectId()).stream().filter(p -> r.allowedTo(p.id(), "view_documents", d.projectId())).toList();
	}

	/** {@code Mailer.deliver_document_added}: the document's notified users; the author is the user who added it. */
	List<MailMessage> documentAdded(long documentId, long authorId, MailSettings s) {
		Optional<DocumentRow> found = documentRow(documentId);
		if (found.isEmpty()) {
			return List.of();
		}
		DocumentRow d = found.get();
		Recipients r = new Recipients(db);
		Optional<Person> author = r.principal(authorId);
		Map<String, String> h = new LinkedHashMap<>();
		h.put("X-Redmine-Project", d.projectIdentifier());
		List<MailMessage> out = new ArrayList<>();
		for (Person u : documentNotified(d, r)) {
			compose("document_added", u, author, d.projectIdentifier(), h, null, List.of(), null, s, r, null,
					lang -> body.documentAdded(d, u, r, lang, s)).ifPresent(out::add);
		}
		return out;
	}

	/**
	 * {@code Mailer.deliver_attachments_added}: files added to a document (its notified users; sent
	 * when {@code document_added} is notified, T-603) or to a project or a version (the project's
	 * notified users who see files; {@code file_added}, T-604). The author is the first file's.
	 */
	List<MailMessage> attachmentsAdded(List<Long> attachmentIds, MailSettings s) {
		if (attachmentIds.isEmpty()) {
			return List.of();
		}
		record A(long id, String filename, String containerType, Long containerId, Long authorId) {
		}
		List<A> files = new ArrayList<>();
		for (long id : attachmentIds) {
			db.queryOne(PreparedSql.of("select id, filename, container_type, container_id, author_id from attachments where id = ?", id),
					x -> new A(x.getLong(1), x.getString(2), x.getString(3), x.getNullableLong("container_id"), x.getNullableLong("author_id")))
					.ifPresent(files::add);
		}
		if (files.isEmpty() || files.get(0).containerId() == null) {
			return List.of();
		}
		A first = files.get(0);
		Recipients r = new Recipients(db);
		String projectName;
		String projectIdentifier;
		List<Person> users;
		java.util.function.Function<String, String> addedTo;
		String url;
		switch (first.containerType()) {
			case "Document" -> {
				if (!s.notified("document_added")) {
					return List.of();
				}
				Optional<DocumentRow> found = documentRow(first.containerId());
				if (found.isEmpty()) {
					return List.of();
				}
				DocumentRow d = found.get();
				projectName = d.projectName();
				projectIdentifier = d.projectIdentifier();
				users = documentNotified(d, r);
				addedTo = lang -> texts.get(lang, "mail.document") + ": " + d.title();
				url = s.baseUrl() + "/documents/" + d.id();
			}
			case "Project", "Version" -> {
				if (!s.notified("file_added")) {
					return List.of();
				}
				record P(long id, String name, String identifier, String versionName) {
				}
				Optional<P> found = "Project".equals(first.containerType())
						? db.queryOne(PreparedSql.of("select id, name, identifier from projects where id = ?", first.containerId()),
								x -> new P(x.getLong(1), x.getString(2), x.getString(3), null))
						: db.queryOne(PreparedSql.of("select p.id, p.name, p.identifier, v.name from versions v join projects p on p.id = v.project_id"
								+ " where v.id = ?", first.containerId()), x -> new P(x.getLong(1), x.getString(2), x.getString(3), x.getString(4)));
				if (found.isEmpty()) {
					return List.of();
				}
				P p = found.get();
				projectName = p.name();
				projectIdentifier = p.identifier();
				users = r.projectNotified(p.id()).stream().filter(x -> r.allowedTo(x.id(), "view_files", p.id())).toList();
				addedTo = lang -> p.versionName() == null ? texts.get(lang, "mail.project") + ": " + p.name()
						: texts.get(lang, "mail.version") + ": " + p.versionName();
				url = s.baseUrl() + "/projects/" + p.identifier() + "/files";
			}
			default -> {
				return List.of();
			}
		}
		Optional<Person> author = r.principal(first.authorId());
		List<String> names = files.stream().map(A::filename).toList();
		Map<String, String> h = new LinkedHashMap<>();
		h.put("X-Redmine-Project", projectIdentifier);
		List<MailMessage> out = new ArrayList<>();
		for (Person u : users) {
			compose("attachments_added", u, author, projectIdentifier, h, null, List.of(), null, s, r, null,
					lang -> body.attachmentsAdded(projectName, addedTo.apply(lang), url, names, lang, s)).ifPresent(out::add);
		}
		return out;
	}

	// ---- test mail ------------------------------------------------------------------------------

	/** {@code Mailer.test_email}: to the administrator's addresses, or none without an address. */
	public Optional<MailMessage> testEmail(UserAccount user) {
		MailSettings s = MailSettings.load(settings);
		Recipients r = new Recipients(db);
		Optional<Person> u = r.principal(user.id());
		if (u.isEmpty()) {
			return Optional.empty();
		}
		return compose("test_email", u.get(), Optional.empty(), null, Map.of(), null, List.of(), "tamacat-tickets test", s, r, null,
				lang -> body.testEmail(lang, s));
	}

	// ---- accounts (T-304) -----------------------------------------------------------------------

	/** {@code mail :to => user.mail} (or the given address): one mail, no author. */
	private List<MailMessage> toOne(String event, long userId, String address, MailSettings s,
			java.util.function.BiFunction<String, Person, MailBody.Parts> parts) {
		Recipients r = new Recipients(db);
		Optional<Person> u = r.principal(userId);
		if (u.isEmpty()) {
			return List.of();
		}
		String to = address != null && !address.isBlank() ? address : r.mail(userId).orElse(null);
		if (to == null) {
			return List.of();
		}
		return compose(event, u.get(), Optional.empty(), null, Map.of(), null, List.of(), null, s, r, List.of(to),
				lang -> parts.apply(lang, u.get())).stream().toList();
	}

	/** {@code deliver_account_activation_request}: one mail to each active administrator. */
	private List<MailMessage> activationRequest(long newUserId, MailSettings s) {
		Recipients r = new Recipients(db);
		Optional<Person> nu = r.principal(newUserId);
		if (nu.isEmpty()) {
			return List.of();
		}
		String url = s.baseUrl() + "/users?sort_key=created_on&sort_order=desc&status=2"; // url_for: the parameters sorted
		List<MailMessage> out = new ArrayList<>();
		for (long admin : db.queryList(PreparedSql.of("select id from users where type = 'User' and status = 1 and admin = ? order by id", true),
				x -> x.getLong(1))) {
			r.principal(admin).flatMap(a -> compose("account_activation_request", a, Optional.empty(), null, Map.of(), null, List.of(), null, s,
					r, null, lang -> body.activationRequest(lang, s, url, nu.get(), r.mail(newUserId).orElse(null)))).ifPresent(out::add);
		}
		return out;
	}

	/** {@code deliver_password_updated}: a security notification, not to the default administrator. */
	private List<MailMessage> passwordUpdated(PasswordUpdated e, MailSettings s) {
		Recipients r = new Recipients(db);
		Optional<Person> u = r.principal(e.userId());
		if (u.isEmpty()) {
			return List.of();
		}
		boolean admin = db.queryOne(PreparedSql.of("select admin from users where id = ?", e.userId()), x -> x.getBoolean(1)).orElse(false);
		if (admin && "admin".equals(u.get().login()) && "admin@dummy.invalid".equals(r.mail(e.userId()).orElse(null))) {
			return List.of();
		}
		String url = s.baseUrl() + "/my/password";
		Map<String, String> h = new LinkedHashMap<>();
		r.principal(e.senderId()).ifPresent(x -> h.put("X-Redmine-Sender", x.login()));
		h.put("X-Redmine-Url", url);
		return delivered(compose("security_notification", u.get(), Optional.empty(), null, h, null, List.of(), null, s, r, null,
				lang -> body.securityNotification(lang, s, "mail.passwordUpdated", url, e.remoteIp())), e.userId()).stream().toList();
	}

	/**
	 * {@code Mailer.deliver_security_notification} of {@code Redmine::Twofa::Base}: to the user
	 * (default and notification addresses), sent by {@code User.current} (anonymous when signing in).
	 */
	private List<MailMessage> twofa(MailEvents.Twofa e, MailSettings s) {
		Recipients r = new Recipients(db);
		Optional<Person> u = r.principal(e.userId());
		if (u.isEmpty()) {
			return List.of();
		}
		String url = s.baseUrl() + "/my/account";
		Map<String, String> h = new LinkedHashMap<>();
		h.put("X-Redmine-Sender", e.senderId() == null ? "" : r.principal(e.senderId()).map(Person::login).orElse(""));
		h.put("X-Redmine-Url", url);
		String key = switch (e.kind()) {
		case MailEvents.Twofa.PAIRED -> "mail.twofaPaired";
		case MailEvents.Twofa.UNPAIRED -> "mail.twofaUnpaired";
		case MailEvents.Twofa.BACKUP_CODES_GENERATED -> "mail.twofaBackupCodesGenerated";
		default -> "mail.twofaBackupCodeUsed";
		};
		return delivered(compose("security_notification", u.get(), Optional.empty(), null, h, null, List.of(), null, s, r, null,
				lang -> body.securityNotification(lang, s, key, url, e.remoteIp())), e.userId()).stream().toList();
	}

	/**
	 * A security notification renders the time in the recipient's time zone ({@code format_time}
	 * with the recipient as {@code User.current}): Redmine saves the recipient's default
	 * preferences then, when the user has none.
	 */
	private Optional<MailMessage> delivered(Optional<MailMessage> m, long recipientId) {
		if (m.isPresent()) {
			new org.tamacat.tickets.user.AccountService(db, settings, clock).ensurePreferences(recipientId);
		}
		return m;
	}

	/** {@code Mailer.deliver_settings_updated}: to each active administrator; no {@code X-Redmine-Url}. */
	private List<MailMessage> settingsUpdated(MailEvents.SettingsUpdated e, MailSettings s) {
		Recipients r = new Recipients(db);
		String url = s.baseUrl() + "/settings";
		Map<String, String> h = new LinkedHashMap<>();
		h.put("X-Redmine-Sender", e.senderId() == null ? "" : r.principal(e.senderId()).map(Person::login).orElse(""));
		List<MailMessage> out = new ArrayList<>();
		for (long id : db.queryList(PreparedSql.of("select id from users where type = 'User' and status = 1 and admin = ? order by id", true),
				x -> x.getLong(1))) {
			r.principal(id).flatMap(u -> delivered(compose("security_notification", u, Optional.empty(), null, h, null, List.of(), null, s, r,
					null, lang -> body.settingsUpdated(lang, s, e.names(), url, e.remoteIp())), id)).ifPresent(out::add);
		}
		return out;
	}

	// ---- the mail -------------------------------------------------------------------------------

	/** Redmine's {@code Mailer#mail}: From, the common header fields, {@code no_self_notified}, the tokens. */
	private Optional<MailMessage> compose(String event, Person user, Optional<Person> author, String projectIdentifier,
			Map<String, String> redmineHeaders, String messageId, List<String> references, String subject, MailSettings s, Recipients r,
			List<String> toOverride, java.util.function.Function<String, MailBody.Parts> parts) {
		List<String> to = new ArrayList<>(toOverride != null ? toOverride : r.addresses(user.id()));
		boolean authorLogged = author.isPresent() && author.get().user();
		if (authorLogged && r.pref(author.get().id(), "no_self_notified", defaultNoSelfNotified())) {
			to.removeAll(db.queryList(PreparedSql.of("select address from email_addresses where user_id = ?", author.get().id()),
					x -> x.getString(1)));
		}
		if (to.isEmpty()) {
			return Optional.empty(); // deliver_mail: no recipient, no mail
		}
		String lang = MailTexts.lang(user.language(), s.defaultLanguage());
		MailBody.Parts p = parts.apply(lang);
		String[] from = from(s, authorLogged ? author.get().name() : null);
		String fromAddr = from[1];
		Map<String, String> h = new LinkedHashMap<>(redmineHeaders);
		if (messageId != null) {
			h.put("Message-ID", "<" + messageId + ">");
		}
		if (!references.isEmpty()) {
			h.put("References", String.join(" ", references.stream().map(x -> "<" + x + ">").toList()));
		}
		h.put("X-Mailer", "tamacat-tickets");
		h.put("X-Redmine-Host", s.hostName());
		h.put("X-Redmine-Site", s.appTitle());
		h.put("X-Auto-Response-Suppress", "All");
		h.put("Auto-Submitted", "auto-generated");
		h.put("List-Id", projectIdentifier != null && !projectIdentifier.isEmpty()
				? "<" + projectIdentifier + "." + fromAddr.replace('@', '.') + ">" : "<" + fromAddr.replace('@', '.') + ">");
		if (authorLogged) {
			h.put("X-Redmine-Sender", author.get().login());
		}
		return Optional.of(new MailMessage(event, user.id(), to, from[0], subject != null ? subject : p.subject(), h, p.text(),
				s.plainTextMail() ? null : p.html()));
	}

	private boolean defaultNoSelfNotified() {
		String v = settings.raw("default_users_no_self_notified").orElse("1").strip();
		return v.equals("1") || v.equalsIgnoreCase("true");
	}

	/**
	 * The From field and its address: {@code mail_from} as it is when it has a display name or a
	 * comment, else with the author's name (or the application title) as the display name.
	 */
	static String[] from(MailSettings s, String authorName) {
		String mf = s.mailFrom() == null ? "" : s.mailFrom().strip();
		Matcher m = NAME_ADDR.matcher(mf);
		if (m.matches()) {
			return new String[] { mf, m.group(2).strip() };
		}
		Matcher c = ADDR_COMMENT.matcher(mf);
		if (c.matches()) {
			return new String[] { mf, c.group(1) };
		}
		String name = authorName != null ? authorName : s.appTitle();
		if (name == null || name.isBlank()) {
			return new String[] { mf, mf };
		}
		String phrase = ATOM_PHRASE.matcher(name).matches() ? name : "\"" + name.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
		return new String[] { phrase + " <" + mf + ">", mf };
	}

	/** Ruby's {@code to_i}: the leading integer, or 0. */
	static long toLong(String s) {
		Matcher m = INT.matcher(s == null ? "" : s);
		return m.find() ? Long.parseLong(m.group().strip().replace("+", "")) : 0;
	}

	/** {@code Mailer.token_for}: {@code redmine.<kind>-<id>.<time>.<user>@<host of mail_from>} */
	static String token(String kind, long id, Instant time, long userId, MailSettings s) {
		String host = (s.mailFrom() == null ? "" : s.mailFrom().strip()).replaceFirst("\\A.*@", "").replace(">", "");
		if (host.isEmpty()) {
			try {
				host = InetAddress.getLocalHost().getHostName() + ".redmine";
			} catch (UnknownHostException e) {
				host = "localhost.redmine";
			}
		}
		return "redmine." + kind + "-" + id + "." + TOKEN_TIME.format(time) + "." + userId + "@" + host;
	}
}
