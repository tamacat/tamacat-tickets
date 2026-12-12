/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.tickets.common.LogText;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;

/**
 * The resources of the REST API and their handlers (Redmine's routes with {@code format: json}).
 * Path parameters are the regular expression's groups.
 */
final class RestApi {

	private static final Logger LOG = LoggerFactory.getLogger(RestApi.class);

	@FunctionalInterface
	interface Handler {
		void handle(Rest rest, String[] params) throws IOException;
	}

	private record Entry(String method, Pattern pattern, Handler handler) {
	}

	record Route(Handler handler, String[] params) {
	}

	/** A resource of the API asked for with a method it does not have. */
	static final Route NO_ROUTE = new Route((r, p) -> {
		throw RestStatus.notFound();
	}, new String[0]);

	/** A project in a path: an identifier or an id (Rails' default segment: no "/" or "."). */
	private static final String P = "([^/.]+)";
	private static final List<Entry> ROUTES = new ArrayList<>();

	static {
		get("/issues.json", (r, p) -> RestIssues.index(r, null));
		get("/projects/" + P + "/issues.json", (r, p) -> RestIssues.index(r, p[0]));
		get("/issues/([^/.]+).json", (r, p) -> RestIssues.show(r, p[0]));

		get("/projects.json", (r, p) -> RestProjects.index(r));
		get("/projects/" + P + ".json", (r, p) -> RestProjects.show(r, p[0]));

		get("/users/current.json", (r, p) -> RestUsers.show(r, null));
		get("/users/([^/.]+).json", (r, p) -> RestUsers.show(r, p[0]));

		get("/issue_statuses.json", (r, p) -> RestMasters.statuses(r));
		get("/trackers.json", (r, p) -> RestMasters.trackers(r));
		get("/enumerations/([^/.]+).json", (r, p) -> RestMasters.enumerations(r, p[0]));
		get("/custom_fields.json", (r, p) -> RestMasters.customFields(r));
		get("/roles.json", (r, p) -> RestMasters.roles(r));
		get("/roles/([^/.]+).json", (r, p) -> RestMasters.role(r, p[0]));

		get("/projects/" + P + "/memberships.json", (r, p) -> RestProjectItems.memberships(r, p[0]));
		get("/memberships/([^/.]+).json", (r, p) -> RestProjectItems.membership(r, p[0]));
		get("/projects/" + P + "/versions.json", (r, p) -> RestProjectItems.versions(r, p[0]));
		get("/versions/([^/.]+).json", (r, p) -> RestProjectItems.version(r, p[0]));
		get("/projects/" + P + "/issue_categories.json", (r, p) -> RestProjectItems.categories(r, p[0]));
		get("/issue_categories/([^/.]+).json", (r, p) -> RestProjectItems.category(r, p[0]));

		get("/projects/" + P + "/files.json", (r, p) -> RestFiles.index(r, p[0]));
		post("/projects/" + P + "/files.json", (r, p) -> RestFiles.create(r, p[0]));
		get("/news.json", (r, p) -> RestNews.index(r, null));
		get("/projects/" + P + "/news.json", (r, p) -> RestNews.index(r, p[0]));
		get("/news/([^/.]+).json", (r, p) -> RestNews.show(r, p[0]));
		post("/news.json", (r, p) -> RestNews.create(r, null));
		post("/projects/" + P + "/news.json", (r, p) -> RestNews.create(r, p[0]));
		update("/news/([^/.]+).json", (r, p) -> RestNews.update(r, p[0]));
		delete("/news/([^/.]+).json", (r, p) -> RestNews.destroy(r, p[0]));

		get("/time_entries.json", (r, p) -> RestTimeEntries.index(r, null));
		get("/projects/" + P + "/time_entries.json", (r, p) -> RestTimeEntries.index(r, p[0]));
		get("/time_entries/([^/.]+).json", (r, p) -> RestTimeEntries.show(r, p[0]));

		get("/projects/" + P + "/wiki/index.json", (r, p) -> RestWiki.index(r, p[0]));
		get("/projects/" + P + "/wiki/([^/.]+)/([^/.]+).json", (r, p) -> RestWiki.show(r, p[0], p[1], p[2]));
		get("/projects/" + P + "/wiki/([^/.]+).json", (r, p) -> RestWiki.show(r, p[0], p[1], null));

		get("/attachments/([^/.]+).json", (r, p) -> RestProjectItems.attachment(r, p[0]));

		// ---- writes ----
		post("/issues.json", (r, p) -> RestIssueWrites.create(r, null));
		post("/projects/" + P + "/issues.json", (r, p) -> RestIssueWrites.create(r, p[0]));
		update("/issues/([^/.]+).json", (r, p) -> RestIssueWrites.update(r, p[0]));
		delete("/issues/([^/.]+).json", (r, p) -> RestIssueWrites.destroy(r, p[0]));
		post("/issues/([^/.]+)/watchers.json", (r, p) -> RestIssueWrites.addWatcher(r, p[0]));
		delete("/issues/([^/.]+)/watchers/([^/.]+).json", (r, p) -> RestIssueWrites.removeWatcher(r, p[0], p[1]));
		get("/issues/([^/.]+)/relations.json", (r, p) -> RestIssueWrites.relations(r, p[0]));
		post("/issues/([^/.]+)/relations.json", (r, p) -> RestIssueWrites.createRelation(r, p[0]));
		get("/relations/([^/.]+).json", (r, p) -> RestIssueWrites.relation(r, p[0]));
		delete("/relations/([^/.]+).json", (r, p) -> RestIssueWrites.destroyRelation(r, p[0]));

		post("/uploads.json", (r, p) -> RestUploads.upload(r));
		delete("/attachments/([^/.]+).json", (r, p) -> RestUploads.destroy(r, p[0]));

		post("/time_entries.json", (r, p) -> RestTimeEntryWrites.create(r, null, null));
		post("/projects/" + P + "/time_entries.json", (r, p) -> RestTimeEntryWrites.create(r, p[0], null));
		post("/issues/([^/.]+)/time_entries.json", (r, p) -> RestTimeEntryWrites.create(r, null, p[0]));
		update("/time_entries/([^/.]+).json", (r, p) -> RestTimeEntryWrites.update(r, p[0]));
		delete("/time_entries/([^/.]+).json", (r, p) -> RestTimeEntryWrites.destroy(r, p[0]));

		// resources of Redmine's API that tamacat-tickets does not serve: 404 (not the screens)
		for (String path : new String[] { "/users.json", "/groups.json", "/groups/([^/.]+).json", "/groups/([^/.]+)/users.json",
				"/groups/([^/.]+)/users/([^/.]+).json" }) {
			add("NONE", path, (r, p) -> {
				throw RestStatus.notFound();
			});
		}

		update("/projects/" + P + "/wiki/([^/.]+).json", (r, p) -> RestWikiWrites.update(r, p[0], p[1]));
		delete("/projects/" + P + "/wiki/([^/.]+).json", (r, p) -> RestWikiWrites.destroy(r, p[0], p[1]));
	}

