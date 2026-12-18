/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.audit.AuditEvents;
import org.tamacat.tickets.audit.AuditLog;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.user.PasskeyService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;
import org.tamacat.tickets.web.WebSession;

/**
 * The signed-in user's passkeys (T-403; tamacat-tickets only, Redmine has none):
 * <pre>
 * GET    /api/my/passkeys            {"enabled","sudo","passkeys":[{"id","name","synced","createdAt","lastUsedAt"}]}
 * POST   /api/my/passkeys/options    {"password"}  creation options for navigator.credentials.create (sudo mode)
 * POST   /api/my/passkeys            {"name","credential"}  the authenticator's response: 201 the passkey
 * PUT    /api/my/passkeys/{id}       {"name"}  rename
 * DELETE /api/my/passkeys/{id}       {"password"}  (sudo mode)
 * </pre>
 * 409 {@code error.passkey.disabled} when passkeys are off. A user with a passkey is asked for it
 * (or the authenticator app's code) after the password.
 */
@WebServlet(urlPatterns = { "/api/my/passkeys", "/api/my/passkeys/*" })
public class MyPasskeysApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		if (req.getPathInfo() != null && !req.getPathInfo().equals("/")) {
			throw new NotFoundException(req.getRequestURI());
		}
		PasskeyService p = app().passkeys();
		JsonArrayBuilder list = Json.createArrayBuilder();
		if (p.enabled()) {
			p.list(user.id()).forEach(k -> list.add(PasskeyJson.passkey(k)));
		}
		ApiSupport.ok(res, Json.createObjectBuilder()
				.add("enabled", p.enabled())
				.add("sudo", WebSession.sudoActive(req, app().clock().instant()))
				.add("passkeys", list)
				.build());
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		JsonObject body = ApiSupport.readObject(req);
		String path = req.getPathInfo() == null ? "/" : req.getPathInfo();
		PasskeyService p = app().passkeys();
		switch (path) {
			case "/options" -> {
				p.relyingParty(); // 409 when off, before the password is asked
				if (!sudo(req, res, user, password(body))) {
					return;
				}
				PasskeyService.CreationOptions o = p.startRegistration(user);
				WebSession.setChallenge(req, WebSession.Ceremony.REGISTER, o.challenge());
				ApiSupport.ok(res, PasskeyJson.creationOptions(p.relyingParty(), user, UserNames.of(app().db()), o));
			}
			case "/" -> {
				byte[] challenge = WebSession.takeChallenge(req, WebSession.Ceremony.REGISTER);
				if (challenge == null) {
					throw ValidationException.of("credential", "error.passkey.expired");
				}
				JsonObject credential = body.get("credential") instanceof JsonObject c ? c : null;
				PasskeyJson.Registration r = PasskeyJson.registration(credential);
				PasskeyService.Passkey k = p.finishRegistration(user, challenge, ApiSupport.str(body, "name"), r.clientDataJson(),
						r.attestationObject(), r.transports());
				AuditEvents.add(AuditLog.AUTH, "passkey.add", "user", user.id(), java.util.Map.of("passkey", k.id(), "name", k.name()));
				ApiSupport.write(res, HttpServletResponse.SC_CREATED, PasskeyJson.passkey(k).build());
			}
			default -> throw new NotFoundException(req.getRequestURI());
		}
	}

	@Override
	protected void doPut(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		long id = passkeyId(req);
		String name = ApiSupport.str(ApiSupport.readObject(req), "name");
		app().passkeys().rename(user, id, name);
		AuditEvents.add(AuditLog.AUTH, "passkey.rename", "user", user.id(), java.util.Map.of("passkey", id));
		ApiSupport.ok(res, Json.createObjectBuilder().build());
	}

	@Override
	protected void doDelete(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		long id = passkeyId(req);
		PasskeyService p = app().passkeys();
		p.relyingParty();
		if (!sudo(req, res, user, password(ApiSupport.readOptionalObject(req)))) {
			return;
		}
		p.delete(user, id);
		AuditEvents.add(AuditLog.AUTH, "passkey.delete", "user", user.id(), java.util.Map.of("passkey", id));
		ApiSupport.ok(res, Json.createObjectBuilder().build());
	}

	private static long passkeyId(HttpServletRequest req) {
		String[] s = segments(req);
		if (s.length != 1) {
			throw new NotFoundException(req.getRequestURI());
		}
		return id(s[0]);
	}

	private static String password(JsonObject body) {
		return body.containsKey("password") && !body.isNull("password") ? ApiSupport.str(body, "password") : null;
	}
}
