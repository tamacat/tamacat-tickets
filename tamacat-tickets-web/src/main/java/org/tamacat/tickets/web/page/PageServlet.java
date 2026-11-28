/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.page;

import java.io.IOException;
import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.web.AppContext;
import org.tamacat.tickets.web.Messages;
import org.tamacat.tickets.web.WebSession;

/**
 * Renders the page shell ({@code /WEB-INF/jsp/page.jsp}) that loads the Cloudscape bundle of a
 * page (DESIGN.md 5.8). Page data comes from the JSON APIs; the shell passes only the bootstrap
 * object (user, CSRF token, language, read-only mode, messages).
 * <p>
 * Paths follow Redmine where Redmine has the page (ISSUES.md Q-08), so links in issue texts
 * ({@code /issues/123}) keep working; P1 adds {@code /projects}, {@code /issues} and the rest.
 */
@WebServlet(urlPatterns = { "", "/login", "/my/password", "/my/account", "/projects", "/projects/*", "/issues", "/issues/*" })
public class PageServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	/** bundle name, title key */
	private record PageDef(String bundle, String titleKey) {
	}

	private static final Map<String, PageDef> PAGES = Map.of(
			"", new PageDef("home", "nav.home"),
			"/login", new PageDef("login", "login.title"),
			"/my/password", new PageDef("password", "password.title"),
			"/my/account", new PageDef("account", "account.title"),
			"/projects", new PageDef("projects", "nav.projects"),
			"/projects/*", new PageDef("project", "nav.projects"),
			"/issues", new PageDef("issues", "nav.issues"),
			"/projects/*/issues", new PageDef("issues", "nav.issues"),
			"/issues/*", new PageDef("issue", "nav.issues"),
			"/projects/*/issues/new", new PageDef("issue-new", "issue.new"));

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws ServletException, IOException {
		String path = req.getServletPath();
		String info = req.getPathInfo();
		String pageTitle = null;
		if (path.equals("/projects") && info != null && !info.equals("/")) {
			// /projects/{identifier}: the overview of a project the user may see (P1 adds the pages under it)
			String[] seg = info.substring(1).split("/");
			boolean issues = seg.length == 2 && seg[1].equals("issues");
			boolean newIssue = seg.length == 3 && seg[1].equals("issues") && seg[2].equals("new");
			if (seg.length != 1 && !issues && !newIssue) {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			}
			try {
				AppContext app = AppContext.of(getServletContext());
				pageTitle = new org.tamacat.tickets.project.ProjectOverviewService(app.db(), app.settings())
						.visibleProject(seg[0], app.access(WebSession.currentUser(req))).name();
			} catch (org.tamacat.tickets.common.NotFoundException e) {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			} catch (org.tamacat.tickets.common.ForbiddenException e) {
				res.sendError(HttpServletResponse.SC_FORBIDDEN);
				return;
			}
			if (newIssue) {
				AppContext app = AppContext.of(getServletContext());
				var access = app.access(WebSession.currentUser(req));
				long pid = new org.tamacat.tickets.project.ProjectOverviewService(app.db(), app.settings()).visibleProject(seg[0], access).id();
				if (!access.allowedTo("add_issues", pid)) {
					res.sendError(HttpServletResponse.SC_FORBIDDEN);
					return;
				}
			}
			path = newIssue ? "/projects/*/issues/new" : issues ? "/projects/*/issues" : "/projects/*";
		}
		if (path.equals("/issues") && info != null && !info.equals("/")) {
			// /issues/{id}: an issue the user may see (Redmine's title "Tracker #id: subject")
			if (!info.matches("/\\d{1,18}")) {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			}
			try {
				AppContext app = AppContext.of(getServletContext());
				var issue = new org.tamacat.tickets.issue.IssueDetailService(app.db(), app.settings())
						.visibleIssue(Long.parseLong(info.substring(1)), app.access(WebSession.currentUser(req)));
				pageTitle = issue.trackerName() + " #" + issue.id() + ": " + issue.subject();
			} catch (org.tamacat.tickets.common.NotFoundException e) {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			} catch (org.tamacat.tickets.common.ForbiddenException e) {
				res.sendError(HttpServletResponse.SC_FORBIDDEN);
				return;
			}
			path = "/issues/*";
		}
		PageDef page = PAGES.get(path);
		if (page == null) {
			res.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		}
		if (page.bundle().equals("login") && WebSession.userId(req.getSession(false)) != null) {
			res.sendRedirect(req.getContextPath() + "/");
			return;
		}
		AppContext app = AppContext.of(getServletContext());
		UserAccount user = WebSession.currentUser(req);
		String locale = WebSession.locale(req);
		Map<String, String> messages = Messages.all(locale);

		JsonObjectBuilder msg = Json.createObjectBuilder();
		messages.forEach(msg::add);
		JsonObjectBuilder boot = Json.createObjectBuilder()
				.add("page", page.bundle())
				.add("contextPath", req.getContextPath())
				.add("csrfToken", WebSession.csrfToken(req))
				.add("locale", locale)
				.add("version", app.version())
				.add("readOnly", !app.redmine().writable())
				.add("messages", msg);
		if (user != null) {
			boot.add("user", Json.createObjectBuilder()
					.add("id", user.id())
					.add("login", user.login())
					.add("name", user.displayName())
					.add("admin", user.admin())
					.add("mustChangePassword", app.passwords().mustChange(user)));
		}

		req.setAttribute("page", page.bundle());
		req.setAttribute("locale", locale);
		req.setAttribute("version", app.version());
		req.setAttribute("pageTitle", pageTitle != null ? pageTitle : messages.getOrDefault(page.titleKey(), page.titleKey()));
		req.setAttribute("appTitle", messages.getOrDefault("app.title", "tamacat-tickets"));
		req.setAttribute("noscript", messages.getOrDefault("app.noscript", "JavaScript is required."));
		req.setAttribute("bootstrapJson", scriptSafe(boot.build().toString()));
		req.getRequestDispatcher("/WEB-INF/jsp/page.jsp").forward(req, res);
	}

	/**
	 * Makes JSON safe inside a {@code <script type="application/json">} element: "<", ">", "&"
	 * and line separators only occur inside JSON strings, where their \\u escapes are equivalent.
	 */
	static String scriptSafe(String json) {
		return json.replace("<", "\\u003c").replace(">", "\\u003e").replace("&", "\\u0026")
				.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
	}
}