	private static void get(String path, Handler h) {
		add("GET", path, h);
	}

	private static void post(String path, Handler h) {
		add("POST", path, h);
	}

	/** {@code resources}' update: PATCH and PUT. */
	private static void update(String path, Handler h) {
		add("PATCH", path, h);
		add("PUT", path, h);
	}

	private static void delete(String path, Handler h) {
		add("DELETE", path, h);
	}

	private static void add(String method, String path, Handler h) {
		ROUTES.add(new Entry(method, Pattern.compile(path.replace(".json", "\\.json")), h));
	}

	private RestApi() {
	}

	/** The route of a request, or null when the path is not an API resource (the screens handle it). */
	static Route match(String method, String path) {
		if (!path.endsWith(".json") || path.startsWith("/api/") || path.startsWith("/static/")) {
			return null;
		}
		String m = "HEAD".equals(method) ? "GET" : method;
		boolean known = false;
		for (Entry e : ROUTES) {
			Matcher matcher = e.pattern().matcher(path);
			if (matcher.matches()) {
				known = true;
				if (e.method().equals(m)) {
					String[] params = new String[matcher.groupCount()];
					for (int i = 0; i < params.length; i++) {
						params[i] = java.net.URLDecoder.decode(matcher.group(i + 1).replace("+", "%2B"), java.nio.charset.StandardCharsets.UTF_8);
					}
					return new Route(e.handler(), params);
				}
			}
		}
		// a resource with another method: no such route in Redmine either (404 before authentication)
		return known ? NO_ROUTE : null;
	}

	/** Runs the handler: the errors are answered with their status and no body ({@code head}). */
	static void handle(Route route, Rest rest) throws IOException {
		HttpServletResponse res = rest.res;
		org.tamacat.tickets.mail.MailEvents.begin(); // the notifications of what this request writes, as the screens' API
		try {
			route.handler().handle(rest, route.params());
			java.util.List<org.tamacat.tickets.mail.MailEvents.Event> events = org.tamacat.tickets.mail.MailEvents.end();
			if (res.getStatus() < 400) {
				rest.app.mail(events);
			}
		} catch (RestStatus s) {
			res.reset();
			res.setStatus(s.status);
			if (s.status == HttpServletResponse.SC_BAD_REQUEST) {
				// ActionDispatch::Http::Parameters::ParseError: the exceptions app's JSON
				rest.write(400, jakarta.json.Json.createObjectBuilder().add("status", 400).add("error", "Bad Request").build());
			}
		} catch (ValidationException e) {
			rest.validationErrors(e.fieldErrors());
		} catch (ConflictException e) {
			res.reset();
			res.setStatus(HttpServletResponse.SC_CONFLICT);
		} catch (NotFoundException e) {
			res.reset();
			res.setStatus(HttpServletResponse.SC_NOT_FOUND);
		} catch (ForbiddenException e) {
			res.reset();
			res.setStatus(HttpServletResponse.SC_FORBIDDEN);
		} catch (RuntimeException e) {
			LOG.error("REST API failure {} {}", LogText.of(rest.req.getMethod()), LogText.of(rest.req.getRequestURI()), e);
			if (!res.isCommitted()) {
				res.reset();
				res.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
			}
		} finally {
			org.tamacat.tickets.mail.MailEvents.end(); // a failed request sends nothing
		}
	}
}
