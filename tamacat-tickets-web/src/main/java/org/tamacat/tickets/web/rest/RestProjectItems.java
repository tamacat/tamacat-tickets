/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;

import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.master.Masters.Version;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.project.ProjectRepository;

/**
 * Memberships, versions, issue categories and attachments ({@code MembersController},
 * {@code VersionsController}, {@code IssueCategoriesController}, {@code AttachmentsController#show}).
 */
final class RestProjectItems {

	private RestProjectItems() {
	}

	// ---- memberships -----------------------------------------------------------------------

	private record Member(long id, long projectId, String projectName, long principalId, String principalType) {
	}

	private static final String MEMBER_SQL = "select m.id, m.project_id, p.name, m.user_id, u.type from members m"
			+ " join projects p on p.id = m.project_id join users u on u.id = m.user_id";

	private static Member member(org.tamacat.sql.Row x) throws java.sql.SQLException {
		return new Member(x.getLong(1), x.getLong(2), x.getString(3), x.getLong(4), x.getString(5));
	}

	/** {@code @project.memberships} (all principals) by id, with offset / limit. */
	static void memberships(Rest r, String key) throws IOException {
		Project p = r.project(key, "view_members");
		long[] ol = r.offsetAndLimit();
		long total = r.db().queryOne(PreparedSql.of("select count(*) from members m join users u on u.id = m.user_id where m.project_id = ?",
				p.id()), x -> x.getLong(1)).orElse(0L);
		List<Member> members = r.db().queryList(PreparedSql.of(MEMBER_SQL + " where m.project_id = ? order by m.id limit ? offset ?", p.id(),
				ol[1], ol[0]), RestProjectItems::member);
		JsonArrayBuilder a = Json.createArrayBuilder();
		members.forEach(m -> a.add(membership(r, m)));
		JsonObjectBuilder root = Json.createObjectBuilder().add("memberships", a);
		r.meta(root, total, ol[0], ol[1]);
		r.ok(root.build());
	}

	static void membership(Rest r, String id) throws IOException {
		Member m = r.db().queryOne(PreparedSql.of(MEMBER_SQL + " where m.id = ?", RestIssues.id(id)), RestProjectItems::member)
				.orElseThrow(RestStatus::notFound);
		if (!r.access.allowedTo("view_members", m.projectId())) {
			throw RestStatus.forbidden();
		}
		r.ok(Json.createObjectBuilder().add("membership", membership(r, m)).build());
	}

	/** The principal's class name underscored: user, group, group_anonymous, group_non_member. */
	private static String principalKey(String type) {
		return switch (type) {
		case "Group" -> "group";
		case "GroupAnonymous" -> "group_anonymous";
		case "GroupNonMember" -> "group_non_member";
		default -> "user";
		};
	}

	private static JsonObjectBuilder membership(Rest r, Member m) {
		return Json.createObjectBuilder().add("id", m.id()).add("project", Rest.idName(m.projectId(), m.projectName()))
				.add(principalKey(m.principalType()), Rest.idName(m.principalId(), r.name(m.principalId())))
				.add("roles", RestUsers.memberRoles(r, m.id()));
	}

	// ---- versions --------------------------------------------------------------------------

	/** {@code @project.shared_versions} (in id order: the API does not sort them). */
	static void versions(Rest r, String key) throws IOException {
		Project p = r.project(key, "view_issues");
		List<Version> versions = new ArrayList<>(new MasterRepository(r.db()).sharedVersions(p.id()));
		versions.sort(Comparator.comparingLong(Version::id));
		JsonArrayBuilder a = Json.createArrayBuilder();
		versions.forEach(v -> a.add(version(r, v, false)));
		JsonObjectBuilder root = Json.createObjectBuilder().add("versions", a);
		r.meta(root, versions.size(), null, null);
		r.ok(root.build());
	}

	static void version(Rest r, String id) throws IOException {
		long versionId = RestIssues.id(id);
		long projectId = r.db().queryOne(PreparedSql.of("select project_id from versions where id = ?", versionId), x -> x.getLong(1))
				.orElseThrow(RestStatus::notFound);
		if (!r.access.allowedTo("view_issues", projectId)) {
			throw RestStatus.forbidden();
		}
		Version v = new MasterRepository(r.db()).versions(projectId).stream().filter(x -> x.id() == versionId).findFirst()
				.orElseThrow(RestStatus::notFound);
		r.ok(Json.createObjectBuilder().add("version", version(r, v, true)).build());
	}

