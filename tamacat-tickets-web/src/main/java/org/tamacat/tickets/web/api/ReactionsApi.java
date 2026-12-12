/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.io.IOException;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.reaction.ReactionService;
import org.tamacat.tickets.user.UserAccount;

/**
 * Reactions (T-501), Redmine's {@code ReactionsController}:
 * <pre>
 * POST   /api/reactions        {"objectType":"Issue"|"Journal","objectId":1}  the object's reaction after
 * DELETE /api/reactions/{id}?objectType=..&amp;objectId=..                     the user's own reaction only
 * </pre>
 * Answers {@code {"count":2,"names":["..."],"reactionId":5,"editable":true}}; 403 when reactions
 * are off or the object is not visible or its project not active.
 */
@WebServlet(urlPatterns = { "/api/reactions", "/api/reactions/*" })
public class ReactionsApi extends ApiServlet {

	private static final long serialVersionUID = 1L;

	@Override
	protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		if (segments(req).length != 0) {
			throw new NotFoundException(req.getPathInfo());
		}
		JsonObject body = ApiSupport.readObject(req);
		String type = type(ApiSupport.str(body, "objectType"));
		long id = body.get("objectId") instanceof jakarta.json.JsonNumber n ? n.longValue() : id(String.valueOf(ApiSupport.str(body, "objectId")));
		AccessControl access = app().access(user);
		ReactionService s = service(app());
		ApiSupport.ok(res, json(s.react(access, user, type, id), true));
	}

	@Override
	protected void doDelete(HttpServletRequest req, HttpServletResponse res) throws IOException {
		UserAccount user = user(req);
		String[] seg = segments(req);
		if (seg.length != 1) {
			throw new NotFoundException(req.getPathInfo());
		}
		String type = type(req.getParameter("objectType"));
		long id = id(String.valueOf(req.getParameter("objectId")));
		AccessControl access = app().access(user);
		ApiSupport.ok(res, json(service(app()).unreact(access, user, type, id, id(seg[0])), true));
	}

	static ReactionService service(org.tamacat.tickets.web.AppContext app) {
		return new ReactionService(app.db(), app.settings(), app.clock());
	}

	/** REACTABLE_TYPES that exist here; anything else is not found. */
	private static String type(String t) {
		if (ReactionService.ISSUE.equals(t) || ReactionService.JOURNAL.equals(t) || ReactionService.NEWS.equals(t)
				|| ReactionService.COMMENT.equals(t) || ReactionService.MESSAGE.equals(t)) {
			return t;
		}
		throw new NotFoundException("reactable " + t);
	}

	static JsonObject json(ReactionService.Detail d, boolean editable) {
		JsonArrayBuilder names = Json.createArrayBuilder();
		d.names().forEach(names::add);
		JsonObjectBuilder b = Json.createObjectBuilder().add("count", d.count()).add("names", names).add("editable", editable);
		if (d.ownReactionId() == null) {
			b.addNull("reactionId");
		} else {
			b.add("reactionId", d.ownReactionId());
		}
		return b.build();
	}
}
