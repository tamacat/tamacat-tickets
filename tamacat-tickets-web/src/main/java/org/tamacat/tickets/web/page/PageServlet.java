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
import org.tamacat.tickets.user.UserNames;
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
@WebServlet(urlPatterns = { "", "/login", "/my/password", "/my/account", "/my/twofa", "/projects", "/projects/*", "/issues", "/issues/*",
		"/time_entries", "/time_entries/*", "/versions/*", "/issue_categories/*", "/activity", "/search", "/admin", "/admin/*", "/users", "/users/*",
		"/groups", "/groups/*", "/roles", "/roles/*", "/trackers", "/trackers/*", "/issue_statuses", "/issue_statuses/*", "/workflows",
		"/workflows/*", "/custom_fields", "/custom_fields/*", "/enumerations", "/enumerations/*", "/settings", "/auth_sources", "/auth_sources/*", "/account/*", "/imports/*", "/news",
		"/news/*", "/boards/*", "/documents/*" })
public class PageServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	/** bundle name, title key */
	private record PageDef(String bundle, String titleKey) {
	}

	/** The administration pages (T-301): one bundle routing by path, administrators only. */
	private static final java.util.Set<String> ADMIN_PATHS = java.util.Set.of("/admin", "/users", "/groups", "/roles", "/trackers",
			"/issue_statuses", "/workflows", "/custom_fields", "/enumerations", "/settings", "/auth_sources");

	private static final Map<String, PageDef> PAGES = Map.ofEntries(
			Map.entry("", new PageDef("home", "nav.home")),
			Map.entry("/login", new PageDef("login", "login.title")),
			Map.entry("/my/password", new PageDef("password", "password.title")),
			Map.entry("/my/account", new PageDef("account", "account.title")),
			Map.entry("/my/twofa", new PageDef("twofa", "twofa.title")),
			Map.entry("/projects", new PageDef("projects", "nav.projects")),
			Map.entry("/projects/*", new PageDef("project", "nav.projects")),
			Map.entry("/projects/new", new PageDef("project-new", "project.new")),
			Map.entry("/issues", new PageDef("issues", "nav.issues")),
			Map.entry("/projects/*/issues", new PageDef("issues", "nav.issues")),
			Map.entry("/issues/*", new PageDef("issue", "nav.issues")),
			Map.entry("/projects/*/issues/new", new PageDef("issue-new", "issue.new")),
			Map.entry("/projects/*/wiki", new PageDef("wiki", "wiki.title")),
			Map.entry("/time_entries", new PageDef("timelog", "timelog.title")),
			Map.entry("/news", new PageDef("news", "news.title")),
			Map.entry("/boards", new PageDef("boards", "board.plural")),
			Map.entry("/documents", new PageDef("documents", "document.plural")),
			Map.entry("/files", new PageDef("files", "file.plural")),
			Map.entry("/calendar", new PageDef("calendar", "calendar.title")),
			Map.entry("/gantt", new PageDef("gantt", "gantt.title")),
			Map.entry("/revisions", new PageDef("revisions", "repository.revisions")),
			Map.entry("/revision", new PageDef("revision", "repository.revision")),
			Map.entry("/versions", new PageDef("versions", "roadmap.title")),
			Map.entry("/project-settings", new PageDef("project-settings", "settings.title")),
			Map.entry("/activity", new PageDef("activity", "activity.title")),
			Map.entry("/search", new PageDef("search", "search.title")),
			Map.entry("/attachments/*", new PageDef("attachment", "attachment.title")),
			Map.entry("/admin", new PageDef("admin", "admin.title")),
			Map.entry("/account/lost_password", new PageDef("lost-password", "account.lostPassword")),
			Map.entry("/account/register", new PageDef("register", "account.register")),
			Map.entry("/imports", new PageDef("import", "import.issues")));

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws ServletException, IOException {
		String path = req.getServletPath();
		String info = req.getPathInfo();
		String pageTitle = null;
		if (path.equals("/account")) {
			account(req, res, info);
			return;
		}
		if (path.equals("/imports") || (path.equals("/issues") || path.equals("/time_entries") || path.equals("/users")) && "/imports/new".equals(info)
				|| path.equals("/projects") && info != null && info.matches("/[^/]{1,100}/issues/imports/new")) {
			imports(req, res, path, info);
			return;
		}
		if (path.equals("/auth_sources") && !AppContext.of(getServletContext()).ldapEnabled()) {
			res.sendError(HttpServletResponse.SC_NOT_FOUND); // LDAP off (the default, T-404)
			return;
		}
		if (ADMIN_PATHS.contains(path)) {
			UserAccount u = WebSession.currentUser(req);
			if (u == null || !u.admin()) {
				res.sendError(HttpServletResponse.SC_FORBIDDEN);
				return;
			}
			if (info != null && !info.matches("(/[A-Za-z0-9_]{1,40}){1,3}")) {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			}
			render(req, res, getServletContext(), "/admin", null);
			return;
		}
		if (path.equals("/projects") && "/new".equals(info)) {
			// ProjectsController#new: authorize_global (add_project, add_subprojects)
			UserAccount u = WebSession.currentUser(req);
			AppContext app = AppContext.of(getServletContext());
			if (u == null) {
				res.sendRedirect(req.getContextPath() + "/login?back_url=" + java.net.URLEncoder.encode(req.getRequestURI(),
						java.nio.charset.StandardCharsets.UTF_8));
				return;
			}
			if (!org.tamacat.tickets.project.ProjectCreateService.creatable(app.access(u))) {
				res.sendError(HttpServletResponse.SC_FORBIDDEN);
				return;
			}
			render(req, res, getServletContext(), "/projects/new", null);
			return;
		}
		if (path.equals("/projects") && info != null && !info.equals("/")) {
			// /projects/{identifier}: the overview of a project the user may see (P1 adds the pages under it)
			String[] seg = info.substring(1).split("/");
			boolean issues = seg.length == 2 && seg[1].equals("issues");
			boolean newIssue = seg.length == 3 && seg[1].equals("issues") && seg[2].equals("new");
			// /projects/{id}/wiki[/{title}[/edit|history|diff|rename]] and /wiki/index, /wiki/date_index
			boolean wiki = seg.length >= 2 && seg.length <= 4 && seg[1].equals("wiki");
			// /projects/{id}/time_entries[/new|/report]
			boolean timelog = seg.length >= 2 && seg[1].equals("time_entries")
					&& (seg.length == 2 || (seg.length == 3 && (seg[2].equals("new") || seg[2].equals("report"))));
			// /projects/{id}/roadmap, /versions[/new]; /settings[/{tab}], /issue_categories/new (T-204)
			boolean roadmap = seg.length == 2 && (seg[1].equals("roadmap") || seg[1].equals("versions"));
			boolean newVersion = seg.length == 3 && seg[1].equals("versions") && seg[2].equals("new");
			boolean settings = (seg.length == 2 || seg.length == 3) && seg[1].equals("settings");
			boolean newCategory = seg.length == 3 && seg[1].equals("issue_categories") && seg[2].equals("new");
			// /projects/{id}/activity, /projects/{id}/search (T-207)
			boolean activity = seg.length == 2 && seg[1].equals("activity");
			boolean search = seg.length == 2 && seg[1].equals("search");
			// /projects/{id}/news[/new] (T-601)
			boolean news = seg.length == 2 && seg[1].equals("news") || seg.length == 3 && seg[1].equals("news") && seg[2].equals("new");
			// /projects/{id}/boards[/new|/{board}[/edit]] (T-602)
			boolean boards = seg.length >= 2 && seg[1].equals("boards") && (seg.length == 2 || seg.length == 3 && seg[2].matches("new|\\d{1,18}")
					|| seg.length == 4 && seg[2].matches("\\d{1,18}") && seg[3].equals("edit"));
			// /projects/{id}/documents[/new] (T-603)
			boolean documents = seg.length == 2 && seg[1].equals("documents") || seg.length == 3 && seg[1].equals("documents") && seg[2].equals("new");
			// /projects/{id}/issues/calendar (T-605)
			boolean calendar = seg.length == 3 && seg[1].equals("issues") && seg[2].equals("calendar");
			// /projects/{id}/issues/gantt (T-606)
			boolean gantt = seg.length == 3 && seg[1].equals("issues") && seg[2].equals("gantt");
			// /projects/{id}/repository[/{repository}[/revisions[/{rev}]|/revision]] (T-607; browsing files stays in Redmine)
			boolean repository = seg.length >= 2 && seg[1].equals("repository") && (seg.length <= 3
					|| seg.length == 4 && seg[3].matches("revisions|revision") || seg.length == 5 && seg[3].equals("revisions"));
			// /projects/{id}/files[/new] (T-604)
			boolean files = seg.length == 2 && seg[1].equals("files") || seg.length == 3 && seg[1].equals("files") && seg[2].equals("new");
			if (seg.length != 1 && !issues && !newIssue && !wiki && !timelog && !roadmap && !newVersion && !settings && !newCategory && !activity
					&& !search && !news && !boards && !documents && !files && !calendar && !gantt && !repository) {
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
			if (wiki) {
				AppContext app = AppContext.of(getServletContext());
				var access = app.access(WebSession.currentUser(req));
				var project = new org.tamacat.tickets.project.ProjectOverviewService(app.db(), app.settings()).visibleProject(seg[0], access);
				var wikis = new org.tamacat.tickets.wiki.WikiService(app.db());
				var w = wikis.wiki(project.id());
				if (w.isEmpty()) {
					res.sendError(HttpServletResponse.SC_NOT_FOUND);
					return;
				}
				if (!access.allowedTo("view_wiki_pages", project.id())) {
					res.sendError(HttpServletResponse.SC_FORBIDDEN);
					return;
				}
				if (seg.length >= 3 && !seg[2].equals("index") && !seg[2].equals("date_index")) {
					pageTitle = org.tamacat.tickets.wiki.WikiService.prettyTitle(wikis.find(w.get(), seg[2], true)
							.map(f -> f.page().title()).orElse(org.tamacat.tickets.wiki.WikiService.titleize(seg[2]))) + " - " + pageTitle;
				} else if (seg.length == 2) {
					pageTitle = org.tamacat.tickets.wiki.WikiService.prettyTitle(w.get().startPage()) + " - " + pageTitle;
				}
			}
			if (timelog) {
				AppContext app = AppContext.of(getServletContext());
				var access = app.access(WebSession.currentUser(req));
				long pid = new org.tamacat.tickets.project.ProjectOverviewService(app.db(), app.settings()).visibleProject(seg[0], access).id();
				boolean newEntry = seg.length == 3 && seg[2].equals("new");
				if (!access.allowedTo(newEntry ? "log_time" : "view_time_entries", pid)) {
					res.sendError(HttpServletResponse.SC_FORBIDDEN);
					return;
				}
			}
			if (news) {
				AppContext app = AppContext.of(getServletContext());
				var access = app.access(WebSession.currentUser(req));
				long pid = new org.tamacat.tickets.project.ProjectOverviewService(app.db(), app.settings()).visibleProject(seg[0], access).id();
				if (!access.allowedTo(seg.length == 3 ? "manage_news" : "view_news", pid)) {
					res.sendError(HttpServletResponse.SC_FORBIDDEN);
					return;
				}
				Map<String, String> m = Messages.all(WebSession.locale(req));
				pageTitle = m.getOrDefault("news.title", "news.title") + " - " + pageTitle;
				path = "/news";
			} else if (calendar) {
				AppContext app = AppContext.of(getServletContext());
				var access = app.access(WebSession.currentUser(req));
				long pid = new org.tamacat.tickets.project.ProjectOverviewService(app.db(), app.settings()).visibleProject(seg[0], access).id();
				if (!access.allowedTo("view_calendar", pid)) {
					res.sendError(HttpServletResponse.SC_FORBIDDEN);
					return;
				}
				Map<String, String> m = Messages.all(WebSession.locale(req));
				pageTitle = m.getOrDefault("calendar.title", "calendar.title") + " - " + pageTitle;
				path = "/calendar";
			} else if (gantt) {
				AppContext app = AppContext.of(getServletContext());
				var access = app.access(WebSession.currentUser(req));
				long pid = new org.tamacat.tickets.project.ProjectOverviewService(app.db(), app.settings()).visibleProject(seg[0], access).id();
				if (!access.allowedTo("view_gantt", pid)) {
					res.sendError(HttpServletResponse.SC_FORBIDDEN);
					return;
				}
				Map<String, String> m = Messages.all(WebSession.locale(req));
				pageTitle = m.getOrDefault("gantt.title", "gantt.title") + " - " + pageTitle;
				path = "/gantt";
			} else if (repository) {
				AppContext app = AppContext.of(getServletContext());
				var access = app.access(WebSession.currentUser(req));
				var project = new org.tamacat.tickets.project.ProjectOverviewService(app.db(), app.settings()).visibleProject(seg[0], access);
				org.tamacat.tickets.repository.RepositoryService.Repo repo;
				try {
					repo = new org.tamacat.tickets.repository.RepositoryService(app.db()).find(project.id(), seg.length >= 3 ? seg[2] : null);
				} catch (org.tamacat.tickets.common.NotFoundException e) {
					res.sendError(HttpServletResponse.SC_NOT_FOUND);
					return;
				}
				if (seg.length <= 3) {
					// the repository's page browses files with the SCM: its revisions instead
					res.sendRedirect(req.getContextPath() + "/projects/" + java.net.URLEncoder.encode(project.identifier(),
							java.nio.charset.StandardCharsets.UTF_8) + "/repository/" + java.net.URLEncoder.encode(repo.identifierParam(),
									java.nio.charset.StandardCharsets.UTF_8) + "/revisions");
					return;
				}
				if (!access.allowedTo("view_changesets", project.id())) {
					res.sendError(HttpServletResponse.SC_FORBIDDEN);
					return;
				}
				Map<String, String> m = Messages.all(WebSession.locale(req));
				boolean list = seg.length == 4 && seg[3].equals("revisions");
				pageTitle = m.getOrDefault(list ? "repository.revisions" : "repository.revision", "") + " - " + pageTitle;
				path = list ? "/revisions" : "/revision";
			} else if (files) {
				AppContext app = AppContext.of(getServletContext());
				UserAccount u = WebSession.currentUser(req);
				var access = app.access(u);
				long pid = new org.tamacat.tickets.project.ProjectOverviewService(app.db(), app.settings()).visibleProject(seg[0], access).id();
				boolean add = seg.length == 3;
				if (!access.allowedTo(add ? "manage_files" : "view_files", pid) || add && u == null) {
					res.sendError(HttpServletResponse.SC_FORBIDDEN);
					return;
				}
				Map<String, String> m = Messages.all(WebSession.locale(req));
				pageTitle = m.getOrDefault(add ? "file.new" : "file.plural", "file.plural") + " - " + pageTitle;
				path = "/files";
			} else if (documents) {
				AppContext app = AppContext.of(getServletContext());
				UserAccount u = WebSession.currentUser(req);
				var access = app.access(u);
				long pid = new org.tamacat.tickets.project.ProjectOverviewService(app.db(), app.settings()).visibleProject(seg[0], access).id();
				boolean add = seg.length == 3;
				if (!access.allowedTo(add ? "add_documents" : "view_documents", pid) || add && u == null) {
					res.sendError(HttpServletResponse.SC_FORBIDDEN);
					return;
				}
				Map<String, String> m = Messages.all(WebSession.locale(req));
				pageTitle = m.getOrDefault(add ? "document.new" : "document.plural", "document.plural") + " - " + pageTitle;
				path = "/documents";
			} else if (boards) {
				AppContext app = AppContext.of(getServletContext());
				var access = app.access(WebSession.currentUser(req));
				long pid = new org.tamacat.tickets.project.ProjectOverviewService(app.db(), app.settings()).visibleProject(seg[0], access).id();
				boolean manage = seg.length == 4 || seg.length == 3 && seg[2].equals("new");
				if (!access.allowedTo(manage ? "manage_boards" : "view_messages", pid)) {
					res.sendError(HttpServletResponse.SC_FORBIDDEN);
					return;
				}
				Map<String, String> m = Messages.all(WebSession.locale(req));
				if (seg.length >= 3 && !seg[2].equals("new")) {
					var b = new org.tamacat.tickets.board.BoardService(app.db(), null).find(pid, Long.parseLong(seg[2]), access);
					pageTitle = b.name() + " - " + pageTitle;
				} else {
					pageTitle = m.getOrDefault("board.plural", "board.plural") + " - " + pageTitle;
				}
				path = "/boards";
			} else if (roadmap || newVersion || settings || newCategory) {
				AppContext app = AppContext.of(getServletContext());
				var access = app.access(WebSession.currentUser(req));
				long pid = new org.tamacat.tickets.project.ProjectOverviewService(app.db(), app.settings()).visibleProject(seg[0], access).id();
				boolean ok = roadmap ? access.allowedTo("view_issues", pid)
						: newVersion ? access.allowedTo("manage_versions", pid)
								: newCategory ? access.allowedTo("manage_categories", pid)
										: !new org.tamacat.tickets.project.ProjectSettingsService(app.db(), app.settings(), app.clock())
												.tabs(new org.tamacat.tickets.project.ProjectRepository(app.db()).findById(pid).orElseThrow(), access).isEmpty();
				if (!ok) {
					res.sendError(HttpServletResponse.SC_FORBIDDEN);
					return;
				}
				Map<String, String> m = Messages.all(WebSession.locale(req));
				String key = roadmap ? "roadmap.title" : newVersion ? "version.new" : newCategory ? "category.new" : "settings.title";
				pageTitle = m.getOrDefault(key, key) + " - " + pageTitle;
				path = roadmap || newVersion ? "/versions" : "/project-settings";
			} else if (activity || search) {
				Map<String, String> m = Messages.all(WebSession.locale(req));
				String key = activity ? "activity.title" : "search.title";
				pageTitle = m.getOrDefault(key, key) + " - " + pageTitle;
				path = activity ? "/activity" : "/search";
			} else {
				path = timelog ? "/time_entries" : wiki ? "/projects/*/wiki" : newIssue ? "/projects/*/issues/new" : issues ? "/projects/*/issues" : "/projects/*";
			}
		}
		if (req.getServletPath().equals("/versions")) {
			// /versions/{id}[/edit]: a version the user may see; editing needs manage_versions in its project
			if (info == null || !info.matches("/\\d{1,18}(/edit)?")) {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			}
			AppContext app = AppContext.of(getServletContext());
			var access = app.access(WebSession.currentUser(req));
			try {
				var v = new org.tamacat.tickets.version.VersionService(app.db(), app.settings(), app.clock())
						.visible(Long.parseLong(info.substring(1).split("/")[0]), access);
				if (info.endsWith("/edit") && !access.allowedTo("manage_versions", v.projectId())) {
					res.sendError(HttpServletResponse.SC_FORBIDDEN);
					return;
				}
				pageTitle = v.name();
			} catch (org.tamacat.tickets.common.NotFoundException e) {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			} catch (org.tamacat.tickets.common.ForbiddenException e) {
				res.sendError(HttpServletResponse.SC_FORBIDDEN);
				return;
			}
		}
		if (req.getServletPath().equals("/documents")) {
			// /documents/{id}[/edit] (T-603): view_documents; edit_documents to edit
			if (info == null || !info.matches("/\\d{1,18}(/edit)?")) {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			}
			AppContext app = AppContext.of(getServletContext());
			UserAccount u = WebSession.currentUser(req);
			var access = app.access(u);
			String[] seg = info.substring(1).split("/");
			try {
				var d = new org.tamacat.tickets.document.DocumentService(app.db(), app.clock(), null).find(Long.parseLong(seg[0]), access);
				if (seg.length == 2 && (u == null || !access.allowedTo("edit_documents", d.projectId()))) {
					res.sendError(HttpServletResponse.SC_FORBIDDEN);
					return;
				}
				pageTitle = d.title();
			} catch (org.tamacat.tickets.common.NotFoundException e) {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			} catch (org.tamacat.tickets.common.ForbiddenException e) {
				res.sendError(HttpServletResponse.SC_FORBIDDEN);
				return;
			}
		}
		if (req.getServletPath().equals("/boards")) {
			// /boards/{board}/topics/new (add_messages), /boards/{board}/topics/{id}[/edit] (T-602)
			if (info == null || !info.matches("/\\d{1,18}/topics/(new|\\d{1,18}(/edit)?)")) {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			}
			AppContext app = AppContext.of(getServletContext());
			UserAccount u = WebSession.currentUser(req);
			var access = app.access(u);
			String[] seg = info.substring(1).split("/");
			try {
				var b = new org.tamacat.tickets.board.BoardService(app.db(), null).find(Long.parseLong(seg[0]), access);
				if (seg[2].equals("new")) {
					if (u == null || !access.allowedTo("add_messages", b.projectId())) {
						res.sendError(HttpServletResponse.SC_FORBIDDEN);
						return;
					}
					pageTitle = b.name();
				} else {
					var ms = new org.tamacat.tickets.board.MessageService(app.db(), app.clock(), null);
					var msg = ms.find(b.id(), Long.parseLong(seg[2]), access);
					if (seg.length == 4 && !ms.editable(msg, u, access, b.projectId())) {
						res.sendError(HttpServletResponse.SC_FORBIDDEN);
						return;
					}
					pageTitle = (msg.parentId() == null ? msg : ms.get(msg.parentId())).subject();
				}
			} catch (org.tamacat.tickets.common.NotFoundException e) {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			} catch (org.tamacat.tickets.common.ForbiddenException e) {
				res.sendError(HttpServletResponse.SC_FORBIDDEN);
				return;
			}
		}
		if (req.getServletPath().equals("/news") && info != null && !info.equals("/")) {
			// /news/new (manage_news somewhere), /news/{id}[/edit]: a news the user may see (T-601)
			AppContext app = AppContext.of(getServletContext());
			var access = app.access(WebSession.currentUser(req));
			if (info.equals("/new")) {
				if (!access.allowedToGlobally("manage_news")) {
					res.sendError(HttpServletResponse.SC_FORBIDDEN);
					return;
				}
			} else if (info.matches("/\\d{1,18}(/edit)?")) {
				try {
					var n = new org.tamacat.tickets.news.NewsService(app.db(), app.clock(), null).find(Long.parseLong(info.substring(1).split("/")[0]),
							access);
					if (info.endsWith("/edit") && !access.allowedTo("manage_news", n.projectId())) {
						res.sendError(HttpServletResponse.SC_FORBIDDEN);
						return;
					}
					pageTitle = n.title();
				} catch (org.tamacat.tickets.common.NotFoundException e) {
					res.sendError(HttpServletResponse.SC_NOT_FOUND);
					return;
				} catch (org.tamacat.tickets.common.ForbiddenException e) {
					res.sendError(HttpServletResponse.SC_FORBIDDEN);
					return;
				}
			} else {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			}
		}
		if (path.equals("/issue_categories")) {
			// /issue_categories/{id}/edit: manage_categories in the category's project
			if (info == null || !info.matches("/\\d{1,18}/edit")) {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			}
			AppContext app = AppContext.of(getServletContext());
			try {
				new org.tamacat.tickets.version.CategoryService(app.db(), app.settings())
						.find(Long.parseLong(info.substring(1, info.indexOf('/', 1))), WebSession.currentUser(req));
			} catch (org.tamacat.tickets.common.NotFoundException e) {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			} catch (org.tamacat.tickets.common.ForbiddenException e) {
				res.sendError(HttpServletResponse.SC_FORBIDDEN);
				return;
			}
			path = "/project-settings";
		}
		if (path.equals("/issues") && info != null && info.matches("/\\d{1,18}/time_entries/new")) {
			// /issues/{id}/time_entries/new: logging time on the issue (visible, log_time in its project)
			AppContext app = AppContext.of(getServletContext());
			var access = app.access(WebSession.currentUser(req));
			try {
				var issue = new org.tamacat.tickets.issue.IssueDetailService(app.db(), app.settings())
						.visibleIssue(Long.parseLong(info.substring(1, info.indexOf('/', 1))), access);
				if (!access.allowedTo("log_time", issue.projectId())) {
					res.sendError(HttpServletResponse.SC_FORBIDDEN);
					return;
				}
			} catch (org.tamacat.tickets.common.NotFoundException e) {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			} catch (org.tamacat.tickets.common.ForbiddenException e) {
				res.sendError(HttpServletResponse.SC_FORBIDDEN);
				return;
			}
			path = "/time_entries";
			info = null;
		}
		if (path.equals("/issues") && "/calendar".equals(info)) {
			// /issues/calendar (T-605): view_calendar in some project
			AppContext app = AppContext.of(getServletContext());
			if (!app.access(WebSession.currentUser(req)).allowedToGlobally("view_calendar")) {
				res.sendError(HttpServletResponse.SC_FORBIDDEN);
				return;
			}
			path = "/calendar";
			info = null;
		}
		if (path.equals("/issues") && "/gantt".equals(info)) {
			// /issues/gantt (T-606): view_gantt in some project
			AppContext app = AppContext.of(getServletContext());
			if (!app.access(WebSession.currentUser(req)).allowedToGlobally("view_gantt")) {
				res.sendError(HttpServletResponse.SC_FORBIDDEN);
				return;
			}
			path = "/gantt";
			info = null;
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
		if (req.getServletPath().equals("/time_entries") && info != null && !info.equals("/")
				&& !info.matches("/(new|report|\\d{1,18}/edit)")) {
			res.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		}
		PageDef page = PAGES.get(path);
		if (page == null) {
			res.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		}
		if (page.bundle().equals("login") && WebSession.userId(req) != null) {
			res.sendRedirect(req.getContextPath() + "/");
			return;
		}
		render(req, res, getServletContext(), path, pageTitle);
	}

	/**
	 * T-502 / T-503 / T-504, Redmine's {@code ImportsController}: {@code /issues/imports/new},
	 * {@code /projects/{id}/issues/imports/new}, {@code /time_entries/imports/new[?project_id=]},
	 * {@code /users/imports/new} (administrators) and
	 * an import's result {@code /imports/{id}} (of the user), for a user allowed to import that kind
	 * ({@code Import.authorized?}).
	 */
	private void imports(HttpServletRequest req, HttpServletResponse res, String path, String info) throws ServletException, IOException {
		UserAccount u = WebSession.currentUser(req);
		if (u == null) {
			res.sendRedirect(req.getContextPath() + "/login?back_url=" + java.net.URLEncoder.encode(req.getRequestURI(),
					java.nio.charset.StandardCharsets.UTF_8));
			return;
		}
		AppContext app = AppContext.of(getServletContext());
		var access = app.access(u);
		if (path.equals("/imports") && (info == null || !info.matches("/[0-9a-f]{1,64}"))) {
			res.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		}
		if (path.equals("/projects")) {
			try {
				new org.tamacat.tickets.project.ProjectOverviewService(app.db(), app.settings()).visibleProject(info.substring(1).split("/")[0],
						access);
			} catch (org.tamacat.tickets.common.NotFoundException | org.tamacat.tickets.common.ForbiddenException e) {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			}
		}
		boolean timeEntries = path.equals("/time_entries");
		boolean users = path.equals("/users");
		if (path.equals("/imports")) {
			// find_import: an import of the user (404), then authorize_import of its type
			String type = new org.tamacat.tickets.imports.ImportSupport(app.db(), app.settings(), app.clock()).type(u, info.substring(1))
					.orElse(null);
			if (type == null || !type.equals(org.tamacat.tickets.imports.IssueImportService.TYPE)
					&& !type.equals(org.tamacat.tickets.imports.TimeEntryImportService.TYPE)
					&& !type.equals(org.tamacat.tickets.imports.UserImportService.TYPE)) {
				res.sendError(HttpServletResponse.SC_NOT_FOUND);
				return;
			}
			timeEntries = type.equals(org.tamacat.tickets.imports.TimeEntryImportService.TYPE);
			users = type.equals(org.tamacat.tickets.imports.UserImportService.TYPE);
		}
		if (!(users ? org.tamacat.tickets.imports.UserImportService.authorized(u)
				: timeEntries ? org.tamacat.tickets.imports.TimeEntryImportService.authorized(access)
				: org.tamacat.tickets.imports.IssueImportService.authorized(access))) {
			res.sendError(HttpServletResponse.SC_FORBIDDEN);
			return;
		}
		String key = users ? "import.users" : timeEntries ? "import.timeEntries" : "import.issues";
		render(req, res, getServletContext(), "/imports", Messages.all(WebSession.locale(req)).getOrDefault(key, key));
	}

	/**
	 * T-304, Redmine's {@code AccountController} for signed-out users: the password recovery and
	 * registration pages, and the activation link of the registration mail.
	 */
	private void account(HttpServletRequest req, HttpServletResponse res, String info) throws ServletException, IOException {
		AppContext app = AppContext.of(getServletContext());
		String home = req.getContextPath() + "/";
		switch (String.valueOf(info)) {
			case "/lost_password" -> {
				if (!app.recovery().enabled()) {
					res.sendRedirect(home);
					return;
				}
				String token = req.getParameter("token");
				if (token != null && !token.isEmpty()) {
					// the token goes from the URL into the session (it is not kept in the history or sent as Referer)
					WebSession.setRecoveryToken(req, token);
					res.sendRedirect(req.getContextPath() + "/account/lost_password");
					return;
				}
				render(req, res, getServletContext(), "/account/lost_password", null);
			}
			case "/register" -> {
				// an LDAP user completing the on-the-fly registration may register even when self-registration is off (T-404)
				if (app.registration().mode() == org.tamacat.tickets.user.RegistrationService.Mode.DISABLED
						&& !(app.ldapEnabled() && WebSession.authSourceRegistration(req) != null)) {
					res.sendRedirect(home);
					return;
				}
				render(req, res, getServletContext(), "/account/register", null);
			}
			case "/activate" -> {
				if (!app.redmine().writable()) {
					res.sendRedirect(home);
					return;
				}
				if (app.registration().activate(req.getParameter("token"))) {
					WebSession.flash(req, "notice", "account.activated", Map.of());
					res.sendRedirect(req.getContextPath() + "/login");
				} else {
					res.sendRedirect(home);
				}
			}
			default -> res.sendError(HttpServletResponse.SC_NOT_FOUND);
		}
	}

	/**
	 * Sends the shell of a page ({@link #PAGES} by its path, e.g. "/attachments/*") with the
	 * bootstrap object; {@code pageTitle} null means the page's own title.
	 */
	public static void render(HttpServletRequest req, HttpServletResponse res, jakarta.servlet.ServletContext sc, String path, String pageTitle)
			throws ServletException, IOException {
		PageDef page = PAGES.get(path);
		AppContext app = AppContext.of(sc);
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
				.add("ldap", app.ldapEnabled()) // T-404: off by default
				.add("messages", msg);
		WebSession.Flash flash = WebSession.takeFlash(req);
		if (flash != null) {
			String text = messages.getOrDefault(flash.key(), flash.key());
			for (Map.Entry<String, String> e : flash.params().entrySet()) {
				text = text.replace("{" + e.getKey() + "}", e.getValue());
			}
			boot.add("flash", Json.createObjectBuilder().add("type", flash.type()).add("text", text));
		}
		if (user == null) {
			// the sign-in page's links (lost_password, self_registration)
			boot.add("account", Json.createObjectBuilder().add("lostPassword", app.recovery().enabled())
					.add("register", app.registration().mode() != org.tamacat.tickets.user.RegistrationService.Mode.DISABLED)
					.add("passkey", app.passkeys().enabled())); // T-403
		}
		if (user != null) {
			boot.add("user", Json.createObjectBuilder()
					.add("id", user.id())
					.add("login", user.login())
					.add("name", user.displayName(UserNames.of(app.db())))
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
