/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.attachment;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.tickets.common.LogText;
import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.Row;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.storage.AttachmentStorage;
import org.tamacat.tickets.storage.StoredFile;
import org.tamacat.tickets.user.UserAccount;

/**
 * Attachments as Redmine 7.0.3 handles them (T-108, DESIGN.md 5.6): the two-step upload
 * ({@code AttachmentsController#upload}: a row without container and a token "id.digest", attached
 * when the issue is saved), download (only when the container is visible) and deletion (with a
 * journal on the issue; the file is removed when no other row uses it). A new file identical to
 * an existing one reuses its disk file ({@code reuse_existing_file_if_possible}).
 */
public final class AttachmentService {

	private static final Logger LOG = LoggerFactory.getLogger(AttachmentService.class);

	/** The permissions that allow uploading (attachments#upload in Redmine's permission map). */
	static final List<String> UPLOAD_PERMISSIONS = List.of("add_issues", "edit_issues", "edit_own_issues", "copy_issues",
			"add_issue_notes", "manage_news", "add_documents", "edit_documents", "manage_files", "edit_wiki_pages", "add_messages",
			"edit_messages", "edit_own_messages");

	/** An attachment row. */
	public record Attachment(long id, Long containerId, String containerType, String filename, String diskFilename, long filesize,
			String contentType, String digest, long authorId, Instant createdOn, String description, String diskDirectory) {

		/** {@code token}: "id.digest". */
		public String token() {
			return id + "." + digest;
		}
	}

	/** A file to send: the row, the type and disposition Redmine sends it with, and its content. */
	public record Download(Attachment attachment, String contentType, boolean inline, InputStream content) {
	}

	private final Database db;
	private final SettingsRepository settings;
	private final AttachmentStorage storage;
	private final Clock clock;
	private final Thumbnails thumbnails;

	public AttachmentService(Database db, SettingsRepository settings, AttachmentStorage storage, Clock clock) {
		this(db, settings, storage, clock, defaultThumbnailDir());
	}

