/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.attachment;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.attachment.AttachmentKinds.View;
import org.tamacat.tickets.attachment.AttachmentService.Attachment;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;

/**
 * The preview page of an attachment (T-211, Redmine's {@code GET /attachments/{id}}): the view
 * {@code AttachmentsController#show} picks, the content of a text or diff file, the container
 * and the container's other attachments for the pagination.
 */
public final class AttachmentPreviewService {

	/** The issue or wiki page the attachment belongs to (link_to_attachment_container). */
	public record Container(String type, long id, long projectId, String projectIdentifier, String label, String wikiTitle) {
	}

	/** A preview: the text is the file's content for the text and diff views. */
	public record Preview(Attachment attachment, String authorName, View view, String text, Container container, List<Attachment> siblings,
			boolean thumbnailable) {
	}

	private final Database db;
	private final SettingsRepository settings;
	private final AttachmentService attachments;

	public AttachmentPreviewService(Database db, SettingsRepository settings, AttachmentService attachments) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.attachments = Objects.requireNonNull(attachments, "attachments");
	}

	/** 404 when missing or the file is gone (file_readable), 403 when not visible (read_authorize). */
	public Preview preview(long id, UserAccount user) {
		Attachment a = attachments.find(id).orElseThrow(() -> new NotFoundException("attachment " + id));
		AccessControl access = user == null ? AccessControl.anonymous(db) : AccessControl.forUser(db, user);
		if (a.diskFilename() == null || a.diskFilename().isEmpty() || !attachments.storage().exists(a.diskDirectory(), a.diskFilename())) {
			throw new NotFoundException("file of attachment " + id);
		}
		if (!attachments.visible(a, access, user)) {
			throw new ForbiddenException();
		}
		View view = AttachmentKinds.view(a.filename(), a.filesize(), settings.getInt("file_max_size_displayed", 512));
		String text = view == View.TEXT || view == View.DIFF ? read(a, view == View.TEXT) : null;
		Container container = container(a);
		List<Attachment> siblings = container == null ? List.of()
				: db.queryList(PreparedSql.of("select " + AttachmentService.COLUMNS + " from attachments where container_type = ?"
						+ " and container_id = ? order by created_on, id", a.containerType(), a.containerId()), AttachmentService::map);
		String author = db.queryOne(PreparedSql.of("select firstname, lastname, login from users where id = ?", a.authorId()), r -> {
			String n = ((r.getString("firstname") == null ? "" : r.getString("firstname")) + " "
					+ (r.getString("lastname") == null ? "" : r.getString("lastname"))).strip();
			return n.isEmpty() ? r.getString("login") : n;
		}).orElse(null);
		return new Preview(a, author, view, text, container, siblings, Thumbnails.thumbnailable(a.filename()));
	}

	private Container container(Attachment a) {
		if (a.containerId() == null) {
			return null;
		}
		if ("Issue".equals(a.containerType())) {
			return db.queryOne(PreparedSql.of("select i.id, i.project_id, p.identifier, t.name from issues i join projects p on p.id = i.project_id"
					+ " left join trackers t on t.id = i.tracker_id where i.id = ?", a.containerId()),
					r -> new Container("Issue", r.getLong(1), r.getLong(2), r.getString(3), (r.getString(4) == null ? "" : r.getString(4))
							+ " #" + r.getLong(1), null)).orElse(null);
		}
		if ("News".equals(a.containerType())) {
			return db.queryOne(PreparedSql.of("select n.id, n.project_id, p.identifier, n.title from news n join projects p on p.id = n.project_id"
					+ " where n.id = ?", a.containerId()), r -> new Container("News", r.getLong(1), r.getLong(2), r.getString(3), r.getString(4),
							null)).orElse(null);
		}
		if ("Project".equals(a.containerType()) || "Version".equals(a.containerType())) {
			// the files of the project (T-604)
			return db.queryOne(PreparedSql.of("Project".equals(a.containerType())
					? "select p.id, p.id, p.identifier, p.name from projects p where p.id = ?"
					: "select v.id, p.id, p.identifier, v.name from versions v join projects p on p.id = v.project_id where v.id = ?", a.containerId()),
					r -> new Container(a.containerType(), r.getLong(1), r.getLong(2), r.getString(3), r.getString(4),
							"/projects/" + r.getString(3) + "/files")).orElse(null);
		}
		if ("Document".equals(a.containerType())) {
			return db.queryOne(PreparedSql.of("select d.id, d.project_id, p.identifier, d.title from documents d join projects p on p.id = d.project_id"
					+ " where d.id = ?", a.containerId()), r -> new Container("Document", r.getLong(1), r.getLong(2), r.getString(3), r.getString(4),
							"/documents/" + r.getLong(1))).orElse(null);
		}
		if ("Message".equals(a.containerType())) {
			// the last field holds the message's path (its topic, and the reply's anchor)
			return db.queryOne(PreparedSql.of("select m.id, b.project_id, p.identifier, m.subject, m.board_id, m.parent_id from messages m"
					+ " join boards b on b.id = m.board_id join projects p on p.id = b.project_id where m.id = ?", a.containerId()), r -> {
						Long parent = r.getNullableLong("parent_id");
						String path = "/boards/" + r.getLong("board_id") + "/topics/" + (parent == null ? r.getLong("id")
								: parent + "?r=" + r.getLong("id") + "#message-" + r.getLong("id"));
						return new Container("Message", r.getLong(1), r.getLong(2), r.getString(3), r.getString(4), path);
					}).orElse(null);
		}
		if ("WikiPage".equals(a.containerType())) {
			return db.queryOne(PreparedSql.of("select wp.id, w.project_id, p.identifier, wp.title from wiki_pages wp join wikis w on w.id = wp.wiki_id"
					+ " join projects p on p.id = w.project_id where wp.id = ?", a.containerId()),
					r -> new Container("WikiPage", r.getLong(1), r.getLong(2), r.getString(3),
							org.tamacat.tickets.wiki.WikiService.prettyTitle(r.getString(4)), r.getString(4))).orElse(null);
		}
		return null;
	}

	private String read(Attachment a, boolean byEncodings) {
		byte[] b;
		try (InputStream in = attachments.storage().open(a.diskDirectory(), a.diskFilename())) {
			b = in.readAllBytes();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return byEncodings ? toUtf8BySetting(b, settings.raw("repositories_encodings").orElse("")) : replaceInvalidUtf8(b);
	}

	/**
	 * Redmine::CodesetUtil.to_utf8_by_setting: ASCII as it is, else the first of
	 * {@code repositories_encodings} that converts (even for valid UTF-8), else UTF-8 with "?"
	 * for invalid bytes.
	 */
	public static String toUtf8BySetting(byte[] b, String encodings) {
		boolean ascii = true;
		for (byte x : b) {
			if (!(x == 13 || x == 10 || x == 9 || (x >= 0x20 && x <= 0x7e))) {
				ascii = false;
				break;
			}
		}
		if (ascii) {
			return new String(b, StandardCharsets.US_ASCII);
		}
		for (String e : encodings.split(",")) {
			String name = e.strip();
			if (name.isEmpty()) {
				continue;
			}
			try {
				Charset cs = Charset.forName(name.equalsIgnoreCase("CP932") ? "windows-31j" : name);
				return cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
						.decode(ByteBuffer.wrap(b)).toString();
			} catch (CharacterCodingException | IllegalArgumentException ex) {
				// the next encoding
			}
		}
		return replaceInvalidUtf8(b);
	}

	/** Redmine::CodesetUtil.replace_invalid_utf8: invalid bytes become "?". */
	public static String replaceInvalidUtf8(byte[] b) {
		String utf8 = strictUtf8(b);
		if (utf8 != null) {
			return utf8;
		}
		try {
			return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
					.onUnmappableCharacter(CodingErrorAction.REPLACE).replaceWith("?").decode(ByteBuffer.wrap(Arrays.copyOf(b, b.length)))
					.toString();
		} catch (CharacterCodingException e) {
			throw new IllegalStateException(e);
		}
	}

	private static String strictUtf8(byte[] b) {
		try {
			return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString();
		} catch (CharacterCodingException e) {
			return null;
		}
	}
}
