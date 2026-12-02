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

import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.project.ProjectSettingsService;

/**
 * Memberships of a project (T-208, Redmine's {@code MembersController}; adding is
 * {@code POST /api/projects/{id}/memberships}).
 * <pre>
 * PUT    /api/memberships/{id}   {"role_ids": [...]}   the roles the user manages; inherited roles stay
 * DELETE /api/memberships/{id}                         a member without inherited roles, of roles the user manages
 * </pre>
 */
@WebServlet(urlPatterns = "/api/memberships/*")
public class MembershipsApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	private ProjectSettingsService service() {
		return new ProjectSettingsService(app().db(), app().settings(), app().clock());
	}

	@Override
	protected void doPut(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getPathInfo());
		}
		JsonObject body = ApiSupport.readObject(req);
		service().updateMember(id(seg[0]), user(req), ProjectsApi.strings(body, "role_ids"));
		ApiSupport.ok(res, Json.createObjectBuilder().add("id", id(seg[0])).build());
	}

	@Override
	protected void doDelete(HttpServletRequest req, HttpServletResponse res) throws IOException {
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getPathInfo());
		}
		service().removeMember(id(seg[0]), user(req));
		ApiSupport.ok(res, Json.createObjectBuilder().add("deleted", true).build());
	}
}
