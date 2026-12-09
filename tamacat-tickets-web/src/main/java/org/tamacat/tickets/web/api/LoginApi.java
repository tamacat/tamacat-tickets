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
@WebServlet(urlPatterns = { "/api/login", "/api/login/twofa" })
public class LoginApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		JsonObject body = ApiSupport.readObject(req);
		if (req.getServletPath().equals("/api/login/twofa")) {
			twofa(req, res, body);
			return;
		}
		LoginService.Result result = app().login().authenticate(ApiSupport.str(body, "login"), ApiSupport.str(body, "password"),
				WebSession.clientIp(req));
		switch (result) {
			case LoginService.Result.Success s -> {
				UserAccount user = s.user();
				WebSession.login(req, user.id());
				boolean mustActivate = app().twofa().mustActivate(user); // start_user_session (T-305)
				WebSession.setMustActivateTwofa(req, mustActivate);
				ApiSupport.ok(res, Json.createObjectBuilder()
						.add("csrfToken", WebSession.csrfToken(req))
						.add("mustChangePassword", app().passwords().mustChange(user))
						.add("mustActivateTwofa", mustActivate)
						.build());
			}
			case LoginService.Result.TwofaRequired t -> {
				// Redmine's twofa session: 2 minutes, 3 tries; signed in only after the code
				WebSession.startTwofa(req, t.user().id(), app().clock().instant());
				ApiSupport.ok(res, Json.createObjectBuilder().add("twofa", true).add("csrfToken", WebSession.csrfToken(req)).build());
			}
			case LoginService.Result.Failure f -> {
				var registered = "error.login.pending".equals(f.messageKey())
						? app().users().findByLogin(ApiSupport.str(body, "login")) : java.util.Optional.<UserAccount>empty();
				if (registered.isPresent()) {
					AccountApi.pending(req, res, registered.get().id(), HttpServletResponse.SC_UNAUTHORIZED); // T-304: account_pending
				} else {
					ApiSupport.error(res, HttpServletResponse.SC_UNAUTHORIZED, f.messageKey());
				}
			}
		}
	}

	/**
	 * {@code POST /api/login/twofa} {"code": "123456"}: the second step. 401
	 * {@code error.twofa.invalid} (try again), {@code error.twofa.expired} or
	 * {@code error.twofa.tooManyTries} (sign in again).
	 */
	private void twofa(HttpServletRequest req, HttpServletResponse res, JsonObject body) throws IOException {
		java.time.Instant now = app().clock().instant();
		Long userId = WebSession.twofaUser(req, now);
		if (userId == null) {
			ApiSupport.error(res, HttpServletResponse.SC_UNAUTHORIZED, "error.twofa.expired");
			return;
		}
		UserAccount user = app().users().findById(userId).orElse(null);
		if (user == null || !user.active()) {
			WebSession.endTwofa(req);
			ApiSupport.error(res, HttpServletResponse.SC_UNAUTHORIZED, "error.twofa.expired");
			return;
		}
		// a backup code used is notified (sender: the anonymous user, no address: as Redmine)
		if (app().twofa().verify(userId, ApiSupport.str(body, "code"), null, null)) {
			WebSession.endTwofa(req);
			app().login().twofaSucceeded(user, WebSession.clientIp(req));
			WebSession.login(req, user.id());
			ApiSupport.ok(res, Json.createObjectBuilder()
					.add("csrfToken", WebSession.csrfToken(req))
					.add("mustChangePassword", app().passwords().mustChange(user))
					.build());
			return;
		}
		if (WebSession.twofaFailed(req) >= 3) {
			WebSession.endTwofa(req);
			ApiSupport.error(res, HttpServletResponse.SC_UNAUTHORIZED, "error.twofa.tooManyTries");
			return;
		}
		ApiSupport.error(res, HttpServletResponse.SC_UNAUTHORIZED, "error.twofa.invalid");
	}
}
