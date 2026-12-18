/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.document;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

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
 * Redmine 7.0.3's documents (T-603): {@code Document}, {@code DocumentCategory} and
 * {@code DocumentsController} on the table {@code documents}, in projects with the module
 * {@code documents}.
 * <ul>
 * <li>read with {@code view_documents}; added (and files added) with {@code add_documents};
 * edited (and files added) with {@code edit_documents}; deleted (and files deleted) with
 * {@code delete_documents};</li>
 * <li>a document's date ({@code updated_on}) is its last attachment's, or its own creation;</li>
 * <li>its custom fields ({@code DocumentCustomField}) are kept in {@code custom_values};</li>
 * <li>a new document and files added to one are recorded as {@link MailEvents}.</li>
 * </ul>
 */
public final class DocumentService {

	public static final String TYPE = "Document";
	public static final String MODULE = "documents";

	public record Document(long id, long projectId, String projectIdentifier, String projectName, int projectStatus, long categoryId,
			String categoryName, Integer categoryPosition, String title, String description, Instant createdOn, Instant updatedOn,
			Long lastAuthorId, String lastAuthorName) {
	}

	public record Category(long id, String name, boolean isDefault, boolean active) {
	}

	/** A custom field of documents and the document's value. */
	public record Field(long id, String name, String format, boolean required, List<String> possibleValues, String defaultValue,
			String value) {
	}

	public record Rights(boolean add, boolean edit, boolean delete) {
	}

	public record Saved(long id, int failedUploads) {
	}

	private final Database db;
	private final Clock clock;
	private final AttachmentService attachments;

	public DocumentService(Database db, Clock clock, AttachmentService attachments) {
		this.db = Objects.requireNonNull(db, "db");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.attachments = attachments;
	}

	// =========================================================================================
	// reading
	// =========================================================================================

	/** The date of a document: its last attachment's ({@code attachments.last}, by created_on and id), else its own. */
	private static final String LAST = "(select a.id from attachments a where a.container_type = 'Document' and a.container_id = d.id"
			+ " order by a.created_on desc, a.id desc limit 1)";
	private static final String COLUMNS = "d.id, d.project_id, p.identifier, p.name project_name, p.status, d.category_id, e.name category_name,"
			+ " e.position category_position, d.title, d.description, d.created_on, la.created_on last_created_on, la.author_id last_author_id,"
			+ " u.firstname, u.lastname, u.login";
	private static final String FROM = " from documents d join projects p on p.id = d.project_id left join enumerations e on e.id = d.category_id"
			+ " left join attachments la on la.id = " + LAST + " left join users u on u.id = la.author_id";

	private static Document document(Row r, UserNames names) throws java.sql.SQLException {
		Instant created = r.getInstant("created_on");
		Instant last = r.getInstant("last_created_on");
		Long authorId = r.getNullableLong("last_author_id");
		return new Document(r.getLong("id"), r.getLong("project_id"), r.getString("identifier"), r.getString("project_name"), r.getInt("status"),
				r.getLong("category_id"), r.getString("category_name"), r.getNullableInt("category_position"), r.getString("title"),
				r.getString("description"), created, last != null ? last : created, authorId,
				authorId == null || r.getString("login") == null ? null
						: names.name(r.getString("firstname"), r.getString("lastname"), r.getString("login")));
	}

	/** {@code project.documents}: the project's documents (by id; the screen groups and sorts them). */
	public List<Document> documents(long projectId, AccessControl access) {
		UserNames names = UserNames.of(db);
		if (!access.allowedTo("view_documents", projectId)) {
			throw new ForbiddenException();
		}
		return db.queryList(PreparedSql.of("select " + COLUMNS + FROM + " where d.project_id = ? order by d.id", projectId),
				r -> document(r, names));
	}

	public Document get(long id) {
		UserNames names = UserNames.of(db);
		return db.queryOne(PreparedSql.of("select " + COLUMNS + FROM + " where d.id = ?", id), r -> document(r, names))
				.orElseThrow(() -> new NotFoundException("document " + id));
	}

	/** A document the user may see: 404 when there is none, 403 without {@code view_documents}. */
	public Document find(long id, AccessControl access) {
		Document d = get(id);
		if (!access.allowedTo("view_documents", d.projectId())) {
			throw new ForbiddenException();
		}
		return d;
	}

