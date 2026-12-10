/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonValue;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.sql.Database;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.attachment.Thumbnails;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.web.AppContext;

/**
 * One request of the Redmine-compatible REST API: the user, the parameters Redmine's API
 * helpers read ({@code include}, {@code offset} / {@code limit} / {@code page}, {@code nometa})
 * and the JSON shapes its views build (Redmine's {@code Redmine::Views::Builders::Json}: keys in
 * the order of the view, times as {@code xmlschema(0)} in UTC, floats as Ruby prints them).
 */
final class Rest {

	final HttpServletRequest req;
	final HttpServletResponse res;
	final AppContext app;
	final UserAccount user;
	final AccessControl access;
	private Set<String> includes;
	private final Map<Long, Optional<String>> names = new HashMap<>();

	Rest(HttpServletRequest req, HttpServletResponse res, AppContext app, UserAccount user) {
		this.req = req;
		this.res = res;
		this.app = app;
		this.user = user;
		this.access = app.access(user);
	}

	Database db() {
		return app.db();
	}

	String param(String name) {
		return req.getParameter(name);
	}

	// ---- request bodies (POST / PUT / PATCH / DELETE) --------------------------------------

	private static final long MAX_BODY = 1024 * 1024;
	private JsonObject body;

	/**
	 * The JSON body: an empty object when there is none or it is not JSON (Rails parses only the
	 * types it knows; the form parameters of {@code application/x-www-form-urlencoded} are not
	 * supported). Invalid JSON is a 400, as Rails' {@code ParseError}.
	 */
	JsonObject body() throws IOException {
		if (body == null) {
			String ct = req.getContentType();
			boolean json = ct != null && ct.toLowerCase(java.util.Locale.ROOT).contains("json");
			if (!json || req.getContentLengthLong() == 0) {
				body = JsonValue.EMPTY_JSON_OBJECT;
			} else {
				try {
					body = org.tamacat.tickets.web.api.ApiSupport.readOptionalObject(req);
				} catch (org.tamacat.tickets.web.api.BadRequestException | jakarta.json.JsonException e) {
					throw new RestStatus(HttpServletResponse.SC_BAD_REQUEST);
				}
			}
		}
		return body;
	}

	/**
	 * {@code params[name]} as Redmine's safe attributes read it (strings, arrays, hashes); empty
	 * when absent. The API's {@code custom_fields} ([{id, value}]) become {@code custom_field_values}
	 * ({@code acts_as_customizable}'s {@code custom_fields=}), and {@code params[:attachments]} the
	 * {@code uploads}.
	 */
	@SuppressWarnings("unchecked")
	Map<String, Object> attributes(String name) throws IOException {
		JsonValue v = body().get(name);
		Map<String, Object> attrs = v instanceof JsonObject o ? org.tamacat.tickets.web.api.IssuesApi.params(o) : new LinkedHashMap<>();
		if (v instanceof JsonObject o && o.get("custom_fields") instanceof jakarta.json.JsonArray cfs) {
			attrs.remove("custom_fields");
			Map<String, Object> values = attrs.get("custom_field_values") instanceof Map<?, ?> m
					? new LinkedHashMap<>((Map<String, Object>) m) : new LinkedHashMap<>();
			for (JsonValue x : cfs) {
				if (x instanceof JsonObject cf && cf.containsKey("id")) {
					JsonValue id = cf.get("id");
					values.put(id instanceof jakarta.json.JsonString s ? s.getString() : id.toString(), jsonParam(cf.get("value")));
				}
			}
			attrs.put("custom_field_values", values);
		}
		if (!attrs.containsKey("uploads") && body().get("attachments") instanceof jakarta.json.JsonArray) {
			attrs.put("uploads", jsonParam(body().get("attachments")));
		}
		return attrs;
	}

	/** One JSON value as a Rails parameter (see IssuesApi.params). */
	static Object jsonParam(JsonValue v) {
		return org.tamacat.tickets.web.api.IssuesApi.params(Json.createObjectBuilder().add("v", v == null ? JsonValue.NULL : v).build())
				.get("v");
	}

	/** A top-level parameter: from the body, else the query string. */
	String value(String name) throws IOException {
		JsonValue v = body().get(name);
		if (v == null || v == JsonValue.NULL) {
			return param(name);
		}
		return v instanceof jakarta.json.JsonString s ? s.getString() : v.toString();
	}

