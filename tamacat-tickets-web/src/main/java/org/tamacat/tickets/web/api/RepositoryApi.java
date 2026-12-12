/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.util.List;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.format.FormatContext;
import org.tamacat.tickets.format.TextFormatter;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectOverviewService;
import org.tamacat.tickets.repository.RepositoryService;
import org.tamacat.tickets.repository.RepositoryService.Changeset;
import org.tamacat.tickets.repository.RepositoryService.Repo;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.web.WebSession;

/**
 * The revisions of a repository (T-607), Redmine's {@code RepositoriesController#revisions} and
 * {@code #revision}. Read only.
 *
 * <pre>
 * GET /api/repository/revisions?project=&amp;repository=&amp;page=&amp;per_page=
 * GET /api/repository/revision?project=&amp;repository=&amp;rev=
 * </pre>
 * {@code view_changesets} in the project; the changed files with {@code browse_repository}. As in
 * Redmine, a missing repository or revision is 404 before the permission is checked.
 */
@WebServlet(urlPatterns = { "/api/repository/*" })
public class RepositoryApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	private static final List<Integer> PER_PAGE = List.of(25, 50, 100);

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		AccessControl access = app().access(user);
		String[] seg = segments(req);
		if (seg.length != 1 || !seg[0].matches("revisions|revision")) {
			throw new NotFoundException(req.getPathInfo());
		}
		Project project = new ProjectOverviewService(app().db(), app().settings()).visibleProject(req.getParameter("project"), access);
		RepositoryService service = new RepositoryService(app().db());
		Repo repo = service.find(project.id(), req.getParameter("repository"));
		Changeset changeset = null;
		if (seg[0].equals("revision")) {
			String rev = req.getParameter("rev") == null ? "" : req.getParameter("rev").strip();
			changeset = service.byName(repo, rev);
			if (changeset == null) {
				throw new NotFoundException("revision " + rev);
			}
		}
		if (!access.allowedTo("view_changesets", project.id())) {
			throw new ForbiddenException();
		}
		JsonObjectBuilder top = Json.createObjectBuilder()
				.add("project", Json.createObjectBuilder().add("id", project.id()).add("identifier", project.identifier()).add("name", project.name()))
				.add("repository", repoJson(repo)).add("browse", access.allowedTo("browse_repository", project.id()));
		JsonArrayBuilder repos = Json.createArrayBuilder();
		service.repositories(project.id()).forEach(r -> repos.add(repoJson(r)));
		top.add("repositories", repos);
		if (changeset == null) {
			int perPage = parseInt(req.getParameter("per_page"), PER_PAGE.get(0));
			if (!PER_PAGE.contains(perPage)) {
				perPage = PER_PAGE.get(0);
			}
			RepositoryService.Page page = service.revisions(repo, parseInt(req.getParameter("page"), 1), perPage);
			JsonArrayBuilder list = Json.createArrayBuilder();
			for (Changeset c : page.changesets()) {
				list.add(changesetJson(repo, c).add("html",
						comments(req, access, user, project.id(), RepositoryService.truncateAtLineBreak(c.comments()))));
			}
			ApiSupport.ok(res, top.add("revisions", list).add("count", page.count()).add("page", page.page()).add("perPage", page.perPage())
					.add("perPageOptions", Json.createArrayBuilder(PER_PAGE)).build());
			return;
		}
		RepositoryService.Detail d = service.revision(repo, changeset.revision(), access);
		JsonObjectBuilder cs = changesetJson(repo, d.changeset()).add("html", comments(req, access, user, project.id(), d.changeset().comments()));
		top.add("changeset", cs);
		if (d.previous() != null) {
			top.add("previous", changesetJson(repo, d.previous()));
		}
		if (d.next() != null) {
			top.add("next", changesetJson(repo, d.next()));
		}
		JsonArrayBuilder parents = Json.createArrayBuilder();
		d.parents().forEach(p -> parents.add(changesetJson(repo, p)));
		JsonArrayBuilder children = Json.createArrayBuilder();
		d.children().forEach(p -> children.add(changesetJson(repo, p)));
		JsonArrayBuilder issues = Json.createArrayBuilder();
		d.issues().forEach(i -> issues.add(Json.createObjectBuilder().add("id", i.id()).add("tracker", i.tracker()).add("subject", i.subject())
				.add("closed", i.closed())));
		top.add("parents", parents).add("children", children).add("issues", issues);
		if (d.changes() != null) {
			JsonArrayBuilder changes = Json.createArrayBuilder();
			for (RepositoryService.Change c : d.changes()) {
				JsonObjectBuilder o = Json.createObjectBuilder().add("action", c.action()).add("path", c.path());
				ApiSupport.addNullable(o, "fromPath", c.fromPath());
				ApiSupport.addNullable(o, "fromRevision", c.fromRevision());
				ApiSupport.addNullable(o, "revision", c.revision());
				changes.add(o);
			}
			top.add("changes", changes);
		}
		ApiSupport.ok(res, top.build());
	}

	static JsonObjectBuilder repoJson(Repo r) {
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", r.id()).add("identifierParam", r.identifierParam()).add("isDefault", r.isDefault())
				.add("scm", r.scm());
		ApiSupport.addNullable(o, "identifier", r.identifier());
		ApiSupport.addNullable(o, "name", r.name());
		return o;
	}

	static JsonObjectBuilder changesetJson(Repo repo, Changeset c) {
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", c.id()).add("revision", c.revision())
				.add("identifier", RepositoryService.identifier(repo, c)).add("formatIdentifier", RepositoryService.formatIdentifier(repo, c))
				.add("author", c.author());
		ApiSupport.addNullable(o, "scmid", c.scmid());
		ApiSupport.addInstant(o, "committedOn", c.committedOn());
		if (c.userId() != null && c.userName() != null) {
			o.add("user", Json.createObjectBuilder().add("id", c.userId()).add("name", c.userName()));
		}
		return o;
	}

	/**
	 * {@code format_changeset_comments}: the text formatting when {@code commit_logs_formatting} is
	 * on (the default), else the escaped text.
	 */
	String comments(HttpServletRequest req, AccessControl access, UserAccount user, long projectId, String text) {
		return comments(app(), req, access, user, projectId, text);
	}

	static String comments(org.tamacat.tickets.web.AppContext app, HttpServletRequest req, AccessControl access, UserAccount user, long projectId,
			String text) {
		if (text == null || text.isBlank()) {
			return "";
		}
		if ("0".equals(app.settings().raw("commit_logs_formatting").map(String::strip).orElse("1"))) {
			return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
		}
		return new TextFormatter(app.db(), app.settings()).toHtml(text,
				new FormatContext(access, user, projectId, List.of(), req.getContextPath()).withLocale(WebSession.locale(req)));
	}

	private static int parseInt(String s, int dflt) {
		try {
			return s == null ? dflt : Integer.parseInt(s.strip());
		} catch (NumberFormatException e) {
			return dflt;
		}
	}
}
