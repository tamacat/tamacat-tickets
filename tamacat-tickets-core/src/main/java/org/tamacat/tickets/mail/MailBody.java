/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.mail;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.format.FormatContext;
import org.tamacat.tickets.format.TextFormatter;
import org.tamacat.tickets.issue.CustomFieldValues.Value;
import org.tamacat.tickets.issue.IssueDetailService;
import org.tamacat.tickets.issue.IssueDetailService.Detail;
import org.tamacat.tickets.issue.IssueDetailService.IssueDetail;
import org.tamacat.tickets.issue.IssueDetailService.JournalView;
import org.tamacat.tickets.issue.query.IssueQueryService.Row;
import org.tamacat.tickets.mail.Notifier.ContentRow;
import org.tamacat.tickets.mail.Recipients.Person;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * The bodies of the notification mails, as Redmine's mailer views ({@code issue_add},
 * {@code issue_edit}, {@code _issue}, {@code wiki_content_added}, {@code wiki_content_updated},
 * the {@code mailer} layout): a plain text part and an HTML part, with what the recipient may
 * see. The wording is tamacat-tickets' own (the message bundle).
 */
final class MailBody {

	/** The subject (when the body decides it), the text part and the HTML part. */
	record Parts(String subject, String text, String html) {
	}

	private static final String RULE = "----------------------------------------";

	private final Database db;
	private final SettingsRepository settings;
	private final MailTexts texts;

