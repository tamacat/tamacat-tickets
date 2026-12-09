/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.FilterReader;
import java.io.IOException;
import java.io.Reader;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonException;
import jakarta.json.JsonNumber;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonReader;
import jakarta.json.JsonString;
import jakarta.json.JsonStructure;
import jakarta.json.JsonValue;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** JSON reading / writing for the API servlets and filters. */
public final class ApiSupport {

	/** Upper bound of a request body. */
	static final int MAX_BODY = 64 * 1024;

	private ApiSupport() {
	}

	/** {@code {"error": "<message key>"}} with the status. */
	public static void error(HttpServletResponse res, int status, String key) throws IOException {
		write(res, status, Json.createObjectBuilder().add("error", key).build());
	}

	public static void write(HttpServletResponse res, int status, JsonStructure body) throws IOException {
		res.setStatus(status);
		res.setContentType("application/json");
		res.setCharacterEncoding("UTF-8");
		res.setHeader("Cache-Control", "no-store");
		res.getWriter().write(body.toString());
	}

	public static void ok(HttpServletResponse res, JsonStructure body) throws IOException {
		write(res, HttpServletResponse.SC_OK, body);
	}

	/** Reads a JSON object body: at most 64 KiB, {@code Content-Type: application/json}. */
	public static JsonObject readObject(HttpServletRequest req) throws IOException {
		return readObject(req, MAX_BODY);
	}

	/** A JSON object body that may be absent (DELETE): no body or a blank one is an empty object. */
	public static JsonObject readOptionalObject(HttpServletRequest req) throws IOException {
		if (req.getContentLengthLong() > 0) {
			return ApiSupport.readObject(req, 1024 * 1024);
		}
		if (req.getContentLengthLong() == 0 || req.getContentType() == null) {
			return JsonValue.EMPTY_JSON_OBJECT;
		}
		// no Content-Length (chunked): an empty body is no body
		req.setCharacterEncoding("UTF-8");
		char[] buf = new char[64 * 1024];
		int n = 0;
		int r;
		java.io.Reader in = req.getReader();
		while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) {
			n += r;
		}
		String text = new String(buf, 0, n);
		if (text.isBlank()) {
			return JsonValue.EMPTY_JSON_OBJECT;
		}
		try (jakarta.json.JsonReader jr = Json.createReader(new java.io.StringReader(text))) {
			return jr.readObject();
		} catch (jakarta.json.JsonException | IllegalStateException e) {
			throw new BadRequestException("invalid JSON");
		}
	}

	/** Reads a JSON object body of at most {@code max} characters. */
	public static JsonObject readObject(HttpServletRequest req, long max) throws IOException {
		if (req.getContentLengthLong() > max) {
			throw new BadRequestException("body too large");
		}
		String ct = req.getContentType();
		if (ct == null || !ct.toLowerCase(Locale.ROOT).startsWith("application/json")) {
			throw new BadRequestException("content type must be application/json");
		}
		req.setCharacterEncoding("UTF-8");
		try (Reader r = new LimitedReader(req.getReader(), max); JsonReader jr = Json.createReader(r)) {
			return jr.readObject();
		} catch (JsonException | IllegalStateException e) {
			throw new BadRequestException("invalid JSON");
		}
	}

	// ---- field access ----

	public static String str(JsonObject o, String key) {
		JsonValue v = o.get(key);
		return v instanceof JsonString s ? s.getString() : null;
	}

	public static boolean bool(JsonObject o, String key, boolean def) {
		JsonValue v = o.get(key);
		return v == JsonValue.TRUE ? true : v == JsonValue.FALSE ? false : def;
	}

	public static long longValue(JsonObject o, String key) {
		JsonValue v = o.get(key);
		if (v instanceof JsonNumber n && n.isIntegral()) {
			return n.longValueExact();
		}
		throw new BadRequestException(key + " must be an integer");
	}

	// ---- representations ----

	public static JsonObject fieldErrors(Map<String, String> errors) {
		JsonObjectBuilder f = Json.createObjectBuilder();
		errors.forEach(f::add);
		return Json.createObjectBuilder().add("error", "error.validation").add("fields", f).build();
	}

	public static void addNullable(JsonObjectBuilder b, String key, String value) {
		if (value == null) {
			b.addNull(key);
		} else {
			b.add(key, value);
		}
	}

	/** {"enabled", "size"}: whether the attachment lists show thumbnails, and their size (T-211). */
	public static jakarta.json.JsonObject thumbnails(org.tamacat.tickets.attachment.Thumbnails t) {
		return jakarta.json.Json.createObjectBuilder().add("enabled", t.enabled()).add("size", t.defaultSize()).build();
	}

	/**
	 * A CSV download ({@code text/csv; header=present}, as Redmine): the file name of the query
	 * ({@code filename_for_export}: the query's name with only word characters, else the default).
	 */
	public static void csv(HttpServletResponse res, byte[] body, String queryName, String defaultName, java.nio.charset.Charset charset)
			throws IOException {
		String name = queryName == null || queryName.isBlank() ? defaultName : queryName.strip().replaceAll("[^\\w]+", "_");
		if (name.isBlank() || name.replace("_", "").isEmpty()) {
			name = defaultName;
		}
		res.setStatus(HttpServletResponse.SC_OK);
		res.setContentType("text/csv; header=present; charset=" + (charset.name().equals("windows-31j") ? "Shift_JIS" : charset.name()));
		String file = name + ".csv";
		res.setHeader("Content-Disposition", "attachment; filename=\"" + file.replaceAll("[^\\x20-\\x7e]", "_").replace("\"", "_")
				+ "\"; filename*=UTF-8''" + java.net.URLEncoder.encode(file, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20"));
		res.setContentLength(body.length);
		res.getOutputStream().write(body);
	}

	/** UTC, ISO 8601 (as Redmine's REST API: seconds and "Z"). */
	public static void addInstant(JsonObjectBuilder b, String key, Instant value) {
		if (value == null) {
			b.addNull(key);
		} else {
			b.add(key, value.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString());
		}
	}

	/** Stops reading after {@code max} characters. */
	private static final class LimitedReader extends FilterReader {
		private long remaining;

		LimitedReader(Reader in, long max) {
			super(in);
			this.remaining = max;
		}

		@Override
		public int read() throws IOException {
			if (remaining-- <= 0) {
				throw new BadRequestException("body too large");
			}
			return super.read();
		}

		@Override
		public int read(char[] cbuf, int off, int len) throws IOException {
			if (remaining <= 0) {
				throw new BadRequestException("body too large");
			}
			int n = super.read(cbuf, off, (int) Math.min(len, remaining));
			if (n > 0) {
				remaining -= n;
			}
			return n;
		}
	}
}