	private static JsonObjectBuilder version(Rest r, Version v, boolean show) {
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", v.id());
		new ProjectRepository(r.db()).findById(v.projectId()).ifPresent(p -> o.add("project", Rest.idName(p.id(), p.name())));
		o.add("name", v.name());
		Rest.text(o, "description", v.description());
		Rest.text(o, "status", v.status());
		Rest.date(o, "due_date", v.effectiveDate());
		Rest.text(o, "sharing", v.sharing());
		Rest.text(o, "wiki_page_title", v.wikiPageTitle());
		if (show && r.access.allowedTo("view_time_entries", v.projectId())) {
			// visible_fixed_issues.estimated_hours, and spent_hours of all the version's issues
			SqlFragment visible = r.access.issueVisibleCondition();
			List<Object> args = new ArrayList<>(visible.args());
			args.add(v.id());
			String estimated = r.db().queryOne(PreparedSql.of("select sum(issues.estimated_hours) from issues join projects"
					+ " on projects.id = issues.project_id where " + visible.sql() + " and issues.fixed_version_id = ?", args.toArray()),
					x -> x.getString(1)).orElse(null);
			String spent = r.db().queryOne(PreparedSql.of("select sum(t.hours) from time_entries t join issues i on i.id = t.issue_id"
					+ " where i.fixed_version_id = ?", v.id()), x -> x.getString(1)).orElse(null);
			o.add("estimated_hours", Rest.rubyFloat(estimated == null ? 0.0 : Double.parseDouble(estimated)));
			o.add("spent_hours", Rest.rubyFloat(spent == null ? 0.0 : Double.parseDouble(spent)));
		}
		MasterRepository masters = new MasterRepository(r.db());
		List<CustomField> fields = masters.customFields("VersionCustomField");
		r.customFields(o, "Version", v.id(), fields, cf -> masters.visibleBy(cf, v.projectId(), r.access));
		Rest.time(o, "created_on", v.createdOn());
		Rest.time(o, "updated_on", v.updatedOn());
		return o;
	}

	// ---- issue categories ------------------------------------------------------------------

	private record Category(long id, long projectId, String projectName, String name, Long assignedToId) {
	}

	private static final String CATEGORY_SQL = "select c.id, c.project_id, p.name, c.name, c.assigned_to_id from issue_categories c"
			+ " join projects p on p.id = c.project_id";

	private static Category category(org.tamacat.sql.Row x) throws java.sql.SQLException {
		return new Category(x.getLong(1), x.getLong(2), x.getString(3), x.getString(4), x.getNullableLong("assigned_to_id"));
	}

	static void categories(Rest r, String key) throws IOException {
		Project p = r.project(key, "view_issues");
		List<Category> list = r.db().queryList(PreparedSql.of(CATEGORY_SQL + " where c.project_id = ? order by c.name, c.id", p.id()),
				RestProjectItems::category);
		JsonArrayBuilder a = Json.createArrayBuilder();
		list.forEach(c -> a.add(category(r, c)));
		JsonObjectBuilder root = Json.createObjectBuilder().add("issue_categories", a);
		r.meta(root, list.size(), null, null);
		r.ok(root.build());
	}

	static void category(Rest r, String id) throws IOException {
		Category c = r.db().queryOne(PreparedSql.of(CATEGORY_SQL + " where c.id = ?", RestIssues.id(id)), RestProjectItems::category)
				.orElseThrow(RestStatus::notFound);
		if (!r.access.allowedTo("view_issues", c.projectId())) {
			throw RestStatus.forbidden();
		}
		r.ok(Json.createObjectBuilder().add("issue_category", category(r, c)).build());
	}

	private static JsonObjectBuilder category(Rest r, Category c) {
		JsonObjectBuilder o = Json.createObjectBuilder().add("id", c.id()).add("project", Rest.idName(c.projectId(), c.projectName()))
				.add("name", c.name());
		r.principal(o, "assigned_to", c.assignedToId());
		return o;
	}

	// ---- attachments -----------------------------------------------------------------------

	/** {@code AttachmentsController#show}: 404 when unknown or its file is missing, 403 when not visible. */
	static void attachment(Rest r, String id) throws IOException {
		long attachmentId = RestIssues.id(id);
		AttachmentService service = r.app.attachments();
		AttachmentService.Attachment a = service.find(attachmentId).orElseThrow(RestStatus::notFound);
		// file_readable comes first: a missing file is 404
		if (a.diskFilename() == null || a.diskFilename().isEmpty() || !service.storage().exists(a.diskDirectory(), a.diskFilename())) {
			throw RestStatus.notFound();
		}
		if (!service.visible(a, r.access, r.user)) {
			throw RestStatus.forbidden();
		}
		Rest.AttachmentRow row = r.db().queryOne(PreparedSql.of("select " + Rest.ATTACHMENT_COLUMNS + " from attachments a where a.id = ?",
				attachmentId), Rest::attachmentRow).orElseThrow(RestStatus::notFound);
		r.ok(Json.createObjectBuilder().add("attachment", r.attachment(row)).build());
	}
}
