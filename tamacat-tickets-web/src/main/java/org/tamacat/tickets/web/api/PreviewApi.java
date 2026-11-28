/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;
import java.util.List;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.format.FormatContext;
import org.tamacat.tickets.format.TextFormatter;
import org.tamacat.tickets.issue.IssueDetailService;
import org.tamacat.tickets.permission.AccessControl;

/**
 * Preview of a text (T-109, Redmine's {@code preview_text}): {@code POST /api/preview}
 * {"text": "...", "issueId": 12} (or {"project": "demo"}). Links are resolved in the issue's
 * project with its attachments; the issue or project must be visible.
 */
@WebServlet(urlPatterns = { "/api/preview" })
public class PreviewApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		var user = user(req);
		JsonObject body = ApiSupport.readObject(req, 1024 * 1024);
		String text = body.containsKey("text") && !body.isNull("text") ? body.getString("text") : "";
		AccessControl access = app().access(user);
		Long projectId = null;
		List<FormatContext.AttachmentRef> attachments = List.of();
		if (body.containsKey("issueId") && !body.isNull("issueId")) {
			long issueId = body.getJsonNumber("issueId").longValue();
			IssueDetailService details = new IssueDetailService(app().db(), app().settings());
			var issue = details.visibleIssue(issueId, access);
			projectId = issue.projectId();
			attachments = details.detail(issueId, access, user).attachments().stream()
					.map(a -> new FormatContext.AttachmentRef(a.id(), a.filename(), a.description(), a.createdOn())).toList();
		} else if (body.containsKey("project") && !body.isNull("project")) {
			projectId = new org.tamacat.tickets.project.ProjectOverviewService(app().db(), app().settings())
					.visibleProject(body.getString("project"), access).id();
		}
		String html = new TextFormatter(app().db(), app().settings())
				.toHtml(text, new FormatContext(access, user, projectId, attachments, req.getContextPath())
						.withLocale(org.tamacat.tickets.web.WebSession.locale(req)));
		ApiSupport.ok(res, Json.createObjectBuilder().add("html", html).build());
	}
}
