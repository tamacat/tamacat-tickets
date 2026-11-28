/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.issue.RailsTimeZones;
import org.tamacat.tickets.user.AccountService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.web.WebSession;

/**
 * My account (T-111), Redmine's {@code /my/account}:
 * <pre>
 * GET  /api/my/account                       the values and the choices
 * PUT  /api/my/account   {"user": {...}, "pref": {...}, "password": "..."}
 * POST /api/my/api_key   {"password": "..."}               shows the key (creates it when missing)
 * POST /api/my/api_key/reset {"password": "..."}           a new key
 * </pre>
 * The changes need Redmine's sudo mode: the password entered in the last 15 minutes (signing in
 * counts), else {@code password} in the body; without it 403 {@code error.sudoRequired}.
 */
@WebServlet(urlPatterns = { "/api/my/account", "/api/my/api_key", "/api/my/api_key/*" })
public class MyAccountApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	private AccountService service() {
		return new AccountService(app().db(), app().settings(), app().clock());
	}

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		if (!req.getServletPath().equals("/api/my/account")) {
			throw new NotFoundException(req.getRequestURI());
		}
		AccountService.Account a = service().load(user.id());
		JsonObjectBuilder b = Json.createObjectBuilder()
				.add("login", a.login())
				.add("firstname", nz(a.firstname()))
				.add("lastname", nz(a.lastname()))
				.add("mail", nz(a.mail()))
				.add("language", a.language())
				.add("mailNotification", a.mailNotification())
				.add("hideMail", a.hideMail())
				.add("timeZone", a.timeZone())
				.add("commentsSorting", a.commentsSorting())
				.add("noSelfNotified", a.noSelfNotified())
				.add("autoWatchOn", strings(a.autoWatchOn()))
				.add("hasApiKey", a.hasApiKey())
				.add("sudo", WebSession.sudoActive(req, app().clock().instant()))
				.add("timeZones", strings(RailsTimeZones.names()))
				.add("mailNotifications", strings(AccountService.MAIL_NOTIFICATIONS))
				.add("autoWatchOptions", strings(AccountService.AUTO_WATCH_ON));
		ApiSupport.addInstant(b, "createdOn", a.createdOn());
		ApiSupport.addInstant(b, "lastLoginOn", a.lastLoginOn());
		ApiSupport.ok(res, b.build());
	}

	@Override
	protected void doPut(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		if (!req.getServletPath().equals("/api/my/account")) {
			throw new NotFoundException(req.getRequestURI());
		}
		JsonObject body = ApiSupport.readObject(req);
		if (!sudo(req, res, user, body)) {
			return;
		}
		Map<String, Object> u = IssuesApi.params(body.getJsonObject("user"));
		Map<String, Object> p = IssuesApi.params(body.getJsonObject("pref"));
		service().update(user.id(), filter(u, List.of("firstname", "lastname", "mail", "language", "mail_notification")),
				filter(p, List.of("hide_mail", "time_zone", "comments_sorting", "no_self_notified", "auto_watch_on")));
		if (u.get("language") instanceof String lang && WebSession.LOCALES.contains(lang)) {
			WebSession.setLocale(req, lang);
		}
		ApiSupport.ok(res, Json.createObjectBuilder().add("ok", true).build());
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		String path = req.getServletPath() + (req.getPathInfo() == null ? "" : req.getPathInfo());
		JsonObject body = ApiSupport.readObject(req);
		if (!sudo(req, res, user, body)) {
			return;
		}
		String key = switch (path) {
		case "/api/my/api_key" -> service().apiKey(user.id());
		case "/api/my/api_key/reset" -> service().resetApiKey(user.id());
		default -> throw new NotFoundException(path);
		};
		ApiSupport.ok(res, Json.createObjectBuilder().add("apiKey", key).build());
	}

	/** require_sudo_mode: active, or the password given now; 403 error.sudoRequired otherwise. */
	private boolean sudo(HttpServletRequest req, HttpServletResponse res, UserAccount user, JsonObject body) throws IOException {
		Instant now = app().clock().instant();
		String password = body.containsKey("password") && !body.isNull("password") ? body.getString("password") : null;
		if (password != null && !password.isEmpty()) {
			if (!app().passwords().verify(user.id(), password)) {
				throw ValidationException.of("password", "error.password.wrong");
			}
			WebSession.sudo(req, now);
			return true;
		}
		if (WebSession.sudoActive(req, now)) {
			WebSession.sudo(req, now); // used: the time moves on
			return true;
		}
		ApiSupport.error(res, HttpServletResponse.SC_FORBIDDEN, "error.sudoRequired");
		return false;
	}

	private static Map<String, Object> filter(Map<String, Object> in, List<String> keys) {
		Map<String, Object> out = new LinkedHashMap<>();
		in.forEach((k, v) -> {
			if (keys.contains(k)) {
				out.put(k, v);
			}
		});
		return out;
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}

	private static JsonArrayBuilder strings(List<String> list) {
		JsonArrayBuilder a = Json.createArrayBuilder();
		list.forEach(a::add);
		return a;
	}
}
