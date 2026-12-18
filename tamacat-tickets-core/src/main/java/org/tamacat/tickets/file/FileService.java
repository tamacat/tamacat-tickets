/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.file;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.Row;
import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;

/**
 * Redmine 7.0.3's files (T-604): {@code FilesController}, the attachments of a project and of its
 * versions ({@code acts_as_attachable :view_permission => :view_files, :edit_permission =>
 * :manage_files, :delete_permission => :manage_files}), in projects with the module {@code files}.
 * <ul>
 * <li>the list: the project's files, then each version's (versions in reverse {@code Version#<=>}),
 * sorted by file name (default), date, size or downloads;</li>
 * <li>added to the project or one of its versions with {@code manage_files}; the files added are
 * recorded for {@code attachments_added} ({@code file_added});</li>
 * <li>the downloads are counted ({@code AttachmentsController#download}).</li>
 * </ul>
 */
public final class FileService {

	public static final String MODULE = "files";
	public static final List<String> SORTS = List.of("filename", "created_on", "size", "downloads");

	public record FileRow(long id, String filename, long filesize, String contentType, String description, Long authorId, String authorName,
			Instant createdOn, int downloads, String digest) {

		/** {@code Attachment#digest_type}: SHA256 for a 64-character digest, else MD5. */
		public String digestType() {
			return digest != null && digest.length() == 64 ? "SHA256" : "MD5";
		}
	}

	/** The project (version null) or one of its versions, with its files. */
	public record Container(String type, long id, String versionName, List<FileRow> files) {
	}

	public record Version(long id, String name, LocalDate effectiveDate) {
	}

	private final Database db;
	private final AttachmentService attachments;

	public FileService(Database db, AttachmentService attachments) {
		this.db = Objects.requireNonNull(db, "db");
		this.attachments = attachments;
	}

	private static final String COLUMNS = "a.id, a.filename, a.filesize, a.content_type, a.description, a.author_id, a.created_on, a.downloads,"
			+ " a.digest, u.firstname, u.lastname, u.login";

	private static FileRow file(Row r, UserNames names) throws java.sql.SQLException {
		Long authorId = r.getNullableLong("author_id");
		return new FileRow(r.getLong("id"), r.getString("filename"), r.getLong("filesize"), r.getString("content_type"), r.getString("description"),
				authorId, authorId == null || r.getString("login") == null ? null
						: names.name(r.getString("firstname"), r.getString("lastname"), r.getString("login")),
				r.getInstant("created_on"), r.getInt("downloads"), r.getString("digest"));
	}

	/**
	 * {@code FilesController#index}: {@code view_files}; the project and its versions (their own,
	 * {@code project.versions}), each with its files in the order asked ({@code sort}: filename,
	 * created_on, size, downloads).
	 */
	public List<Container> containers(long projectId, AccessControl access, String sort, boolean desc) {
		if (!access.allowedTo("view_files", projectId)) {
			throw new ForbiddenException();
		}
		String column = switch (sort == null ? "filename" : sort) {
			case "created_on" -> "a.created_on";
			case "size" -> "a.filesize";
			case "downloads" -> "a.downloads";
			default -> "a.filename";
		};
		String order = " order by " + column + (desc ? " desc" : " asc") + ", a.id";
		List<Container> out = new ArrayList<>();
		out.add(new Container("Project", projectId, null, files("Project", projectId, order)));
		List<Version> versions = new ArrayList<>(db.queryList(PreparedSql.of("select id, name, effective_date from versions where project_id = ?",
				projectId), r -> new Version(r.getLong(1), r.getString(2), r.getLocalDate("effective_date"))));
		versions.sort(VERSION_ORDER.reversed()); // @project.versions...to_a.sort.reverse
		for (Version v : versions) {
			out.add(new Container("Version", v.id(), v.name(), files("Version", v.id(), order)));
		}
		return out;
	}

	private List<FileRow> files(String type, long id, String order) {
		UserNames names = UserNames.of(db);
		return db.queryList(PreparedSql.of("select " + COLUMNS + " from attachments a left join users u on u.id = a.author_id"
				+ " where a.container_type = ? and a.container_id = ?" + order, type, id), r -> file(r, names));
	}