	public Rights rights(UserAccount user, AccessControl access, long projectId) {
		boolean in = user != null;
		return new Rights(in && access.allowedTo("add_documents", projectId), in && access.allowedTo("edit_documents", projectId),
				in && access.allowedTo("delete_documents", projectId));
	}

	/** {@code DocumentCategory}: by position (the form offers the active ones). */
	public List<Category> categories() {
		return db.queryList(PreparedSql.of("select id, name, is_default, active from enumerations where type = 'DocumentCategory'"
				+ " order by position, id"), r -> new Category(r.getLong(1), r.getString(2), r.getBoolean("is_default"), r.getBoolean("active")));
	}

	/** {@code DocumentCategory.default}: the default one, else the first. */
	public Optional<Category> defaultCategory() {
		List<Category> all = categories();
		return all.stream().filter(Category::isDefault).findFirst().or(() -> all.stream().findFirst());
	}

	/** The attachments of documents, by document id, oldest first. */
	public Map<Long, List<AttachmentService.Attachment>> attachments(List<Long> ids) {
		Map<Long, List<AttachmentService.Attachment>> out = new HashMap<>();
		if (attachments == null || ids.isEmpty()) {
			return out;
		}
		for (long id : ids) {
			List<AttachmentService.Attachment> list = new ArrayList<>();
			db.queryList(PreparedSql.of("select id from attachments where container_type = ? and container_id = ? order by created_on, id", TYPE,
					id), r -> r.getLong(1)).forEach(a -> attachments.find(a).ifPresent(list::add));
			out.put(id, list);
		}
		return out;
	}

	/**
	 * {@code custom_field_values}: the document custom fields the user sees in the project
	 * ({@code visible}, or a role of the user among the field's roles; administrators see all),
	 * with the document's values (or the defaults for a new one).
	 */
	public List<Field> fields(Long documentId, long projectId, AccessControl access) {
		Set<Long> roles = new java.util.HashSet<>();
		access.rolesInProject(projectId).forEach(r -> roles.add(r.id()));
		Map<Long, String> values = new HashMap<>();
		if (documentId != null) {
			db.queryList(PreparedSql.of("select custom_field_id, `value` from custom_values where customized_type = 'Document'"
					+ " and customized_id = ? order by id", documentId), r -> Map.entry(r.getLong(1), r.getString(2) == null ? "" : r.getString(2)))
					.forEach(e -> values.putIfAbsent(e.getKey(), e.getValue()));
		}
		List<Field> out = new ArrayList<>();
		record F(long id, String name, String format, boolean required, String possible, String def, boolean visible) {
		}
		for (F f : db.queryList(PreparedSql.of("select id, name, field_format, is_required, possible_values, default_value, visible"
				+ " from custom_fields where type = 'DocumentCustomField' order by position, id"), r -> new F(r.getLong("id"), r.getString("name"),
						r.getString("field_format"), r.getBoolean("is_required"), r.getString("possible_values"), r.getString("default_value"),
						r.getBoolean("visible")))) {
			boolean visible = f.visible() || access.admin() || db.queryList(PreparedSql.of("select role_id from custom_fields_roles"
					+ " where custom_field_id = ?", f.id()), r -> r.getLong(1)).stream().anyMatch(roles::contains);
			if (!visible) {
				continue;
			}
			String v = documentId == null ? f.def() : values.get(f.id());
			out.add(new Field(f.id(), f.name(), f.format(), f.required(), possibleValues(f.possible()), f.def(), v));
		}
		return out;
	}

	// =========================================================================================
	// writing
	// =========================================================================================

