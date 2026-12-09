/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.user.TwofaService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.web.WebSession;

/**
 * The signed-in user's two-factor authentication (T-305), Redmine's {@code /my/twofa/...}:
 * <pre>
 * GET  /api/my/twofa                    {"enabled","active","scheme","hasBackupCodes","mustActivate","sudo"}
 * POST /api/my/twofa/activate/init      {"password"}  a new key: {"key","uri"}     (activate_init)
 * POST /api/my/twofa/activate           {"code"}      on with a TOTP code          (activate)
 * POST /api/my/twofa/deactivate         {"code","password"}  off with a TOTP or backup code
 * POST /api/my/twofa/backup_codes       {"code","password"}  new backup codes: {"codes","previous"}
 * </pre>
 * All need the {@code twofa} setting on (403 otherwise, Redmine's {@code require_active_twofa})
 * and, but turning it on, sudo mode. A wrong code is 400 {@code code: error.twofa.invalid}.
 */
@WebServlet(urlPatterns = { "/api/my/twofa", "/api/my/twofa/*" })
public class MyTwofaApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	private TwofaService twofa() {
		TwofaService t = app().twofa();
		if (!t.enabled()) {
			throw new ForbiddenException();
		}
		return t;
	}

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		if (req.getPathInfo() != null && !req.getPathInfo().equals("/")) {
			throw new NotFoundException(req.getRequestURI());
		}
		TwofaService t = app().twofa();
		JsonObjectBuilder b = Json.createObjectBuilder()
				.add("enabled", t.enabled())
				.add("active", user.twofaActive())
				.add("hasBackupCodes", user.twofaActive() && t.hasBackupCodes(user.id()))
				.add("mustActivate", t.enabled() && t.mustActivate(user))
				.add("sudo", WebSession.sudoActive(req, app().clock().instant()));
		if (user.twofaActive()) {
			b.add("scheme", user.twofaScheme());
		}
		ApiSupport.ok(res, b.build());
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		JsonObject body = ApiSupport.readObject(req);
		String path = req.getPathInfo() == null ? "" : req.getPathInfo();
		String ip = WebSession.clientIp(req);
		String password = body.containsKey("password") && !body.isNull("password") ? body.getString("password") : null;
		// "twofa.activate.init", "twofa.activate", "twofa.deactivate", "twofa.backup_codes": the result is the request's
		org.tamacat.tickets.audit.AuditEvents.add(org.tamacat.tickets.audit.AuditLog.AUTH, "twofa" + path.replace('/', '.'), "user", user.id(), null);
		switch (path) {
		case "/activate/init" -> {
			TwofaService t = twofa();
			if (!sudo(req, res, user, password)) {
				return;
			}
			TwofaService.Pairing p = t.initPairing(user.id()).orElseThrow(() -> ValidationException.of("base", "error.twofa.alreadySetUp"));
			ApiSupport.ok(res, Json.createObjectBuilder().add("key", p.key()).add("uri", p.uri()).build());
		}
		case "/activate" -> {
			TwofaService t = twofa();
			if (!t.confirmPairing(user.id(), ApiSupport.str(body, "code"), ip)) {
				throw ValidationException.of("code", "error.twofa.invalid");
			}
			// Redmine renews the session token (the pairing removed the user's session tokens)
			WebSession.login(req, user.id());
			WebSession.setMustActivateTwofa(req, false);
			ApiSupport.ok(res, Json.createObjectBuilder().add("csrfToken", WebSession.csrfToken(req)).build());
		}
		case "/deactivate" -> {
			TwofaService t = twofa();
			if (!sudo(req, res, user, password)) {
				return;
			}
			if (!t.deactivate(user.id(), ApiSupport.str(body, "code"), ip)) {
				throw ValidationException.of("code", "error.twofa.invalid");
			}
			ApiSupport.ok(res, Json.createObjectBuilder().build());
		}
		case "/backup_codes" -> {
			TwofaService t = twofa();
			if (!sudo(req, res, user, password)) {
				return;
			}
			TwofaService.BackupCodes codes = t.generateBackupCodes(user.id(), ApiSupport.str(body, "code"), ip)
					.orElseThrow(() -> ValidationException.of("code", "error.twofa.invalid"));
			JsonArrayBuilder list = Json.createArrayBuilder();
			codes.codes().forEach(list::add);
			JsonObjectBuilder b = Json.createObjectBuilder().add("codes", list);
			if (codes.previous() != null) {
				b.add("previous", codes.previous().toString());
			}
			ApiSupport.ok(res, b.build());
		}
		default -> throw new NotFoundException(req.getRequestURI());
		}
	}
}
