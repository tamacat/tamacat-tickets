/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.exception.InvalidParameterException;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.store.schema.RedmineDatabase.ReadOnlyException;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.web.AppContext;
import org.tamacat.tickets.web.WebSession;

/**
 * Base of the JSON API servlets: maps exceptions to status codes and never exposes internal
 * messages (stack traces and SQL stay in the server log).
 *
 * <pre>
 * 400 {"error":"error.validation","fields":{"subject":"error.required"}}
 * 403 {"error":"error.forbidden"}
 * 404 {"error":"error.notFound"}
 * 409 {"error":"error.conflict"}      (e.g. lock_version changed)
 * 500 {"error":"error.internal"}
 * 503 {"error":"error.readOnly"}
 * </pre>
 */
public abstract class ApiServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;
	private static final Logger LOG = LoggerFactory.getLogger(ApiServlet.class);

	@Override
	protected void service(HttpServletRequest req, HttpServletResponse res) throws ServletException, IOException {
		org.tamacat.tickets.mail.MailEvents.begin(); // the notifications of what this request writes (T-303)
		try {
			if ("POST".equals(req.getMethod()) && "DELETE".equalsIgnoreCase(req.getHeader("X-HTTP-Method-Override"))) {
				doDelete(req, res); // a DELETE with a body: the front server drops DELETE bodies
			} else {
				super.service(req, res);
			}
			java.util.List<org.tamacat.tickets.mail.MailEvents.Event> events = org.tamacat.tickets.mail.MailEvents.end();
			if (res.getStatus() < 400) {
				app().mail(events);
			}
		} catch (ValidationException e) {
			ApiSupport.write(res, HttpServletResponse.SC_BAD_REQUEST, ApiSupport.fieldErrors(e.fieldErrors()));
		} catch (BadRequestException | InvalidParameterException e) {
			LOG.debug("bad request {}: {}", req.getRequestURI(), e.getMessage());
			ApiSupport.error(res, HttpServletResponse.SC_BAD_REQUEST, "error.badRequest");
		} catch (ForbiddenException e) {
			ApiSupport.error(res, HttpServletResponse.SC_FORBIDDEN, "error.forbidden");
		} catch (NotFoundException e) {
			ApiSupport.error(res, HttpServletResponse.SC_NOT_FOUND, "error.notFound");
		} catch (ConflictException e) {
			ApiSupport.error(res, HttpServletResponse.SC_CONFLICT, e.messageKey());
		} catch (ReadOnlyException e) {
			ApiSupport.error(res, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "error.readOnly");
		} catch (RuntimeException e) {
			LOG.error("API failure {} {}", req.getMethod(), req.getRequestURI(), e);
			if (!res.isCommitted()) {
				res.reset();
				ApiSupport.error(res, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "error.internal");
			}
		} finally {
			org.tamacat.tickets.mail.MailEvents.end(); // a failed request sends nothing
		}
	}

	protected AppContext app() {
		return AppContext.of(getServletContext());
	}

	/** The signed-in user (AuthFilter guarantees one outside the public paths). */
	protected static UserAccount user(HttpServletRequest req) {
		UserAccount u = WebSession.currentUser(req);
		if (u == null) {
			throw new ForbiddenException();
		}
		return u;
	}

	/** Path segments after the servlet path: "/12/journals" gives ["12", "journals"]. */
	protected static String[] segments(HttpServletRequest req) {
		String info = req.getPathInfo();
		if (info == null || info.equals("/")) {
			return new String[0];
		}
		return info.substring(1).split("/");
	}

	protected static long id(String segment) {
		try {
			return Long.parseLong(segment);
		} catch (NumberFormatException e) {
			throw new NotFoundException("bad id");
		}
	}

	/**
	 * Redmine's sudo mode: the password entered in the last 15 minutes (signing in counts), else
	 * {@code password}; without it 403 {@code error.sudoRequired} is written and false returned.
	 */
	protected boolean sudo(HttpServletRequest req, HttpServletResponse res, UserAccount user, String password) throws IOException {
		java.time.Instant now = app().clock().instant();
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
}