	/**
	 * {@code DocumentsController#create}: {@code add_documents}; {@code params}:
	 * {@code category_id}, {@code title}, {@code description}, {@code custom_field_values}
	 * ({id: value}), {@code uploads}.
	 */
	public Saved create(long projectId, UserAccount user, AccessControl access, Map<String, Object> params) {
		if (user == null || !access.allowedTo("add_documents", projectId)) {
			throw new ForbiddenException();
		}
		// Document#initialize: category ||= DocumentCategory.default (an unknown id also gives the default)
		Long given = category(params.get("category_id"));
		Long categoryId = given != null ? given : defaultCategory().map(Category::id).orElse(null);
		String title = str(params, "title");
		String description = str(params, "description");
		List<Field> fields = fields(null, projectId, access);
		Map<Long, String> custom = custom(params, fields, true);
		validate(fields, custom, title, categoryId);
		Instant now = clock.instant();
		long id = db.inTransaction(tx -> {
			long docId = tx.insertAndGetKey(PreparedSql.of("insert into documents (project_id, category_id, title, description, created_on)"
					+ " values (?, ?, ?, ?, ?)", projectId, categoryId, title, text(description), now));
			for (Field f : fields) {
				tx.insertAndGetKey(PreparedSql.of("insert into custom_values (customized_type, customized_id, custom_field_id, `value`)"
						+ " values ('Document', ?, ?, ?)", docId, f.id(), custom.getOrDefault(f.id(), "")));
			}
			return docId;
		});
		int failed = attach(id, params.get("uploads")).failed();
		MailEvents.add(new MailEvents.DocumentAdded(id, user.id()));
		return new Saved(id, failed);
	}

	/** {@code DocumentsController#update}: {@code edit_documents}; the attributes given. */
	public void update(long id, UserAccount user, AccessControl access, Map<String, Object> params) {
		Document d = find(id, access);
		if (user == null || !access.allowedTo("edit_documents", d.projectId())) {
			throw new ForbiddenException();
		}
		Long categoryId = params.containsKey("category_id") ? category(params.get("category_id")) : Long.valueOf(d.categoryId());
		String title = params.containsKey("title") ? str(params, "title") : d.title();
		String description = params.containsKey("description") ? str(params, "description") : d.description();
		List<Field> fields = fields(id, d.projectId(), access);
		Map<Long, String> custom = custom(params, fields, false);
		validate(fields, custom, title, categoryId);
		boolean changed = !Objects.equals(categoryId, d.categoryId()) || !Objects.equals(title, d.title())
				|| !Objects.equals(description, d.description());
		db.inTransaction(tx -> {
			if (changed) {
				tx.update(PreparedSql.of("update documents set category_id = ?, title = ?, description = ? where id = ?", categoryId, title,
						text(description), id));
			}
			for (Field f : fields) {
				if (!custom.containsKey(f.id()) || Objects.equals(custom.get(f.id()), f.value())) {
					continue;
				}
				if (f.value() == null) {
					tx.insertAndGetKey(PreparedSql.of("insert into custom_values (customized_type, customized_id, custom_field_id, `value`)"
							+ " values ('Document', ?, ?, ?)", id, f.id(), custom.get(f.id())));
				} else {
					tx.update(PreparedSql.of("update custom_values set `value` = ? where customized_type = 'Document' and customized_id = ?"
							+ " and custom_field_id = ?", custom.get(f.id()), id, f.id()));
				}
			}
			return null;
		});
	}

	/** {@code DocumentsController#destroy}: {@code delete_documents}; with its attachments and custom values. */
	public long destroy(long id, UserAccount user, AccessControl access) {
		Document d = find(id, access);
		if (user == null || !access.allowedTo("delete_documents", d.projectId())) {
			throw new ForbiddenException();
		}
		List<AttachmentService.Attachment> removed = attachments(List.of(id)).getOrDefault(id, List.of());
		db.inTransaction(tx -> {
			tx.update(PreparedSql.of("delete from attachments where container_type = ? and container_id = ?", TYPE, id));
			tx.update(PreparedSql.of("delete from custom_values where customized_type = ? and customized_id = ?", TYPE, id));
			tx.update(PreparedSql.of("delete from documents where id = ?", id));
			return null;
		});
		if (attachments != null) {
			removed.forEach(attachments::deleteFileIfUnused);
		}
		return d.projectId();
	}

	/**
	 * {@code DocumentsController#add_attachment}: {@code add_documents} or {@code edit_documents};
	 * the files added are recorded for {@code attachments_added}.
	 */
	public Saved addAttachments(long id, UserAccount user, AccessControl access, Object uploads) {
		Document d = find(id, access);
		if (user == null || !access.allowedTo("add_documents", d.projectId()) && !access.allowedTo("edit_documents", d.projectId())) {
			throw new ForbiddenException();
		}
		Attached a = attach(id, uploads);
		if (!a.ids().isEmpty()) {
			MailEvents.add(new MailEvents.AttachmentsAdded(List.copyOf(a.ids())));
		}
		return new Saved(id, a.failed());
	}