	/**
	 * {@code Version#<=>}: the dated versions first by date, then the others; the same date (or none)
	 * by name (as Ruby compares strings), then id.
	 */
	static final Comparator<Version> VERSION_ORDER = (a, b) -> {
		if (a.effectiveDate() != null && b.effectiveDate() != null && !a.effectiveDate().equals(b.effectiveDate())) {
			return a.effectiveDate().compareTo(b.effectiveDate());
		}
		if (a.effectiveDate() != null && b.effectiveDate() == null) {
			return -1;
		}
		if (a.effectiveDate() == null && b.effectiveDate() != null) {
			return 1;
		}
		int n = rubyCompare(a.name(), b.name());
		return n != 0 ? n : Long.compare(a.id(), b.id());
	};

	/** Ruby's {@code String#<=>}: by the UTF-8 bytes. */
	public static int rubyCompare(String a, String b) {
		byte[] x = (a == null ? "" : a).getBytes(java.nio.charset.StandardCharsets.UTF_8);
		byte[] y = (b == null ? "" : b).getBytes(java.nio.charset.StandardCharsets.UTF_8);
		return java.util.Arrays.compareUnsigned(x, y);
	}

	/** {@code FilesController#new}: {@code project.versions.sorted} (date, none last; name; id). */
	public List<Version> versions(long projectId) {
		return db.queryList(PreparedSql.of("select id, name, effective_date from versions where project_id = ?"
				+ " order by case when effective_date is null then 1 else 0 end, effective_date, name, id", projectId),
				r -> new Version(r.getLong(1), r.getString(2), r.getLocalDate("effective_date")));
	}

	/**
	 * {@code FilesController#create}: {@code manage_files}; the files go to the project, or to one of
	 * its versions ({@code version_id}). No file attached: {@code error.file.invalid}. The ids added.
	 */
	public List<Long> create(long projectId, Long versionId, UserAccount user, AccessControl access, Object uploads) {
		if (user == null || !access.allowedTo("manage_files", projectId)) {
			throw new ForbiddenException();
		}
		String type = "Project";
		long containerId = projectId;
		if (versionId != null) {
			// @project.versions.find_by_id
			containerId = db.queryOne(PreparedSql.of("select id from versions where id = ? and project_id = ?", versionId, projectId),
					r -> r.getLong(1)).orElseThrow(() -> new NotFoundException("version " + versionId));
			type = "Version";
		}
		List<Long> ids = attach(type, containerId, uploads);
		if (ids.isEmpty()) {
			throw ValidationException.of("base", "error.file.invalid");
		}
		MailEvents.add(new MailEvents.AttachmentsAdded(List.copyOf(ids)));
		return ids;
	}

	/** The project of a project's or a version's file. */
	public Optional<Long> projectOf(String containerType, long containerId) {
		if ("Project".equals(containerType)) {
			return Optional.of(containerId);
		}
		if ("Version".equals(containerType)) {
			return db.queryOne(PreparedSql.of("select project_id from versions where id = ?", containerId), r -> r.getLong(1));
		}
		return Optional.empty();
	}

	/** Deletes a file of a project or a version ({@code :delete_permission => :manage_files}). */
	public void deleteAttachment(long attachmentId, UserAccount user, AccessControl access) {
		AttachmentService.Attachment a = attachments.find(attachmentId).orElseThrow(() -> new NotFoundException("attachment " + attachmentId));
		long projectId = a.containerId() == null ? -1 : projectOf(a.containerType(), a.containerId()).orElseThrow(
				() -> new IllegalArgumentException("not a file of a project"));
		if (user == null || !access.allowedTo("manage_files", projectId)) {
			throw new ForbiddenException();
		}
		db.update(PreparedSql.of("delete from attachments where id = ?", attachmentId));
		attachments.deleteFileIfUnused(a);
	}

	/** {@code Attachment.attach_files}: each upload by its token; the ids attached. */
	private List<Long> attach(String type, long containerId, Object uploads) {
		List<Long> ids = new ArrayList<>();
		if (attachments == null || !(uploads instanceof Collection<?> list)) {
			return ids;
		}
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
				continue;
			}
			db.inTransaction(tx -> {
				AttachmentService.attach(tx, p, containerId, type);
				return null;
			});
			ids.add(p.id());
		}
		return ids;
	}
}
