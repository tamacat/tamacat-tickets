/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.user.AccountService;
import org.tamacat.tickets.user.PasswordRecoveryService;
import org.tamacat.tickets.user.PasswordRecoveryService.Recovery;
import org.tamacat.tickets.user.PasswordService;
import org.tamacat.tickets.user.RegistrationService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.web.WebSession;

/**
 * Password recovery, self-registration and activation for signed-out users (T-304, Redmine's
 * {@code AccountController}). Done steps leave a flash message for the sign-in page, as Redmine
 * redirects there with one.
 * <pre>
 * POST /api/account/lost_password      {"mail":"..."}  200 {}; 409 {"error":"error.login.pending","activationEmail":true}
 *                                      / {"error":"error.login.locked"}; 400 {"fields":{"mail":"error.account.cannotChangePassword"}}
 * GET  /api/account/recovery           the token of the session: {"state":"valid","login":"...","minLength":8,"requiredCharClasses":[]}
 *                                      / {"state":"expired"} (the token is forgotten) / {"state":"invalid"}
 * POST /api/account/recovery           {"newPassword":"...","newPasswordConfirmation":"..."}  200 {}; 404 when the token is no longer valid
 * GET  /api/account/register           the form: {"mode":"EMAIL","minLength":8,"requiredCharClasses":[],"customFields":[...],"defaultLanguage":"en"}
 * POST /api/account/register           {"user":{...},"pref":{...}}  200 {"mode":"EMAIL"} / {"mode":"AUTOMATIC","csrfToken":"..."} (signed in)
 *                                      After an LDAP sign-in whose attributes were not a valid user (T-404): the form has
 *                                      "authSource":{"login","firstname","lastname","mail"} and no password; the user is
 *                                      created active with the source and signed in: {"mode":"AUTH_SOURCE","csrfToken":"..."}
 * POST /api/account/activation_email   a new activation mail for the user who just failed to sign in: 200 {}
 * </pre>
 * Password recovery off ({@code lost_password}) or registration off ({@code self_registration}
 * "0") answer 403.
 */