	/** Deletes an attachment of a document ({@code acts_as_attachable :delete_permission => :delete_documents}). */
	public void deleteAttachment(long attachmentId, UserAccount user, AccessControl access) {
		AttachmentService.Attachment a = attachments.find(attachmentId).orElseThrow(() -> new NotFoundException("attachment " + attachmentId));
		if (!TYPE.equals(a.containerType()) || a.containerId() == null) {
			throw new IllegalArgumentException("not a document attachment");
		}
		Document d = find(a.containerId(), access);
		if (user == null || !access.allowedTo("delete_documents", d.projectId())) {
			throw new ForbiddenException();
		}
		db.update(PreparedSql.of("delete from attachments where id = ?", attachmentId));
		attachments.deleteFileIfUnused(a);
	}

	// ---- helpers --------------------------------------------------------------------------------

	/**
	 * Rails' order: the custom field values ({@code validate_custom_field_values}, declared first by
	 * {@code acts_as_customizable}), then {@code validates_presence_of :title, :category}, then
	 * the title's length (255).
	 */
	static void validate(List<Field> fields, Map<Long, String> custom, String title, Long categoryId) {
		ValidationException.Collector c = new ValidationException.Collector();
		for (Field f : fields) {
			String v = custom.containsKey(f.id()) ? custom.get(f.id()) : f.value();
			if (f.required() && (v == null || v.isBlank())) {
				c.add("custom_field_values." + f.id(), "error.blank");
			} else if (v != null && !v.isBlank() && "list".equals(f.format()) && !f.possibleValues().contains(v)) {
				c.add("custom_field_values." + f.id(), "error.inclusion");
			}
		}
		c.check(title != null && !title.isBlank(), "title", "error.blank");
		c.check(categoryId != null, "category_id", "error.blank");
		c.check(title == null || title.codePointCount(0, title.length()) <= 255, "title", "error.tooLong");
		c.throwIfAny();
	}

	/** The category given, when one exists ({@code belongs_to}: another id leaves it blank). */
	private Long category(Object v) {
		if (v == null || String.valueOf(v).isBlank()) {
			return null;
		}
		try {
			long id = Long.parseLong(String.valueOf(v).strip());
			return db.queryOne(PreparedSql.of("select id from enumerations where id = ? and type = 'DocumentCategory'", id), r -> r.getLong(1))
					.orElse(null);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/** The custom values given for the visible fields (a new document: the defaults for the others). */
	private static Map<Long, String> custom(Map<String, Object> params, List<Field> fields, boolean isNew) {
		Map<Long, String> out = new LinkedHashMap<>();
		Object given = params.get("custom_field_values");
		for (Field f : fields) {
			if (given instanceof Map<?, ?> m && m.containsKey(String.valueOf(f.id()))) {
				Object v = m.get(String.valueOf(f.id()));
				out.put(f.id(), v == null ? "" : String.valueOf(v));
			} else if (isNew) {
				out.put(f.id(), f.defaultValue() == null ? "" : f.defaultValue());
			}
		}
		return out;
	}

	private record Attached(List<Long> ids, int failed) {
	}

	/** {@code save_attachments}: each upload by its token; the attached ids and the failed count. */
	private Attached attach(long documentId, Object uploads) {
		List<Long> ids = new ArrayList<>();
		if (attachments == null || !(uploads instanceof Collection<?> list)) {
			return new Attached(ids, 0);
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
				AttachmentService.attach(tx, p, documentId, TYPE);
				return null;
			});
			ids.add(p.id());
		}
		return new Attached(ids, failed);
	}

	private static List<String> possibleValues(String yaml) {
		List<String> out = new ArrayList<>();
		if (yaml == null) {
			return out;
		}
		for (String line : yaml.split("\n")) {
			if (line.startsWith("- ")) {
				String v = line.substring(2).strip();
				if (v.length() >= 2 && (v.startsWith("\"") && v.endsWith("\"") || v.startsWith("'") && v.endsWith("'"))) {
					v = v.substring(1, v.length() - 1);
				}
				out.add(v);
			}
		}
		return out;
	}

	private static String str(Map<String, Object> params, String key) {
		Object v = params.get(key);
		return v == null ? null : String.valueOf(v);
	}

	/** A nullable text column's value. */
	private static Object text(String s) {
		return s == null ? org.tamacat.dao.BindValue.ofNull(java.sql.Types.VARCHAR) : s;
	}
}
