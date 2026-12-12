/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.tickets.common.LogText;
import org.tamacat.dao.exception.InvalidParameterException;
import org.tamacat.tickets.audit.AuditEvents;
import org.tamacat.tickets.audit.AuditLog;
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
		UserAccount before = WebSession.currentUser(req);
		AuditEvents.begin(); // the audit events of this request (T-307)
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
			LOG.debug("bad request {}: {}", LogText.of(req.getRequestURI()), LogText.of(e.getMessage()));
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
			LOG.error("API failure {} {}", LogText.of(req.getMethod()), LogText.of(req.getRequestURI()), e);
			if (!res.isCommitted()) {
				res.reset();
				ApiSupport.error(res, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "error.internal");
			}
		} finally {
			org.tamacat.tickets.mail.MailEvents.end(); // a failed request sends nothing
			audit(req, res, before, AuditEvents.end());
		}
	}

	/** Request attribute: nothing is audited (the request only asked for the password of sudo mode). */
	private static final String AUDIT_SKIP = "ttkt.audit.skip";

	/**
	 * The category of audit event that each change (any method but GET and HEAD) of this servlet
	 * is recorded as, besides the events its code adds; null (the default): only those.
	 */
	protected String auditedChanges() {
		return null;
	}

	/**
	 * Records the request's audit events with the result its status gives: below 400 success,
	 * 401 and 403 denied, otherwise failure, unless an event has its own. The actor is the user
	 * (or the login given) an event names, else the user signed in before the request.
	 */
	private void audit(HttpServletRequest req, HttpServletResponse res, UserAccount before, List<AuditEvents.Pending> events) {
		if (req.getAttribute(AUDIT_SKIP) != null) {
			return;
		}
		List<AuditEvents.Pending> all = new ArrayList<>(events);
		String category = auditedChanges();
		String method = req.getMethod();
		if (category != null && !method.equals("GET") && !method.equals("HEAD")
				&& all.stream().noneMatch(p -> p.event().category().equals(category))) {
			String[] seg = segments(req);
			String path = req.getServletPath().substring("/api/".length()) + (req.getPathInfo() == null ? "" : req.getPathInfo());
			String targetId = java.util.Arrays.stream(seg).filter(x -> x.matches("\\d{1,18}")).findFirst().orElse(null);
			String override = req.getHeader("X-HTTP-Method-Override");
			String m = "POST".equals(method) && override != null ? override.toUpperCase(java.util.Locale.ROOT) : method;
			all.add(new AuditEvents.Pending(new AuditLog.Event(category, m + " " + path, seg.length > 0 ? seg[0] : null, targetId,
					AuditLog.detail("status", res.getStatus())), null, null, null));
		}
		if (all.isEmpty()) {
			return;
		}
		int status = res.getStatus();
		AuditLog.Result fromStatus = status < 400 ? AuditLog.Result.SUCCESS
				: status == 401 || status == 403 ? AuditLog.Result.DENIED : AuditLog.Result.FAILURE;
		UserAccount actor = before != null ? before : WebSession.currentUser(req);
		String ip = WebSession.clientIp(req);
		for (AuditEvents.Pending p : all) {
			AuditLog.Actor a = p.login() != null ? new AuditLog.Actor(p.userId(), p.login(), ip)
					: actor != null ? new AuditLog.Actor(actor.id(), actor.login(), ip) : new AuditLog.Actor(null, null, ip);
			app().audit().record(a, p.event(), p.result() != null ? p.result() : fromStatus);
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
				AuditEvents.add(new AuditLog.Event(AuditLog.AUTH, "sudo", "user", String.valueOf(user.id()), null), AuditLog.Result.FAILURE,
						user.id(), user.login());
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
		req.setAttribute(AUDIT_SKIP, Boolean.TRUE); // the change is audited when it is made again with the password
		return false;
	}
}