	/** {@code render_api_ok}: 204 without body. */
	void noContent() {
		res.setStatus(HttpServletResponse.SC_NO_CONTENT);
	}

	/** The {@code Location} of a created resource ({@code *_url}). */
	void location(String path) {
		res.setHeader("Location", baseUrl() + path);
	}

	/**
	 * {@code render_validation_errors}: 422 {@code {"errors": [full messages]}}. The messages are
	 * tamacat-tickets' own (in the user's language), not Redmine's translations: "Subject cannot be
	 * blank", "題名を入力してください".
	 */
	void validationErrors(Map<String, String> errors) throws IOException {
		String lang = language();
		JsonArrayBuilder a = Json.createArrayBuilder();
		errors.forEach((field, key) -> a.add(fullMessage(lang, field, key)));
		res.reset();
		res.setHeader("Cache-Control", "no-store");
		write(422, Json.createObjectBuilder().add("errors", a).build());
	}

	/** {@code User.current.language}, else {@code default_language}: the bundles are English and Japanese. */
	String language() {
		String l = user.language();
		if (l == null || l.isBlank()) {
			l = app.settings().raw("default_language").orElse("en");
		}
		return l.startsWith("ja") ? "ja" : "en";
	}

	private String fullMessage(String lang, String field, String key) {
		String message = org.tamacat.tickets.web.Messages.get(lang, key);
		if (field == null || field.equals("base")) {
			return message;
		}
		String label;
		if (field.startsWith("custom_field_values.")) {
			label = db().queryOne(PreparedSql.of("select name from custom_fields where id = ?",
					rubyToI(field.substring("custom_field_values.".length()))), r -> r.getString(1)).orElse(field);
		} else {
			String name = field.endsWith("_id") ? field.substring(0, field.length() - 3) : field;
			StringBuilder camel = new StringBuilder();
			for (String part : name.split("_")) {
				camel.append(camel.isEmpty() ? part : part.isEmpty() ? "" : Character.toUpperCase(part.charAt(0)) + part.substring(1));
			}
			String found = org.tamacat.tickets.web.Messages.get(lang, "field." + camel);
			label = !found.equals("field." + camel) ? found
					: Character.toUpperCase(name.charAt(0)) + name.substring(1).replace('_', ' '); // humanize
		}
		// Rails' "%{attribute} %{message}"; the Japanese messages follow the attribute directly
		return lang.equals("ja") ? label + message : label + " " + message;
	}

	/** {@code include_in_api_response?}: the {@code include} parameter, split on commas. */
	boolean include(String name) {
		if (includes == null) {
			String[] values = req.getParameterValues("include");
			includes = values == null ? Set.of()
					: Arrays.stream(values).flatMap(v -> Arrays.stream(v.split(","))).map(String::strip).collect(Collectors.toSet());
		}
		return includes.contains(name);
	}

	/** {@code api_offset_and_limit}: limit 1..100 (default 25); offset, else from {@code page}. */
	long[] offsetAndLimit() {
		Long offset = null;
		String o = param("offset");
		if (o != null && !o.isBlank()) {
			offset = Math.max(0, rubyToI(o));
		}
		long limit = rubyToI(param("limit"));
		if (limit < 1) {
			limit = 25;
		} else if (limit > 100) {
			limit = 100;
		}
		String page = param("page");
		if (offset == null && page != null && !page.isBlank()) {
			offset = Math.max(0, (rubyToI(page) - 1) * limit);
		}
		return new long[] { offset == null ? 0 : offset, limit };
	}

	/** Ruby's {@code String#to_i}: the leading integer, else 0. */
	static long rubyToI(String s) {
		if (s == null) {
			return 0;
		}
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\A\\s*([-+]?\\d+)").matcher(s);
		if (!m.find()) {
			return 0;
		}
		try {
			return Long.parseLong(m.group(1).replace("+", ""));
		} catch (NumberFormatException e) {
			return m.group(1).startsWith("-") ? Long.MIN_VALUE : Long.MAX_VALUE;
		}
	}

	/** {@code api_meta}: the counts after the array, unless {@code nometa} or {@code X-Redmine-Nometa}. */
	void meta(JsonObjectBuilder root, long total, Long offset, Long limit) {
		String nometa = param("nometa");
		if ((nometa != null && !nometa.isBlank()) || req.getHeader("X-Redmine-Nometa") != null) {
			return;
		}
		root.add("total_count", total);
		if (offset != null) {
			root.add("offset", offset);
		}
		if (limit != null) {
			root.add("limit", limit);
		}
	}