	/** With the directory of the thumbnail cache (Redmine's {@code tmp/thumbnails}). */
	public AttachmentService(Database db, SettingsRepository settings, AttachmentStorage storage, Clock clock, java.nio.file.Path thumbnailDir) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.storage = Objects.requireNonNull(storage, "storage");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.thumbnails = new Thumbnails(settings, storage, thumbnailDir);
	}

	/** The default thumbnail cache: {@code ttkt-thumbnails} in the temporary directory. */
	public static java.nio.file.Path defaultThumbnailDir() {
		return java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "ttkt-thumbnails");
	}

	public AttachmentStorage storage() {
		return storage;
	}

	/** Thumbnails of image attachments (T-211). */
	public Thumbnails thumbnails() {
		return thumbnails;
	}

	// ---- upload --------------------------------------------------------------------------------

	/**
	 * {@code POST /uploads}: stores the file and a row without container. {@code filename} may be
	 * blank (a random name); {@code contentType} blank means "from the extension".
	 */
	public Attachment upload(UserAccount user, String filename, String contentType, InputStream in) {
		AccessControl access = AccessControl.forUser(db, user);
		if (UPLOAD_PERMISSIONS.stream().noneMatch(access::allowedToGlobally)) {
			throw new ForbiddenException();
		}
		String name = sanitizeFilename(filename == null || filename.isBlank() ? randomHex(16) : filename);
		ValidationException.Collector errors = new ValidationException.Collector();
		if (name.isEmpty()) {
			errors.add("filename", "error.blank");
		} else if (name.length() > 255) {
			errors.add("filename", "error.tooLong");
		}
		if (!validExtension(name)) {
			errors.add("base", "error.attachment.extension");
		}
		errors.throwIfAny();
		LocalDateTime local = LocalDateTime.ofInstant(clock.instant(), clock.getZone());
		StoredFile stored;
		try {
			stored = storage.store(name, local, in);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		if (stored.size() > maxSizeBytes()) {
			deleteQuietly(stored.diskDirectory(), stored.diskFilename());
			throw ValidationException.of("base", "error.attachment.tooBig");
		}
		String type = contentType == null || contentType.isBlank() ? MimeTypes.of(name) : contentType.strip();
		if (type != null && type.length() > 255) {
			type = null;
		}
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		long id = db.insertAndGetKey(PreparedSql.of("insert into attachments (filename, disk_filename, filesize, content_type, digest,"
				+ " downloads, author_id, created_on, disk_directory) values (?, ?, ?, ?, ?, 0, ?, ?, ?)", name, stored.diskFilename(),
				stored.size(), type == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : type, stored.sha256(), user.id(), now,
				stored.diskDirectory()));
		reuseExistingFile(id);
		return find(id).orElseThrow();
	}

	/** reuse_existing_file_if_possible: the same digest and size as an older file with the same content. */
	private void reuseExistingFile(long id) {
		Attachment a = find(id).orElseThrow();
		Optional<Attachment> existing = db.queryOne(PreparedSql.of("select " + COLUMNS + " from attachments where digest = ? and filesize = ?"
				+ " and disk_filename <> ? order by id desc", a.digest(), a.filesize(), a.diskFilename()), AttachmentService::map)
;
		if (existing.isEmpty()) {
			return;
		}
		Attachment e = existing.get();
		if (!identical(a, e)) {
			return;
		}
		db.update(PreparedSql.of("update attachments set disk_directory = ?, disk_filename = ? where id = ?",
				e.diskDirectory() == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : e.diskDirectory(), e.diskFilename(), id));
		if (db.queryOne(PreparedSql.of("select count(*) from attachments where disk_filename = ?", a.diskFilename()), r -> r.getLong(1))
				.orElse(0L) == 0) {
			deleteQuietly(a.diskDirectory(), a.diskFilename());
		}
	}

	private boolean identical(Attachment a, Attachment b) {
		if (!storage.exists(a.diskDirectory(), a.diskFilename()) || !storage.exists(b.diskDirectory(), b.diskFilename())) {
			return false;
		}
		try (InputStream x = storage.open(a.diskDirectory(), a.diskFilename());
				InputStream y = storage.open(b.diskDirectory(), b.diskFilename())) {
			byte[] bx = new byte[8192];
			byte[] by = new byte[8192];
			while (true) {
				int nx = x.readNBytes(bx, 0, bx.length);
				int ny = y.readNBytes(by, 0, by.length);
				if (nx != ny || !Arrays.equals(bx, 0, nx, by, 0, ny)) {
					return false;
				}
				if (nx == 0) {
					return true;
				}
			}
		} catch (IOException e) {
			return false;
		}
	}

	// ---- attaching (from the issue save) --------------------------------------------------------

	/** An upload to attach: the token and the values given with it. */
	public record Upload(String token, String filename, String description, String contentType) {
	}

	/** Attachment.find_by_token: "id.digest" of a row without container. */
	public Optional<Attachment> findByToken(String token) {
		Matcher m = Pattern.compile("^(\\d+)\\.([0-9a-f]+)$").matcher(token == null ? "" : token);
		if (!m.matches()) {
			return Optional.empty();
		}
		return db.queryOne(PreparedSql.of("select " + COLUMNS + " from attachments where id = ? and digest = ?", Long.parseLong(m.group(1)),
				m.group(2)), AttachmentService::map).filter(a -> a.containerId() == null || a.containerType() == null
						|| a.containerType().isEmpty());
	}

	/** The file name after an upload's new name is applied; null when the attachment would be invalid. */
	public Attachment prepared(Attachment a, Upload u) {
		String filename = u.filename() == null || u.filename().isBlank() ? a.filename() : sanitizeFilename(u.filename());
		String type = u.contentType() == null || u.contentType().isBlank() ? a.contentType() : u.contentType();
		String description = u.description() == null ? "" : u.description().strip();
		boolean valid = !filename.isEmpty() && filename.length() <= 255 && description.length() <= 255
				&& (filename.equals(a.filename()) || validExtension(filename));
		if (!valid) {
			return null;
		}
		return new Attachment(a.id(), a.containerId(), a.containerType(), filename, a.diskFilename(), a.filesize(), type, a.digest(),
				a.authorId(), a.createdOn(), description, a.diskDirectory());
	}

	/** Sets the container (and the new name, type and description) of an attachment. */
	public static void attach(SqlOperations tx, Attachment a, long containerId, String containerType) {
		tx.update(PreparedSql.of("update attachments set container_id = ?, container_type = ?, filename = ?, content_type = ?,"
				+ " description = ? where id = ?", containerId, containerType, a.filename(),
				a.contentType() == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : a.contentType(),
				a.description() == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : a.description(), a.id()));
	}

	// ---- download and deletion ------------------------------------------------------------------

	/** {@code GET /attachments/download/{id}}: 404 when missing or the file is gone, 403 when not visible. */
	public Download download(long id, UserAccount user) {
		Attachment a = downloadable(id, user);
		try {
			return new Download(a, downloadType(a.filename(), a.contentType()), inline(a.filename()),
					storage.open(a.diskDirectory(), a.diskFilename()));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/**
	 * {@code AttachmentsController#download}: a file of a project or a version counts a download
	 * ({@code increment_download}).
	 */
	public void countDownload(long id) {
		db.update(PreparedSql.of("update attachments set downloads = downloads + 1 where id = ? and container_type in ('Project', 'Version')", id));
	}

	/** The checks of {@link #download}: 404 when missing or the file is gone, 403 when not visible. */
	private Attachment downloadable(long id, UserAccount user) {
		Attachment a = find(id).orElseThrow(() -> new NotFoundException("attachment " + id));
		AccessControl access = user == null ? AccessControl.anonymous(db) : AccessControl.forUser(db, user);
		if (!visible(a, access, user)) {
			throw new ForbiddenException();
		}
		if (a.diskFilename() == null || a.diskFilename().isEmpty() || !storage.exists(a.diskDirectory(), a.diskFilename())) {
			LOG.error("Cannot send attachment {}: {}/{} does not exist", id, a.diskDirectory(), a.diskFilename());
			throw new NotFoundException("file of attachment " + id);
		}
		return a;
	}

	/**
	 * When the storage sends downloads itself (the s3 storage's presigned URLs): where to redirect,
	 * after the checks of {@link #download}. {@code disposition} builds the Content-Disposition from
	 * "inline" / "attachment" and the file name. Empty: send the file with {@link #download}.
	 */
	public Optional<java.net.URI> downloadLocation(long id, UserAccount user, java.util.function.BiFunction<String, String, String> disposition) {
		Attachment a = downloadable(id, user);
		return storage.presignedDownload(a.diskDirectory(), a.diskFilename(), downloadType(a.filename(), a.contentType()),
				disposition.apply(inline(a.filename()) ? "inline" : "attachment", a.filename()));
	}

	/** AttachmentsController#disposition: a PDF (by the file name, Attachment#is_pdf?) is shown inline. */
	static boolean inline(String filename) {
		return filename.toLowerCase(Locale.ROOT).endsWith(".pdf");
	}

	/**
	 * AttachmentsController#detect_content_type: the stored type, or the one of the file name. The
	 * stored type comes from the uploader, so a file shown inline is always sent as a PDF: never as
	 * HTML or another type the browser would render in this site (T-309).
	 */
	static String downloadType(String filename, String stored) {
		if (inline(filename)) {
			return "application/pdf";
		}
		if (stored == null || stored.isBlank() || stored.equals("application/octet-stream")) {
			return Optional.ofNullable(MimeTypes.of(filename)).orElse("application/octet-stream");
		}
		return stored;
	}

	/** Attachment#visible?: the container's attachments are visible, or the author for a lone upload. */
	public boolean visible(Attachment a, AccessControl access, UserAccount user) {
		if (a.containerId() == null) {
			return user != null && a.authorId() == user.id();
		}
		if ("WikiPage".equals(a.containerType())) {
			// acts_as_attachable: view_wiki_pages in the project of the page's wiki
			return db.queryOne(PreparedSql.of("select w.project_id from wiki_pages p join wikis w on w.id = p.wiki_id where p.id = ?",
					a.containerId()), r -> r.getLong(1)).map(pid -> access.allowedTo("view_wiki_pages", pid)).orElse(false);
		}
		if ("Project".equals(a.containerType()) || "Version".equals(a.containerType())) {
			// acts_as_attachable :view_permission => :view_files (T-604)
			Optional<Long> pid = "Project".equals(a.containerType()) ? Optional.of(a.containerId())
					: db.queryOne(PreparedSql.of("select project_id from versions where id = ?", a.containerId()), r -> r.getLong(1));
			return pid.map(x -> access.allowedTo("view_files", x)).orElse(false);
		}
		if ("Document".equals(a.containerType())) {
			// acts_as_attachable: view_documents in the document's project (T-603)
			return db.queryOne(PreparedSql.of("select project_id from documents where id = ?", a.containerId()), r -> r.getLong(1))
					.map(pid -> access.allowedTo("view_documents", pid)).orElse(false);
		}
		if ("Message".equals(a.containerType())) {
			// acts_as_attachable: view_messages in the project of the message's board (T-602)
			return db.queryOne(PreparedSql.of("select b.project_id from messages m join boards b on b.id = m.board_id where m.id = ?",
					a.containerId()), r -> r.getLong(1)).map(pid -> access.allowedTo("view_messages", pid)).orElse(false);
		}
		if ("News".equals(a.containerType())) {
			// acts_as_attachable: view_news in the news' project (T-601)
			return db.queryOne(PreparedSql.of("select project_id from news where id = ?", a.containerId()), r -> r.getLong(1))
					.map(pid -> access.allowedTo("view_news", pid)).orElse(false);
		}
		if (!"Issue".equals(a.containerType())) {
			return false; // other containers come later (files, documents, ...)
		}
		Long projectId = issueVisible(a.containerId(), access);
		return projectId != null && access.allowedTo("view_issues", projectId);
	}

	/** The project of the issue when the user sees it. */
	private Long issueVisible(long issueId, AccessControl access) {
		return db.queryOne(SqlFragment.join("AND", List.of(access.issueVisibleCondition(), SqlFragment.of("issues.id = ?", issueId)))
				.toSql("select issues.project_id from issues join projects on projects.id = issues.project_id where"), r -> r.getLong(1))
				.orElse(null);
	}

	/**
	 * Deletes a lone upload (no container) of its author. Attachments of issues are deleted through
	 * IssueEditService#deleteAttachment, which writes the journal.
	 */
	public void deleteUpload(long id, UserAccount user) {
		Attachment a = find(id).orElseThrow(() -> new NotFoundException("attachment " + id));
		if (a.containerId() != null) {
			throw new IllegalArgumentException("attachment " + id + " has a container");
		}
		if (a.authorId() != user.id()) {
			throw new ForbiddenException();
		}
		db.update(PreparedSql.of("delete from attachments where id = ?", id));
		deleteFileIfUnused(a);
	}

	/** delete_from_disk: the file (and its thumbnails) goes when no other row uses it. */
	public void deleteFileIfUnused(Attachment a) {
		if (db.queryOne(PreparedSql.of("select count(*) from attachments where disk_filename = ?", a.diskFilename()), r -> r.getLong(1))
				.orElse(0L) == 0) {
			deleteQuietly(a.diskDirectory(), a.diskFilename());
			thumbnails.delete(a);
		}
	}

	// ---- helpers ------------------------------------------------------------------------------

	static final String COLUMNS = "id, container_id, container_type, filename, disk_filename, filesize, content_type, digest, author_id,"
			+ " created_on, description, disk_directory";

	public Optional<Attachment> find(long id) {
		return db.queryOne(PreparedSql.of("select " + COLUMNS + " from attachments where id = ?", id), AttachmentService::map);
	}

	static Attachment map(Row r) throws java.sql.SQLException {
		return new Attachment(r.getLong("id"), r.getNullableLong("container_id"), r.getString("container_type"), r.getString("filename"),
				r.getString("disk_filename"), r.getLong("filesize"), r.getString("content_type"), r.getString("digest"),
				r.getLong("author_id"), r.getInstant("created_on"), r.getString("description"), r.getString("disk_directory"));
	}

	/** Attachment#sanitize_filename: no directories, no characters invalid in file names. */
	public static String sanitizeFilename(String value) {
		// what follows the last "/" or "\\" (Redmine's gsub(/\A.*(\\|\/)/m, ''))
		String just = value.substring(Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\')) + 1);
		return just.replaceAll("[/?%*:|\"'<>\\n\\r\\x00]+", "_");
	}

	/** {@code attachment_max_size} (KB, default 5120). */
	public long maxSizeBytes() {
		return settings.getInt("attachment_max_size", 5120) * 1024L;
	}

	/** Attachment.valid_extension?: not denied, and allowed when a list of allowed ones is set. */
	boolean validExtension(String filename) {
		String ext = extname(filename).toLowerCase(Locale.ROOT).replaceFirst("\\A\\.+", "");
		List<String> denied = extensions("attachment_extensions_denied");
		List<String> allowed = extensions("attachment_extensions_allowed");
		if (!denied.isEmpty() && denied.contains(ext)) {
			return false;
		}
		return allowed.isEmpty() || allowed.contains(ext);
	}

	private List<String> extensions(String setting) {
		String v = settings.raw(setting).orElse("");
		return Arrays.stream(v.split(",")).map(s -> s.strip().toLowerCase(Locale.ROOT).replaceFirst("\\A\\.+", ""))
				.filter(s -> !s.isEmpty()).toList();
	}

	/** Ruby's File.extname: ".txt" for "a.txt", "" for ".bashrc" or "a". */
	static String extname(String name) {
		int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
		String base = name.substring(slash + 1);
		int dot = base.lastIndexOf('.');
		if (dot <= 0 || dot == base.length() - 1) {
			return "";
		}
		return base.substring(dot);
	}

	private void deleteQuietly(String dir, String file) {
		try {
			storage.delete(dir, file);
		} catch (IOException e) {
			LOG.warn("Cannot delete {}/{}: {}", LogText.of(dir), LogText.of(file), LogText.of(e.getMessage()));
		}
	}

	private static String randomHex(int bytes) {
		byte[] b = new byte[bytes];
		new SecureRandom().nextBytes(b);
		return HexFormat.of().formatHex(b);
	}
}