@WebServlet(urlPatterns = "/api/account/*")
public class AccountApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		switch (String.valueOf(req.getPathInfo())) {
			case "/recovery" -> recovery(req, res);
			case "/register" -> registerForm(req, res);
			default -> throw new NotFoundException(req.getPathInfo());
		}
	}

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		// nothing from the body (mail addresses, passwords, tokens) is audited; the result is the request's
		String action = switch (String.valueOf(req.getPathInfo())) {
			case "/lost_password" -> "password.lost";
			case "/recovery" -> "password.reset";
			case "/register" -> "account.register";
			default -> null;
		};
		if (action != null) {
			org.tamacat.tickets.audit.AuditEvents.add(org.tamacat.tickets.audit.AuditLog.AUTH, action, null, null, null);
		}
		switch (String.valueOf(req.getPathInfo())) {
			case "/lost_password" -> lostPassword(req, res);
			case "/recovery" -> reset(req, res);
			case "/register" -> register(req, res);
			case "/activation_email" -> activationEmail(req, res);
			default -> throw new NotFoundException(req.getPathInfo());
		}
	}

	private void lostPassword(HttpServletRequest req, HttpServletResponse res) throws IOException {
		JsonObject body = ApiSupport.readObject(req);
		switch (app().recovery().request(ApiSupport.str(body, "mail"))) {
			case PasswordRecoveryService.Request.Sent s -> {
				WebSession.flash(req, "notice", "account.lostEmailSent", Map.of());
				ApiSupport.ok(res, Json.createObjectBuilder().build());
			}
			case PasswordRecoveryService.Request.Pending p -> pending(req, res, p.userId(), HttpServletResponse.SC_CONFLICT);
			case PasswordRecoveryService.Request.Locked l -> ApiSupport.error(res, HttpServletResponse.SC_CONFLICT, "error.login.locked");
		}
	}

	/** {@code account_pending}: with activation by mail, the user may ask for a new activation mail. */
	static void pending(HttpServletRequest req, HttpServletResponse res, long userId, int status) throws IOException {
		boolean byMail = org.tamacat.tickets.web.AppContext.of(req.getServletContext()).registration().mode() == RegistrationService.Mode.EMAIL;
		if (byMail) {
			WebSession.setRegisteredUser(req, userId);
		}
		ApiSupport.write(res, status, Json.createObjectBuilder()
				.add("error", byMail ? "error.login.notActivated" : "error.login.pending").add("activationEmail", byMail).build());
	}

	private void recovery(HttpServletRequest req, HttpServletResponse res) throws IOException {
		PasswordRecoveryService recovery = app().recovery();
		String token = WebSession.recoveryToken(req);
		Recovery r = token == null ? new Recovery.Invalid() : recovery.check(token);
		JsonObjectBuilder b = Json.createObjectBuilder();
		switch (r) {
			case Recovery.Valid v -> {
				PasswordService.Rules rules = app().passwords().rules();
				JsonArrayBuilder classes = Json.createArrayBuilder();
				rules.requiredCharClasses().forEach(classes::add);
				b.add("state", "valid").add("login", v.user().login()).add("minLength", rules.minLength()).add("requiredCharClasses", classes);
			}
			case Recovery.Expired e -> {
				WebSession.setRecoveryToken(req, null); // let the user try again
				b.add("state", "expired");
			}
			case Recovery.Invalid i -> b.add("state", "invalid");
		}
		ApiSupport.ok(res, b.build());
	}

	private void reset(HttpServletRequest req, HttpServletResponse res) throws IOException {
		JsonObject body = ApiSupport.readObject(req);
		String token = WebSession.recoveryToken(req);
		if (token == null) {
			throw new NotFoundException("recovery token");
		}
		UserAccount user = app().recovery().reset(token, ApiSupport.str(body, "newPassword"), ApiSupport.str(body, "newPasswordConfirmation"),
				WebSession.clientIp(req)).orElseThrow(() -> new NotFoundException("recovery token"));
		WebSession.setRecoveryToken(req, null);
		WebSession.flash(req, "notice", "account.passwordUpdated", Map.of());
		ApiSupport.ok(res, Json.createObjectBuilder().add("login", user.login()).build());
	}

	private void registerForm(HttpServletRequest req, HttpServletResponse res) throws IOException {
		RegistrationService registration = app().registration();
		WebSession.AuthSourceRegistration ldap = app().ldapEnabled() ? WebSession.authSourceRegistration(req) : null;
		if (registration.mode() == RegistrationService.Mode.DISABLED && ldap == null) {
			throw new ForbiddenException();
		}
		PasswordService.Rules rules = app().passwords().rules();
		JsonArrayBuilder classes = Json.createArrayBuilder();
		rules.requiredCharClasses().forEach(classes::add);
		// the form shows the custom fields when the setting says so, and the required ones always
		JsonArrayBuilder fields = Json.createArrayBuilder();
		boolean all = registration.showCustomFields();
		for (CustomField cf : registration.customFields()) {
			if (!(all && cf.editable() || cf.isRequired())) {
				continue;
			}
			JsonArrayBuilder values = Json.createArrayBuilder();
			cf.possibleValues().forEach(values::add);
			JsonObjectBuilder f = Json.createObjectBuilder().add("id", cf.id()).add("name", cf.name()).add("format", cf.fieldFormat())
					.add("required", cf.isRequired()).add("possibleValues", values);
			ApiSupport.addNullable(f, "defaultValue", cf.defaultValue());
			ApiSupport.addNullable(f, "description", cf.description());
			fields.add(f);
		}
		JsonArrayBuilder notifications = Json.createArrayBuilder();
		AccountService.MAIL_NOTIFICATIONS.forEach(notifications::add);
		JsonObjectBuilder form = Json.createObjectBuilder();
		if (ldap != null) {
			JsonObjectBuilder a = Json.createObjectBuilder().add("login", ldap.login());
			ApiSupport.addNullable(a, "firstname", ldap.firstname());
			ApiSupport.addNullable(a, "lastname", ldap.lastname());
			ApiSupport.addNullable(a, "mail", ldap.mail());
			form.add("authSource", a);
		}
		ApiSupport.ok(res, form
				.add("mode", ldap != null ? "AUTH_SOURCE" : registration.mode().name())
				.add("minLength", rules.minLength())
				.add("requiredCharClasses", classes)
				.add("customFields", fields)
				.add("mailNotifications", notifications)
				.build());
	}

	private void register(HttpServletRequest req, HttpServletResponse res) throws IOException {
		JsonObject body = ApiSupport.readObject(req);
		Map<String, Object> user = body.get("user") instanceof JsonObject o ? IssuesApi.params(o) : new java.util.LinkedHashMap<>();
		Map<String, Object> pref = body.get("pref") instanceof JsonObject o ? IssuesApi.params(o) : new java.util.LinkedHashMap<>();
		WebSession.AuthSourceRegistration ldap = app().ldapEnabled() ? WebSession.authSourceRegistration(req) : null;
		if (ldap != null) {
			// AccountController#register with session[:auth_source_registration]: active, signed in (T-404)
			long id = app().registration().registerFromAuthSource(ldap.authSourceId(), ldap.login(), user, pref);
			WebSession.setAuthSourceRegistration(req, null);
			WebSession.login(req, id);
			WebSession.flash(req, "notice", "account.activated", Map.of());
			ApiSupport.ok(res, Json.createObjectBuilder().add("mode", "AUTH_SOURCE").add("csrfToken", WebSession.csrfToken(req)).build());
			return;
		}
		RegistrationService.Registered r = app().registration().register(user, pref);
		JsonObjectBuilder b = Json.createObjectBuilder().add("mode", r.mode().name());
		switch (r.mode()) {
			case EMAIL -> WebSession.flash(req, "notice", "account.registerDone", Map.of("mail", r.mail() == null ? "" : r.mail()));
			case AUTOMATIC -> {
				WebSession.login(req, r.userId()); // self.logged_user = user
				WebSession.flash(req, "notice", "account.activated", Map.of());
				b.add("csrfToken", WebSession.csrfToken(req));
			}
			default -> WebSession.flash(req, "notice", "account.pending", Map.of());
		}
		ApiSupport.ok(res, b.build());
	}

	private void activationEmail(HttpServletRequest req, HttpServletResponse res) throws IOException {
		Long userId = WebSession.takeRegisteredUser(req);
		String mail = userId == null ? null : app().registration().resendActivation(userId).orElse(null);
		if (mail == null) {
			throw new NotFoundException("registered user");
		}
		WebSession.flash(req, "notice", "account.registerDone", Map.of("mail", mail));
		ApiSupport.ok(res, Json.createObjectBuilder().build());
	}
}