	/** Writes the answer (JSONP when {@code jsonp_enabled} and a callback is given). */
	void ok(JsonObject body) throws IOException {
		write(200, body);
	}

	void write(int status, JsonObject body) throws IOException {
		String json = body.toString();
		String callback = Optional.ofNullable(param("callback")).orElse(param("jsonp"));
		res.setStatus(status);
		res.setCharacterEncoding("UTF-8");
		if (callback != null && app.settings().getInt("jsonp_enabled", 0) == 1) {
			String name = callback.replaceAll("[^a-zA-Z0-9_.]", "");
			if (!name.isEmpty()) {
				res.setContentType("application/javascript");
				res.getWriter().write(name + "(" + json + ")");
				return;
			}
		}
		res.setContentType("application/json");
		res.getWriter().write(json);
	}

	// ---- lookups ---------------------------------------------------------------------------

	/** Redmine's {@code find_project} and {@code authorize}: 404 when unknown, 403 without the permission. */
	Project project(String key, String permission) {
		Project p = new ProjectRepository(db()).find(key).orElseThrow(RestStatus::notFound);
		if (!access.allowedTo(permission, p.id())) {
			throw RestStatus.forbidden();
		}
		return p;
	}

	/** {@code Principal#name}: a user's "Firstname Lastname" (or login), a group's name. */
	String name(Long principalId) {
		if (principalId == null) {
			return null;
		}
		return names.computeIfAbsent(principalId, id -> db().queryOne(PreparedSql.of(
				"select type, firstname, lastname, login from users where id = ?", id), r -> principalName(r.getString("type"),
						r.getString("firstname"), r.getString("lastname"), r.getString("login")))).orElse(null);
	}

	static String principalName(String type, String firstname, String lastname, String login) {
		if (!"User".equals(type)) {
			return lastname == null ? "" : lastname;
		}
		String n = ((firstname == null ? "" : firstname) + " " + (lastname == null ? "" : lastname)).strip();
		return n.isEmpty() ? (login == null ? "" : login) : n;
	}

	/** {"id": .., "name": ..} of a principal, or nothing when it does not exist. */
	void principal(JsonObjectBuilder b, String key, Long id) {
		String n = name(id);
		if (n != null) {
			b.add(key, idName(id, n));
		}
	}

	// ---- JSON shapes -----------------------------------------------------------------------

	static JsonObjectBuilder idName(long id, String name) {
		return Json.createObjectBuilder().add("id", id).add("name", name == null ? "" : name);
	}

	static void text(JsonObjectBuilder b, String key, String value) {
		if (value == null) {
			b.addNull(key);
		} else {
			b.add(key, value);
		}
	}

	/** {@code Time#xmlschema(0)} in UTC: "2026-11-27T13:49:53Z". */
	static void time(JsonObjectBuilder b, String key, Instant t) {
		if (t == null) {
			b.addNull(key);
		} else {
			b.add(key, t.truncatedTo(ChronoUnit.SECONDS).toString());
		}
	}

	static void date(JsonObjectBuilder b, String key, LocalDate d) {
		if (d == null) {
			b.addNull(key);
		} else {
			b.add(key, d.toString());
		}
	}

	static void integer(JsonObjectBuilder b, String key, Integer v) {
		if (v == null) {
			b.addNull(key);
		} else {
			b.add(key, v);
		}
	}

	/** A Float as Ruby's {@code to_json} writes it: "1.5", "2.0" (never an exponent for hours). */
	static JsonValue rubyFloat(double d) {
		String plain = new BigDecimal(Double.toString(d)).toPlainString();
		if (!plain.contains(".")) {
			plain += ".0";
		}
		return Json.createValue(new BigDecimal(plain));
	}

	static void decimal(JsonObjectBuilder b, String key, Double v) {
		if (v == null) {
			b.addNull(key);
		} else {
			b.add(key, rubyFloat(v));
		}
	}

	/** A FLOAT column or a SUM of one, as the database gives it (text protocol, like mysql2). */
	static Double floatColumn(String text) {
		return text == null ? null : Double.valueOf(text);
	}