	MailBody(Database db, SettingsRepository settings, MailTexts texts) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.texts = Objects.requireNonNull(texts, "texts");
	}

	// ---- issues ---------------------------------------------------------------------------------

	private record Viewer(UserAccount account, AccessControl access) {
	}

	private Viewer viewer(Person u, Recipients r) {
		UserAccount ua = new UserRepository(db).findById(u.id()).orElseThrow();
		return new Viewer(ua, r.access(u.id()));
	}

	Parts issueAdd(long issueId, Person u, String authorName, String lang, MailSettings s, Recipients r) {
		Viewer v = viewer(u, r);
		IssueDetail d = new IssueDetailService(db, settings).detail(issueId, v.access(), v.account());
		String intro = texts.format(lang, "mail.issueAdded", Map.of("id", "#" + issueId, "author", authorName));
		String url = s.baseUrl() + "/issues/" + issueId;
		String text = intro + "\n\n" + RULE + "\n" + issueText(d, url, lang);
		String html = "<p>" + esc(intro) + "</p>\n<hr />\n" + issueHtml(d, url, lang, v, s);
		return new Parts(null, layoutText(text, s), layoutHtml(html, s));
	}

	Parts issueEdit(long issueId, long journalId, boolean privateNotes, String notes, Person u, String authorName, String lang,
			MailSettings s, Recipients r) {
		Viewer v = viewer(u, r);
		IssueDetail d = new IssueDetailService(db, settings).detail(issueId, v.access(), v.account());
		Optional<JournalView> j = d.journals().stream().filter(x -> x.id() == journalId).findFirst();
		List<String> details = new ArrayList<>();
		j.ifPresent(x -> x.details().forEach(det -> details.add(detailText(det, lang))));
		String intro = (privateNotes ? "(" + texts.get(lang, "issue.privateNotes") + ") " : "")
				+ texts.format(lang, "mail.issueUpdated", Map.of("id", "#" + issueId, "author", authorName));
		String url = s.baseUrl() + "/issues/" + issueId;
		StringBuilder text = new StringBuilder(intro).append("\n\n");
		details.forEach(x -> text.append(x).append('\n'));
		boolean hasNotes = notes != null && !notes.isBlank();
		if (hasNotes) {
			text.append('\n').append(notes).append("\n\n");
		}
		text.append(RULE).append('\n').append(issueText(d, url, lang));

		StringBuilder html = new StringBuilder("<p>").append(esc(intro)).append("</p>\n");
		if (!details.isEmpty()) {
			html.append("<ul class=\"journal details\">\n");
			details.forEach(x -> html.append("<li>").append(esc(x)).append("</li>\n"));
			html.append("</ul>\n");
		}
		if (hasNotes) {
			html.append("<div class=\"notes\">").append(format(notes, d, v, lang, s)).append("</div>\n");
		}
		html.append("<hr />\n").append(issueHtml(d, s.baseUrl() + "/issues/" + issueId + "#change-" + journalId, lang, v, s));
		return new Parts(null, layoutText(text.toString(), s), layoutHtml(html.toString(), s));
	}

	/** {@code details_to_strings(details, true)} for one detail. */
	private String detailText(Detail d, String lang) {
		String label = d.labelKey() != null ? texts.get(lang, d.labelKey()) : d.label();
		String oldV = valueText(d.oldValue(), lang);
		String newV = valueText(d.newValue(), lang);
		return switch (d.mode()) {
		case "changed" -> texts.format(lang, "journal.changed", Map.of("label", label, "old", oldV, "new", newV));
		case "set" -> texts.format(lang, "journal.setTo", Map.of("label", label, "value", newV));
		case "added" -> texts.format(lang, "journal.added", Map.of("label", label, "value", newV));
		case "deleted" -> texts.format(lang, "journal.deleted", Map.of("label", label, "old", oldV));
		default -> texts.format(lang, "journal.updated", Map.of("label", label));
		};
	}

	private String valueText(Value v, String lang) {
		if (v == null) {
			return "";
		}
		if ("bool".equals(v.type())) {
			return texts.get(lang, "0".equals(v.text()) ? "common.no" : "common.yes");
		}
		return v.text() == null ? "" : v.text();
	}

	/** {@code email_issue_attributes}: the standard fields with a value, then the visible custom fields. */
	private List<String[]> attributes(IssueDetail d, String lang) {
		Row i = d.issue();
		List<String[]> items = new ArrayList<>();
		add(items, d, "author", "field.author", i.authorName(), lang);
		add(items, d, "status", "field.status", i.statusName(), lang);
		add(items, d, "priority", "field.priority", i.priorityName(), lang);
		add(items, d, "assigned_to", "field.assignedTo", i.assignedToName(), lang);
		add(items, d, "category", "field.category", i.categoryName(), lang);
		add(items, d, "fixed_version", "field.fixedVersion", i.fixedVersionName(), lang);
		add(items, d, "start_date", "field.startDate", i.startDate() == null ? null : i.startDate().toString(), lang);
		add(items, d, "due_date", "field.dueDate", i.dueDate() == null ? null : i.dueDate().toString(), lang);
		add(items, d, "parent_issue", "field.parent", parent(i.parentId()), lang);
		d.customFields().forEach(cf -> {
			String value = String.join(", ", cf.values().stream().map(x -> valueText(x, lang)).toList());
			if (!value.isBlank()) {
				items.add(new String[] { cf.name(), value });
			}
		});
		return items;
	}

	private void add(List<String[]> items, IssueDetail d, String attribute, String labelKey, String value, String lang) {
		if (value == null || value.isBlank()) {
			return;
		}
		if (d.disabledCoreFields().contains(attribute) || d.disabledCoreFields().contains(attribute + "_id")) {
			return;
		}
		items.add(new String[] { texts.get(lang, labelKey), value });
	}

	/** The parent issue as {@code Issue#to_s}: "Tracker #id: subject". */
	private String parent(Long parentId) {
		if (parentId == null) {
			return null;
		}
		return db.queryOne(PreparedSql.of("select t.name, i.id, i.subject from issues i join trackers t on t.id = i.tracker_id where i.id = ?",
				parentId), r -> r.getString(1) + " #" + r.getLong(2) + ": " + r.getString(3)).orElse(null);
	}

	/** The {@code _issue.text} partial. */
	private String issueText(IssueDetail d, String url, String lang) {
		Row i = d.issue();
		StringBuilder t = new StringBuilder();
		t.append(i.trackerName()).append(" #").append(i.id()).append(": ").append(i.subject()).append('\n').append(url).append("\n\n");
		for (String[] a : attributes(d, lang)) {
			t.append("* ").append(a[0]).append(": ").append(a[1]).append('\n');
		}
		t.append(RULE).append('\n').append(d.description() == null ? "" : d.description()).append('\n');
		if (!d.attachments().isEmpty()) {
			t.append('\n').append(pad("---" + texts.get(lang, "mail.files"), 40)).append('\n');
			d.attachments().forEach(a -> t.append(a.filename()).append(" (").append(humanSize(a.filesize(), lang)).append(")\n"));
		}
		return t.toString();
	}

	/** The {@code _issue.html} partial. */
	private String issueHtml(IssueDetail d, String url, String lang, Viewer v, MailSettings s) {
		Row i = d.issue();
		StringBuilder h = new StringBuilder();
		h.append("<h1><a href=\"").append(esc(url)).append("\">").append(esc(i.trackerName() + " #" + i.id() + ": " + i.subject()))
				.append("</a></h1>\n<ul class=\"details\">\n");
		for (String[] a : attributes(d, lang)) {
			h.append("<li><strong>").append(esc(a[0])).append(": </strong>").append(esc(a[1])).append("</li>\n");
		}
		h.append("</ul>\n");
		if (d.description() != null && !d.description().isBlank()) {
			h.append("<div class=\"description\">").append(format(d.description(), d, v, lang, s)).append("</div>\n");
		}
		if (!d.attachments().isEmpty()) {
			h.append("<fieldset class=\"attachments\"><legend>").append(esc(texts.get(lang, "mail.files"))).append("</legend>\n");
			d.attachments().forEach(a -> h.append("<a href=\"").append(esc(s.baseUrl() + "/attachments/" + a.id())).append("\">")
					.append(esc(a.filename())).append("</a> (").append(esc(humanSize(a.filesize(), lang))).append(")<br />\n"));
			h.append("</fieldset>\n");
		}
		return h.toString();
	}

	/** A text as HTML for the recipient, with absolute links. */
	private String format(String text, IssueDetail d, Viewer v, String lang, MailSettings s) {
		List<FormatContext.AttachmentRef> refs = d.attachments().stream()
				.map(a -> new FormatContext.AttachmentRef(a.id(), a.filename(), a.description(), a.createdOn())).toList();
		String[] base = splitBase(s.baseUrl());
		FormatContext ctx = new FormatContext(v.access(), v.account(), d.issue().projectId(), refs, base[1], null, lang);
		return absolute(new TextFormatter(db, settings).toHtml(text, ctx), base[0]);
	}

	// ---- wiki -----------------------------------------------------------------------------------

	Parts wikiContent(ContentRow c, boolean updated, Person u, String authorName, String lang, MailSettings s) {
		String title = c.prettyTitle();
		String subject = "[" + c.projectName() + "] "
				+ texts.format(lang, updated ? "mail.wikiUpdatedSubject" : "mail.wikiAddedSubject", Map.of("title", title));
		String intro = texts.format(lang, updated ? "mail.wikiUpdated" : "mail.wikiAdded", Map.of("title", title, "author", authorName));
		String pageUrl = s.baseUrl() + "/projects/" + c.projectIdentifier() + "/wiki/" + URLEncoder.encode(c.title(), StandardCharsets.UTF_8)
				.replace("+", "%20");
		String diffUrl = pageUrl + "/diff?version=" + c.version();
		String comments = c.comments() == null ? "" : c.comments();
		StringBuilder text = new StringBuilder(intro).append('\n').append(comments).append("\n\n");
		StringBuilder html = new StringBuilder("<p>").append(esc(intro)).append("<br />\n<em>").append(esc(comments)).append("</em></p>\n");
		if (updated) {
			text.append(title).append(":\n").append(pageUrl).append('\n').append(texts.get(lang, "mail.viewDiff")).append(":\n").append(diffUrl)
					.append('\n');
			html.append("<p>").append(esc(title)).append(":<br />\n<a href=\"").append(esc(pageUrl)).append("\">").append(esc(pageUrl))
					.append("</a><br />\n").append(esc(texts.get(lang, "mail.viewDiff"))).append(":<br />\n<a href=\"").append(esc(diffUrl))
					.append("\">").append(esc(diffUrl)).append("</a></p>\n");
		} else {
			text.append(pageUrl).append('\n');
			html.append("<p><a href=\"").append(esc(pageUrl)).append("\">").append(esc(pageUrl)).append("</a></p>\n");
		}
		return new Parts(subject, layoutText(text.toString(), s), layoutHtml(html.toString(), s));
	}

	// ---- news (T-601) ---------------------------------------------------------------------------

	/** {@code news_added.text} / {@code .html}: the title and link, the author, the description, the attachments. */
	Parts newsAdded(Notifier.NewsRow n, Person u, Recipients r, String authorName, String lang, MailSettings s) {
		String subject = "[" + n.projectName() + "] " + texts.get(lang, "mail.news") + ": " + n.title();
		String url = s.baseUrl() + "/news/" + n.id();
		List<IssueDetailService.AttachmentView> files = db.queryList(PreparedSql.of("select id, filename, filesize, description, created_on"
				+ " from attachments where container_type = 'News' and container_id = ? order by created_on, id", n.id()),
				x -> new IssueDetailService.AttachmentView(x.getLong(1), x.getString(2), x.getLong(3), null, x.getString(4), null, null,
						x.getInstant("created_on")));
		String description = n.description() == null ? "" : n.description();
		StringBuilder t = new StringBuilder(n.title()).append('\n').append(url).append('\n').append(authorName).append("\n\n")
				.append(description).append("\n\n");
		StringBuilder h = new StringBuilder("<h1><a href=\"").append(esc(url)).append("\">").append(esc(n.title())).append("</a></h1>\n<em>")
				.append(esc(authorName)).append("</em>\n\n");
		Viewer v = viewer(u, r);
		List<FormatContext.AttachmentRef> refs = files.stream()
				.map(a -> new FormatContext.AttachmentRef(a.id(), a.filename(), a.description(), a.createdOn())).toList();
		String[] base = splitBase(s.baseUrl());
		h.append(absolute(new TextFormatter(db, settings).toHtml(description, new FormatContext(v.access(), v.account(), n.projectId(), refs,
				base[1], null, lang)), base[0])).append("\n\n");
		attachmentsSection(files, t, h, lang, s);
		return new Parts(subject, layoutText(t.toString(), s), layoutHtml(h.toString(), s));
	}

	/**
	 * {@code message_posted.text} / {@code .html} (T-602): the URL (a reply: the topic with {@code r}
	 * and the anchor), the author, the content and the attachments.
	 */
	Parts messagePosted(Notifier.MessageRow m, Person u, Recipients r, String authorName, String lang, MailSettings s) {
		String subject = "[" + m.projectName() + " - " + m.boardName() + " - msg" + m.rootId() + "] " + m.subject();
		String url = s.baseUrl() + "/boards/" + m.boardId() + "/topics/" + m.rootId()
				+ (m.parentId() == null ? "" : "?r=" + m.id() + "#message-" + m.id());
		List<IssueDetailService.AttachmentView> files = db.queryList(PreparedSql.of("select id, filename, filesize, description, created_on"
				+ " from attachments where container_type = 'Message' and container_id = ? order by created_on, id", m.id()),
				x -> new IssueDetailService.AttachmentView(x.getLong(1), x.getString(2), x.getLong(3), null, x.getString(4), null, null,
						x.getInstant("created_on")));
		String content = m.content() == null ? "" : m.content();
		StringBuilder t = new StringBuilder(url).append('\n').append(authorName).append("\n\n").append(content).append("\n\n");
		StringBuilder h = new StringBuilder("<h1>").append(esc(m.projectName())).append(" - ").append(esc(m.boardName())).append(": <a href=\"")
				.append(esc(url)).append("\">").append(esc(m.subject())).append("</a></h1>\n<em>").append(esc(authorName)).append("</em>\n\n");
		Viewer v = viewer(u, r);
		List<FormatContext.AttachmentRef> refs = files.stream()
				.map(a -> new FormatContext.AttachmentRef(a.id(), a.filename(), a.description(), a.createdOn())).toList();
		String[] base = splitBase(s.baseUrl());
		h.append(absolute(new TextFormatter(db, settings).toHtml(content, new FormatContext(v.access(), v.account(), m.projectId(), refs,
				base[1], null, lang)), base[0])).append("\n\n");
		attachmentsSection(files, t, h, lang, s);
		if (files.isEmpty()) {
			t.append('\n'); // message_posted.text.erb: the empty attachments block leaves a blank line
		}
		return new Parts(subject, layoutText(t.toString(), s), layoutHtml(h.toString(), s));
	}

	/** The attachments of a news or a message: "---Files---..." and the list, the fieldset in HTML. */
	private void attachmentsSection(List<IssueDetailService.AttachmentView> files, StringBuilder t, StringBuilder h, String lang, MailSettings s) {
		if (files.isEmpty()) {
			return;
		}
		t.append(pad("---" + texts.get(lang, "mail.files"), 40)).append('\n');
		files.forEach(a -> t.append(a.filename()).append(" (").append(humanSize(a.filesize(), lang)).append(")\n"));
		h.append("<fieldset class=\"attachments\"><legend>").append(esc(texts.get(lang, "mail.files"))).append("</legend>\n");
		files.forEach(a -> h.append("  <a href=\"").append(esc(s.baseUrl() + "/attachments/download/" + a.id() + "/"
				+ URLEncoder.encode(a.filename(), StandardCharsets.UTF_8).replace("+", "%20")))
				.append("\">").append(esc(a.filename())).append("</a> (").append(esc(humanSize(a.filesize(), lang))).append(")<br />\n"));
		h.append("</fieldset>\n");
	}

	/** {@code news_comment_added.text} / {@code .html}: the news, "X wrote:" and the comment. */
	Parts newsComment(Notifier.NewsRow n, String content, Person u, Recipients r, String authorName, String lang, MailSettings s) {
		Viewer v = viewer(u, r);
		String subject = "Re: [" + n.projectName() + "] " + texts.get(lang, "mail.news") + ": " + n.title();
		String url = s.baseUrl() + "/news/" + n.id();
		String wrote = texts.format(lang, "mail.userWrote", Map.of("value", authorName));
		String c = content == null ? "" : content;
		String text = n.title() + "\n" + url + "\n\n" + wrote + "\n\n" + c + "\n\n"; // a blank line before the signature, as Redmine
		String[] base = splitBase(s.baseUrl());
		String html = "<h1><a href=\"" + esc(url) + "\">" + esc(n.title()) + "</a></h1>\n\n<p>" + esc(wrote) + "</p>\n\n"
				+ absolute(new TextFormatter(db, settings).toHtml(c, new FormatContext(v.access(), v.account(), n.projectId(), List.of(), base[1], null, lang)),
						base[0]) + "\n\n";
		return new Parts(subject, layoutText(text, s), layoutHtml(html, s));
	}

	// ---- test -----------------------------------------------------------------------------------

	/** {@code document_added.text} / {@code .html} (T-603): the title and category, the URL, the description. */
	Parts documentAdded(Notifier.DocumentRow d, Person u, Recipients r, String lang, MailSettings s) {
		String subject = "[" + d.projectName() + "] " + texts.get(lang, "mail.documentNew") + ": " + d.title();
		String url = s.baseUrl() + "/documents/" + d.id();
		String category = d.categoryName() == null ? "" : d.categoryName();
		String description = d.description() == null ? "" : d.description();
		String t = d.title() + " (" + category + ")\n" + url + "\n\n" + description + "\n\n";
		Viewer v = viewer(u, r);
		String[] base = splitBase(s.baseUrl());
		String h = "<a href=\"" + esc(url) + "\">" + esc(d.title()) + "</a> (" + esc(category) + ")<br />\n<br />\n"
				+ absolute(new TextFormatter(db, settings).toHtml(description, new FormatContext(v.access(), v.account(), d.projectId(), List.of(),
						base[1], null, lang)), base[0]) + "\n\n";
		return new Parts(subject, layoutText(t, s), layoutHtml(h, s));
	}

	/** {@code attachments_added.text} / {@code .html} for a document's files (T-603). */
	Parts attachmentsAdded(Notifier.DocumentRow d, List<String> filenames, String lang, MailSettings s) {
		int more = filenames.size() - 1;
		String summary = more == 0 ? filenames.get(0)
				: texts.get(lang, more == 1 ? "mail.attachmentSummary.one" : "mail.attachmentSummary.other").replace("{filename}", filenames.get(0))
						.replace("{count}", String.valueOf(more));
		String subject = "[" + d.projectName() + "] " + texts.get(lang, "mail.attachmentNew") + ": " + summary;
		String url = s.baseUrl() + "/documents/" + d.id();
		String addedTo = texts.get(lang, "mail.document") + ": " + d.title();
		StringBuilder t = new StringBuilder(addedTo);
		filenames.forEach(f -> t.append("\n- ").append(f));
		t.append("\n\n").append(url).append("\n\n");
		StringBuilder h = new StringBuilder("<a href=\"").append(esc(url)).append("\">").append(esc(addedTo)).append("</a><br />\n\n<ul>");
		filenames.forEach(f -> h.append("\n<li>").append(esc(f)).append("</li>\n"));
		h.append("</ul>\n\n");
		return new Parts(subject, layoutText(t.toString(), s), layoutHtml(h.toString(), s));
	}

	Parts testEmail(String lang, MailSettings s) {
		String url = s.baseUrl() + "/";
		String msg = texts.get(lang, "mail.testBody");
		return new Parts(null, layoutText(msg + "\n" + url + "\n", s),
				layoutHtml("<p>" + esc(msg) + "<br />\n<a href=\"" + esc(url) + "\">" + esc(url) + "</a></p>\n", s));
	}

	// ---- accounts (T-304) -----------------------------------------------------------------------

	/** A message, a link and more lines: the account mails. */
	private Parts linkMail(String subject, String message, String url, List<String> lines, MailSettings s) {
		StringBuilder t = new StringBuilder(message).append('\n').append(url).append('\n');
		StringBuilder h = new StringBuilder("<p>").append(esc(message)).append("<br />\n<a href=\"").append(esc(url)).append("\">")
				.append(esc(url)).append("</a></p>\n");
		if (!lines.isEmpty()) {
			t.append('\n');
			h.append("<p>");
			for (int i = 0; i < lines.size(); i++) {
				t.append(lines.get(i)).append('\n');
				h.append(i == 0 ? "" : "<br />\n").append(esc(lines.get(i)));
			}
			h.append("</p>\n");
		}
		return new Parts(subject, layoutText(t.toString(), s), layoutHtml(h.toString(), s));
	}

	private Map<String, String> app(MailSettings s) {
		return Map.of("app", s.appTitle() == null ? "" : s.appTitle());
	}

	Parts lostPassword(String lang, MailSettings s, String url, String login) {
		return linkMail(texts.format(lang, "mail.lostPasswordSubject", app(s)), texts.get(lang, "mail.lostPassword"), url,
				List.of(texts.format(lang, "mail.login", Map.of("login", login))), s);
	}

	Parts register(String lang, MailSettings s, String url) {
		return linkMail(texts.format(lang, "mail.registerSubject", app(s)), texts.get(lang, "mail.register"), url, List.of(), s);
	}

	Parts activationRequest(String lang, MailSettings s, String url, Person user, String mail) {
		return linkMail(texts.format(lang, "mail.activationRequestSubject", app(s)), texts.format(lang, "mail.activationRequest",
				Map.of("user", user.name() + " (" + user.login() + (mail == null ? "" : ", " + mail) + ")")), url, List.of(), s);
	}

	Parts accountActivated(String lang, MailSettings s, String url, String login) {
		return linkMail(texts.format(lang, "mail.accountActivatedSubject", app(s)), texts.get(lang, "mail.accountActivated"), url,
				List.of(texts.format(lang, "mail.login", Map.of("login", login))), s);
	}

	/** {@code security_notification}: the message, the remote address, the page to check it. */
	Parts securityNotification(String lang, MailSettings s, String messageKey, String url, String remoteIp) {
		String subject = "[" + (s.appTitle() == null ? "" : s.appTitle()) + "] " + texts.get(lang, "mail.securitySubject");
		List<String> lines = new ArrayList<>();
		if (remoteIp != null && !remoteIp.isBlank()) {
			lines.add(texts.format(lang, "mail.remoteIp", Map.of("ip", remoteIp)));
		}
		lines.add(texts.get(lang, "mail.securityNotYou"));
		// {field}: the scheme of twofa_mail_body_security_notification_paired
		String message = texts.format(lang, messageKey, Map.of("field", texts.get(lang, "mail.twofaTotpName")));
		return linkMail(subject, message, url, lines, s);
	}

	/** {@code settings_updated}: the names of the changed settings, then the link. */
	Parts settingsUpdated(String lang, MailSettings s, List<String> names, String url, String remoteIp) {
		String subject = "[" + (s.appTitle() == null ? "" : s.appTitle()) + "] " + texts.get(lang, "mail.securitySubject");
		StringBuilder message = new StringBuilder(texts.get(lang, "mail.settingsUpdated"));
		for (String n : names) {
			message.append("\n  * ").append(texts.get(lang, "admin.setting." + n));
		}
		List<String> lines = new ArrayList<>();
		if (remoteIp != null && !remoteIp.isBlank()) {
			lines.add(texts.format(lang, "mail.remoteIp", Map.of("ip", remoteIp)));
		}
		lines.add(texts.get(lang, "mail.securityNotYou"));
		return linkMail(subject, message.toString(), url, lines, s);
	}

	// ---- layout ---------------------------------------------------------------------------------

	/** The {@code mailer.text} layout: the header, the body, "-- " and the footer. */
	private static String layoutText(String body, MailSettings s) {
		StringBuilder t = new StringBuilder();
		if (s.emailsHeader() != null && !s.emailsHeader().isBlank()) {
			t.append(s.emailsHeader()).append('\n');
		}
		t.append(body);
		if (s.emailsFooter() != null && !s.emailsFooter().isBlank()) {
			t.append("-- \n").append(s.emailsFooter()).append('\n');
		}
		return t.toString();
	}

	/** The {@code mailer.html} layout. */
	private static String layoutHtml(String body, MailSettings s) {
		StringBuilder h = new StringBuilder("<!DOCTYPE html>\n<html>\n<head>\n<meta charset=\"UTF-8\">\n<style>\n"
				+ "body { font-family: Verdana, sans-serif; font-size: 0.8em; color: #484848; }\n"
				+ "h1 { font-size: 1.2em; margin: 0; } a { color: #2a5685; }\n"
				+ "span.header, span.footer { font-size: 0.8em; font-style: italic; color: #959595; }\n"
				+ "hr { width: 100%; height: 1px; background: #ccc; border: 0; }\n"
				+ "pre { background: #fafafa; border: 1px solid #e2e2e2; padding: 6px; white-space: pre-wrap; }\n"
				+ "</style>\n</head>\n<body>\n");
		if (s.emailsHeader() != null && !s.emailsHeader().isBlank()) {
			h.append("<span class=\"header\">").append(esc(s.emailsHeader()).replace("\n", "<br />\n")).append("</span>\n");
		}
		h.append(body);
		if (s.emailsFooter() != null && !s.emailsFooter().isBlank()) {
			h.append("<hr />\n<span class=\"footer\">").append(esc(s.emailsFooter()).replace("\n", "<br />\n")).append("</span>\n");
		}
		return h.append("</body>\n</html>\n").toString();
	}

	// ---- helpers --------------------------------------------------------------------------------

	static String esc(String s) {
		if (s == null) {
			return "";
		}
		StringBuilder b = new StringBuilder(s.length());
		for (char c : s.toCharArray()) {
			switch (c) {
			case '<' -> b.append("&lt;");
			case '>' -> b.append("&gt;");
			case '&' -> b.append("&amp;");
			case '"' -> b.append("&quot;");
			case '\'' -> b.append("&#39;");
			default -> b.append(c);
			}
		}
		return b.toString();
	}

	/** Ruby's {@code ljust(n, '-')}. */
	private static String pad(String s, int n) {
		StringBuilder b = new StringBuilder(s);
		while (b.length() < n) {
			b.append('-');
		}
		return b.toString();
	}

	/** {@code number_to_human_size}: Bytes, KB, MB, GB with three significant digits. */
	static String humanSize(long bytes, String lang) {
		if (bytes < 1024) {
			return bytes + (bytes == 1 ? " Byte" : " Bytes");
		}
		String[] units = { "KB", "MB", "GB", "TB" };
		double v = bytes;
		int u = -1;
		while (v >= 1024 && u < units.length - 1) {
			v /= 1024;
			u++;
		}
		BigDecimal d = new BigDecimal(v).round(new java.math.MathContext(3, RoundingMode.HALF_UP)).stripTrailingZeros();
		return d.toPlainString() + " " + units[u];
	}

	/** {@code [origin, path]} of the base URL: {@code http://host:port} and {@code /prefix}. */
	private static String[] splitBase(String baseUrl) {
		int scheme = baseUrl.indexOf("://");
		int slash = baseUrl.indexOf('/', scheme < 0 ? 0 : scheme + 3);
		return slash < 0 ? new String[] { baseUrl, "" } : new String[] { baseUrl.substring(0, slash), baseUrl.substring(slash) };
	}

	/** Makes the site-relative links of rendered HTML absolute. */
	private static String absolute(String html, String origin) {
		return html.replace("href=\"/", "href=\"" + origin + "/").replace("src=\"/", "src=\"" + origin + "/");
	}
}
