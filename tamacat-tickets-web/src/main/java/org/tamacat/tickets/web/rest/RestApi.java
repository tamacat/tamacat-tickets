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
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;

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

		get("/time_entries.json", (r, p) -> RestTimeEntries.index(r, null));
		get("/projects/" + P + "/time_entries.json", (r, p) -> RestTimeEntries.index(r, p[0]));
		get("/time_entries/([^/.]+).json", (r, p) -> RestTimeEntries.show(r, p[0]));

		get("/projects/" + P + "/wiki/index.json", (r, p) -> RestWiki.index(r, p[0]));
		get("/projects/" + P + "/wiki/([^/.]+)/([^/.]+).json", (r, p) -> RestWiki.show(r, p[0], p[1], p[2]));
		get("/projects/" + P + "/wiki/([^/.]+).json", (r, p) -> RestWiki.show(r, p[0], p[1], null));

		get("/attachments/([^/.]+).json", (r, p) -> RestProjectItems.attachment(r, p[0]));
	}

	private static void get(String path, Handler h) {
		ROUTES.add(new Entry("GET", Pattern.compile(path.replace(".json", "\\.json")), h));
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
		try {
			route.handler().handle(rest, route.params());
		} catch (RestStatus s) {
			res.reset();
			res.setStatus(s.status);
		} catch (NotFoundException e) {
			res.reset();
			res.setStatus(HttpServletResponse.SC_NOT_FOUND);
		} catch (ForbiddenException e) {
			res.reset();
			res.setStatus(HttpServletResponse.SC_FORBIDDEN);
		} catch (RuntimeException e) {
			LOG.error("REST API failure {} {}", rest.req.getMethod(), rest.req.getRequestURI(), e);
			if (!res.isCommitted()) {
				res.reset();
				res.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
			}
		}
	}
}