	/**
	 * {@code render_api_custom_values}: the visible custom fields with their stored values (the
	 * first one for a single-value field, null when there is none; the non-blank ones of a
	 * multiple field). Nothing when no field is visible.
	 */
	void customFields(JsonObjectBuilder b, String customizedType, long customizedId, List<CustomField> fields,
			Predicate<CustomField> visible) {
		List<CustomField> shown = fields.stream().filter(visible).toList();
		if (shown.isEmpty()) {
			return;
		}
		Map<Long, List<String>> stored = new LinkedHashMap<>();
		db().queryList(PreparedSql.of("select custom_field_id, `value` from custom_values where customized_type = ? and customized_id = ?"
				+ " order by id", customizedType, customizedId), r -> stored.computeIfAbsent(r.getLong(1), k -> new ArrayList<>())
						.add(r.getString(2)));
		JsonArrayBuilder a = Json.createArrayBuilder();
		for (CustomField cf : shown) {
			JsonObjectBuilder o = Json.createObjectBuilder().add("id", cf.id()).add("name", cf.name());
			List<String> values = stored.getOrDefault(cf.id(), List.of());
			if (cf.multiple()) {
				o.add("multiple", true);
				JsonArrayBuilder v = Json.createArrayBuilder();
				values.stream().filter(x -> x != null && !x.isBlank()).forEach(v::add);
				o.add("value", v);
			} else {
				text(o, "value", values.isEmpty() ? null : values.get(0));
			}
			a.add(o);
		}
		b.add("custom_fields", a);
	}

	/** {@code request.base_url} and the context path: "http://host:3000". */
	String baseUrl() {
		String scheme = req.getScheme();
		int port = req.getServerPort();
		boolean defaultPort = ("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443) || port <= 0;
		return scheme + "://" + req.getServerName() + (defaultPort ? "" : ":" + port) + req.getContextPath();
	}

	/** Rails' path segment escaping (keeps {@code A-Za-z0-9 - . _ ~ ! $ & ' ( ) * + , ; = : @}). */
	static String escapeSegment(String s) {
		StringBuilder out = new StringBuilder();
		for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
			int c = b & 0xff;
			if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || "-._~!$&'()*+,;=:@".indexOf(c) >= 0) {
				out.append((char) c);
			} else {
				out.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
						.append(Character.toUpperCase(Character.forDigit(c & 0xf, 16)));
			}
		}
		return out.toString();
	}

	/** An attachment row read by {@link #ATTACHMENT_COLUMNS}. */
	record AttachmentRow(long id, String filename, long filesize, String contentType, String description, Long authorId,
			Instant createdOn, String containerType, Long containerId) {
	}

	static final String ATTACHMENT_COLUMNS = "a.id, a.filename, a.filesize, a.content_type, a.description, a.author_id, a.created_on,"
			+ " a.container_type, a.container_id";

	static AttachmentRow attachmentRow(org.tamacat.sql.Row r) throws java.sql.SQLException {
		return new AttachmentRow(r.getLong("id"), r.getString("filename"), r.getLong("filesize"), r.getString("content_type"),
				r.getString("description"), r.getNullableLong("author_id"), r.getInstant("created_on"), r.getString("container_type"),
				r.getNullableLong("container_id"));
	}

	/** The attachments of a container ({@code has_many :attachments}: created_on, id). */
	List<AttachmentRow> attachments(String containerType, long containerId) {
		return db().queryList(PreparedSql.of("select " + ATTACHMENT_COLUMNS + " from attachments a where a.container_type = ?"
				+ " and a.container_id = ? order by a.created_on, a.id", containerType, containerId), Rest::attachmentRow);
	}

	/** {@code render_api_attachment_attributes}. */
	JsonObjectBuilder attachment(AttachmentRow a) {
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", a.id()).add("filename", a.filename()).add("filesize", a.filesize());
		text(o, "content_type", a.contentType());
		text(o, "description", a.description());
		o.add("content_url", baseUrl() + "/attachments/download/" + a.id() + "/" + escapeSegment(a.filename()));
		if (Thumbnails.thumbnailable(a.filename())) {
			o.add("thumbnail_url", baseUrl() + "/attachments/thumbnail/" + a.id());
		}
		principal(o, "author", a.authorId());
		time(o, "created_on", a.createdOn());
		return o;
	}

	JsonArrayBuilder attachmentArray(List<AttachmentRow> rows) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		rows.forEach(r -> a.add(attachment(r)));
		return a;
	}
}
