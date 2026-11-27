/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.user.LoginService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.web.WebSession;

/**
 * {@code POST /api/login} {@code {"login":"...","password":"..."}} (public, CSRF token of the
 * anonymous session required).
 * <pre>
 * 200 {"csrfToken":"...","mustChangePassword":false}   new session id and CSRF token
 * 401 {"error":"error.login.invalid"}                  or .locked / .pending / .tooManyAttempts / ...
 * </pre>
 * Works in read-only mode (only {@code last_login_on} is not updated).
 */
@WebServlet(urlPatterns = "/api/login")
public class LoginApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		JsonObject body = ApiSupport.readObject(req);
		LoginService.Result result = app().login().authenticate(ApiSupport.str(body, "login"), ApiSupport.str(body, "password"),
				WebSession.clientIp(req));
		switch (result) {
			case LoginService.Result.Success s -> {
				UserAccount user = s.user();
				WebSession.login(req, user.id());
				ApiSupport.ok(res, Json.createObjectBuilder()
						.add("csrfToken", WebSession.csrfToken(req))
						.add("mustChangePassword", app().passwords().mustChange(user))
						.build());
			}
			case LoginService.Result.Failure f -> ApiSupport.error(res, HttpServletResponse.SC_UNAUTHORIZED, f.messageKey());
		}
	}
}
