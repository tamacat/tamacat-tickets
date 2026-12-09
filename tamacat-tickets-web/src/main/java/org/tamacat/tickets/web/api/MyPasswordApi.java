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

import org.tamacat.tickets.user.PasswordService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.web.WebSession;

/**
 * The signed-in user's password (Redmine: {@code /my/password}).
 * <pre>
 * GET  /api/my/password   {"minLength":8,"requiredCharClasses":["digits"],"mustChange":true,"allowed":true}
 * POST /api/my/password   {"password":"current","newPassword":"...","newPasswordConfirmation":"..."}
 *                         200 {"csrfToken":"..."}; 400 field errors
 * </pre>
 * After a change the session gets a new id and CSRF token (Redmine renews its session token).
 */
@WebServlet(urlPatterns = "/api/my/password")
public class MyPasswordApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		PasswordService.Rules rules = app().passwords().rules();
		JsonArrayBuilder classes = Json.createArrayBuilder();
		rules.requiredCharClasses().forEach(classes::add);
		ApiSupport.ok(res, Json.createObjectBuilder()
				.add("minLength", rules.minLength())
				.add("requiredCharClasses", classes)
				.add("mustChange", app().passwords().mustChange(user))
				.add("allowed", user.changePasswordAllowed())
				.build());
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		JsonObject body = ApiSupport.readObject(req);
		org.tamacat.tickets.audit.AuditEvents.add(org.tamacat.tickets.audit.AuditLog.AUTH, "password.change", "user", user.id(), null);
		app().passwords().change(user.id(), ApiSupport.str(body, "password"), ApiSupport.str(body, "newPassword"),
				ApiSupport.str(body, "newPasswordConfirmation"), WebSession.clientIp(req));
		WebSession.login(req, user.id());
		ApiSupport.ok(res, Json.createObjectBuilder().add("csrfToken", WebSession.csrfToken(req)).build());
	}
}
