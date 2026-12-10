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
 * <p>
 * Passkeys (T-403):
 * <pre>
 * POST /api/login/passkey/options          {}  200 request options (any discoverable passkey of this site)
 * POST /api/login/passkey                  {credential}  as /api/login; 401 error.passkey.failed
 * POST /api/login/twofa/passkey/options    {}  200 request options (the user's passkeys); 401 error.twofa.expired
 * POST /api/login/twofa/passkey            {credential}  as /api/login/twofa
 * </pre>
 * After the password, the second step is asked when the user has Redmine's two-factor
 * authentication or a passkey: {@code {"twofa":true,"totp":..,"passkey":..}} tells which can be used.
 */
@WebServlet(urlPatterns = { "/api/login", "/api/login/twofa", "/api/login/passkey", "/api/login/passkey/options",
		"/api/login/twofa/passkey", "/api/login/twofa/passkey/options" })
public class LoginApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		JsonObject body = ApiSupport.readObject(req);
		switch (req.getServletPath()) {
			case "/api/login/twofa" -> {
				twofa(req, res, body);
				return;
			}
			case "/api/login/passkey/options" -> {
				var o = app().passkeys().startLogin();
				WebSession.setChallenge(req, WebSession.Ceremony.LOGIN, o.challenge());
				ApiSupport.ok(res, PasskeyJson.requestOptions(app().passkeys().relyingParty(), o, true));
				return;
			}
			case "/api/login/passkey" -> {
				passkey(req, res, body);
				return;
			}
			case "/api/login/twofa/passkey/options" -> {
				UserAccount user = twofaUser(req, res);
				if (user != null) {
					var o = app().passkeys().startSecondStep(user.id());
					WebSession.setChallenge(req, WebSession.Ceremony.SECOND_STEP, o.challenge());
					ApiSupport.ok(res, PasskeyJson.requestOptions(app().passkeys().relyingParty(), o, false));
				}
				return;
			}
			case "/api/login/twofa/passkey" -> {
				UserAccount user = twofaUser(req, res);
				if (user != null) {
					byte[] challenge = WebSession.takeChallenge(req, WebSession.Ceremony.SECOND_STEP);
					secondStep(req, res, user, "passkey", challenge != null
							&& app().passkeys().verifySecondStep(user, challenge, PasskeyJson.assertion(body)));
				}
				return;
			}
			default -> {
			}
		}
		LoginService.Result result = app().login().authenticate(ApiSupport.str(body, "login"), ApiSupport.str(body, "password"),
				WebSession.clientIp(req));
		switch (result) {
			case LoginService.Result.Success s when app().passkeys().secondStep(s.user()) -> secondStepRequired(req, res, s.user());
			case LoginService.Result.Success s -> signedIn(req, res, s.user(), null);
			case LoginService.Result.TwofaRequired t -> secondStepRequired(req, res, t.user());
			case LoginService.Result.RegistrationRequired r -> {
				// onthefly_creation_failed (T-404): the registration form, with the login and source kept in the session
				var a = r.attributes();
				WebSession.setAuthSourceRegistration(req, new WebSession.AuthSourceRegistration(a.authSourceId(), a.login(), a.firstname(),
						a.lastname(), a.mail()));
				ApiSupport.write(res, HttpServletResponse.SC_CONFLICT, Json.createObjectBuilder()
						.add("error", "error.login.registrationRequired").add("registration", true).build());
			}
			case LoginService.Result.Failure f -> {
				// the login given, not the password; the reason (wrong password, locked, ...) in the detail
				org.tamacat.tickets.audit.AuditEvents.add(new org.tamacat.tickets.audit.AuditLog.Event(org.tamacat.tickets.audit.AuditLog.AUTH, "login", null, null,
						java.util.Map.of("reason", f.messageKey())), org.tamacat.tickets.audit.AuditLog.Result.FAILURE, null, ApiSupport.str(body, "login"));
				failed(req, res, f.messageKey(), "error.login.pending".equals(f.messageKey())
						? app().users().findByLogin(ApiSupport.str(body, "login")).orElse(null) : null);
			}
		}
	}

	/** Signed in (the password, a passkey alone, or the second step). */
	private void signedIn(HttpServletRequest req, HttpServletResponse res, UserAccount user, String method) throws IOException {
		WebSession.login(req, user.id());
		if (method == null || method.equals("passkey")) {
			org.tamacat.tickets.audit.AuditEvents.add(new org.tamacat.tickets.audit.AuditLog.Event(org.tamacat.tickets.audit.AuditLog.AUTH,
					"login", "user", String.valueOf(user.id()), method == null ? null : java.util.Map.of("method", method)),
					org.tamacat.tickets.audit.AuditLog.Result.SUCCESS, user.id(), user.login());
		}
		boolean mustActivate = app().twofa().mustActivate(user); // start_user_session (T-305)
		WebSession.setMustActivateTwofa(req, mustActivate);
		ApiSupport.ok(res, Json.createObjectBuilder()
				.add("csrfToken", WebSession.csrfToken(req))
				.add("mustChangePassword", app().passwords().mustChange(user))
				.add("mustActivateTwofa", mustActivate)
				.build());
	}

	private void failed(HttpServletRequest req, HttpServletResponse res, String messageKey, UserAccount registered) throws IOException {
		if (registered != null) {
			AccountApi.pending(req, res, registered.id(), HttpServletResponse.SC_UNAUTHORIZED); // T-304: account_pending
		} else {
			ApiSupport.error(res, HttpServletResponse.SC_UNAUTHORIZED, messageKey);
		}
	}

	/** The password was right; the code of the authenticator app or a passkey is asked. */
	private void secondStepRequired(HttpServletRequest req, HttpServletResponse res, UserAccount user) throws IOException {
		// Redmine's twofa session: 2 minutes, 3 tries; signed in only after the second step
		WebSession.startTwofa(req, user.id(), app().clock().instant());
		// the password was right: the second step is audited as "login.twofa"
		org.tamacat.tickets.audit.AuditEvents.add(new org.tamacat.tickets.audit.AuditLog.Event(org.tamacat.tickets.audit.AuditLog.AUTH, "login", "user", String.valueOf(user.id()),
				java.util.Map.of("twofa", "required")), org.tamacat.tickets.audit.AuditLog.Result.SUCCESS, user.id(), user.login());
		ApiSupport.ok(res, Json.createObjectBuilder().add("twofa", true)
				.add("totp", user.twofaActive())
				.add("passkey", app().passkeys().secondStep(user))
				.add("csrfToken", WebSession.csrfToken(req)).build());
	}

	/** Sign-in with a passkey alone. */
	private void passkey(HttpServletRequest req, HttpServletResponse res, JsonObject body) throws IOException {
		byte[] challenge = WebSession.takeChallenge(req, WebSession.Ceremony.LOGIN);
		if (challenge == null) {
			ApiSupport.error(res, HttpServletResponse.SC_UNAUTHORIZED, "error.passkey.failed");
			return;
		}
		switch (app().passkeys().login(challenge, PasskeyJson.assertion(body), WebSession.clientIp(req))) {
			case org.tamacat.tickets.user.PasskeyService.LoginResult.Success s -> signedIn(req, res, s.user(), "passkey");
			case org.tamacat.tickets.user.PasskeyService.LoginResult.Failure f -> {
				org.tamacat.tickets.audit.AuditEvents.add(new org.tamacat.tickets.audit.AuditLog.Event(org.tamacat.tickets.audit.AuditLog.AUTH, "login",
						f.userId() == null ? null : "user", f.userId() == null ? null : String.valueOf(f.userId()),
						java.util.Map.of("method", "passkey", "reason", f.reason())), org.tamacat.tickets.audit.AuditLog.Result.FAILURE, f.userId(), f.login());
				failed(req, res, f.messageKey(), "error.login.pending".equals(f.messageKey())
						? app().users().findById(f.userId()).orElse(null) : null);
			}
		}
	}

	/** The user of the pending second step; null after answering 401 (expired). */
	private UserAccount twofaUser(HttpServletRequest req, HttpServletResponse res) throws IOException {
		Long userId = WebSession.twofaUser(req, app().clock().instant());
		UserAccount user = userId == null ? null : app().users().findById(userId).orElse(null);
		if (user == null || !user.active()) {
			WebSession.endTwofa(req);
			ApiSupport.error(res, HttpServletResponse.SC_UNAUTHORIZED, "error.twofa.expired");
			return null;
		}
		return user;
	}

	/**
	 * {@code POST /api/login/twofa} {"code": "123456"}: the second step. 401
	 * {@code error.twofa.invalid} (try again), {@code error.twofa.expired} or
	 * {@code error.twofa.tooManyTries} (sign in again).
	 */
	private void twofa(HttpServletRequest req, HttpServletResponse res, JsonObject body) throws IOException {
		UserAccount user = twofaUser(req, res);
		if (user != null) {
			// a backup code used is notified (sender: the anonymous user, no address: as Redmine)
			secondStep(req, res, user, null, user.twofaActive() && app().twofa().verify(user.id(), ApiSupport.str(body, "code"), null, null));
		}
	}

	/** The outcome of the second step (a code or a passkey): three tries. */
	private void secondStep(HttpServletRequest req, HttpServletResponse res, UserAccount user, String method, boolean verified)
			throws IOException {
		org.tamacat.tickets.audit.AuditEvents.add(new org.tamacat.tickets.audit.AuditLog.Event(org.tamacat.tickets.audit.AuditLog.AUTH,
				"login.twofa", "user", String.valueOf(user.id()), method == null ? null : java.util.Map.of("method", method)),
				verified ? org.tamacat.tickets.audit.AuditLog.Result.SUCCESS : org.tamacat.tickets.audit.AuditLog.Result.FAILURE, user.id(), user.login());
		if (verified) {
			WebSession.endTwofa(req);
			app().login().twofaSucceeded(user, WebSession.clientIp(req));
			signedIn(req, res, user, "twofa");
			return;
		}
		if (WebSession.twofaFailed(req) >= 3) {
			WebSession.endTwofa(req);
			ApiSupport.error(res, HttpServletResponse.SC_UNAUTHORIZED, "error.twofa.tooManyTries");
			return;
		}
		ApiSupport.error(res, HttpServletResponse.SC_UNAUTHORIZED, method == null ? "error.twofa.invalid" : "error.passkey.failed");
	}
}
