/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.project;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;

/**
 * The life of a project as Redmine 7.0.3 (T-302, DESIGN.md 5.20): archive / unarchive (administrators),
 * close / reopen ({@code close_project}) and delete ({@code Project#deletable?}). Deleting marks the
 * project and its subprojects as scheduled for deletion ({@code DestroyProjectJob.schedule}); the job
 * ({@link #perform}) then destroys them with all they hold, in the order of {@code Project#destroy}'s
 * callbacks.
 */
public final class ProjectLifecycleService {

	private static final Logger LOG = LoggerFactory.getLogger(ProjectLifecycleService.class);

	public static final int STATUS_SCHEDULED_FOR_DELETION = 10;

	private final Database db;
	private final Clock clock;
	private final IssueEditService issues;
	private final AttachmentService attachments;

	public ProjectLifecycleService(Database db, SettingsRepository settings, Clock clock, AttachmentService attachments) {
		this.db = Objects.requireNonNull(db, "db");
		this.clock = clock == null ? Clock.systemUTC() : clock;
		this.attachments = attachments;
		this.issues = new IssueEditService(db, settings, this.clock, attachments);
	}

	private Project project(long id) {
		return new ProjectRepository(db).findById(id).orElseThrow(() -> new NotFoundException("project " + id));
	}

	private Instant now() {
		return clock.instant().truncatedTo(ChronoUnit.SECONDS);
	}

	private static AccessControl access(Database db, UserAccount user) {
		return user == null ? AccessControl.anonymous(db) : AccessControl.forUser(db, user);
	}

	private void requireAdmin(UserAccount user) {
		if (user == null || !user.admin()) {
			throw new ForbiddenException();
		}
	}

	// =========================================================================================
	// archive, close
	// =========================================================================================

	/**
	 * {@code Project#archive}: not when an issue outside the subtree has a version of the subtree
	 * (a 409 {@code error.project.cannotArchive}); else the subtree is archived ({@code archive!}:
	 * {@code update_attribute}, updated_on changes on the projects not archived yet).
	 */
	public void archive(long projectId, UserAccount user) {
		requireAdmin(user);
		Project p = project(projectId);
		boolean used = db.queryOne(PreparedSql.of("select count(*) from issues i join projects ip on ip.id = i.project_id"
				+ " where (ip.lft < ? or ip.rgt > ?) and i.fixed_version_id in (select v.id from versions v join projects vp"
				+ " on vp.id = v.project_id where vp.lft >= ? and vp.rgt <= ?)", p.lft(), p.rgt(), p.lft(), p.rgt()), r -> r.getLong(1))
				.orElse(0L) > 0;
		if (used) {
			throw new ConflictException("error.project.cannotArchive");
		}
		Instant now = now();
		db.inTransaction(tx -> {
			archive(tx, p.id(), now);
			return null;
		});
	}

	/**
	 * {@code archive!}: the children first, then {@code update_attribute :status} (a save: updated_on
	 * when the status changes, and {@code save_custom_field_values} creates the missing custom values).
	 */
	private void archive(SqlOperations tx, long projectId, Instant now) {
		for (long child : ids(tx, "select id from projects where parent_id = ? order by lft", projectId)) {
			archive(tx, child, now);
		}
		tx.update(PreparedSql.of("update projects set status = ?, updated_on = ? where id = ? and status <> ?", AccessControl.PROJECT_ARCHIVED,
				now, projectId, AccessControl.PROJECT_ARCHIVED));
		for (long cf : ids(tx, "select id from custom_fields where type = 'ProjectCustomField' and id not in (select custom_field_id"
				+ " from custom_values where customized_type = 'Project' and customized_id = ?) order by position, id", projectId)) {
			tx.insertAndGetKey(PreparedSql.of("insert into custom_values (customized_type, customized_id, custom_field_id, `value`)"
					+ " values (?, ?, ?, ?)", "Project", projectId, cf, ProjectSettingsService.s(null)));
		}
	}

	/** {@code ProjectsController#unarchive}: unless active, the archived ancestors and itself become closed when an ancestor is, else active. */
	public void unarchive(long projectId, UserAccount user) {
		requireAdmin(user);
		Project p = project(projectId);
		if (p.active()) {
			return;
		}
		boolean closedAncestor = db.queryOne(PreparedSql.of("select count(*) from projects where lft < ? and rgt > ? and status = ?", p.lft(),
				p.rgt(), AccessControl.PROJECT_CLOSED), r -> r.getLong(1)).orElse(0L) > 0;
		db.update(PreparedSql.of("update projects set status = ? where lft <= ? and rgt >= ? and status = ?", closedAncestor
				? AccessControl.PROJECT_CLOSED : AccessControl.PROJECT_ACTIVE, p.lft(), p.rgt(), AccessControl.PROJECT_ARCHIVED));
	}

	/** {@code Project#close}: the active projects of the subtree become closed ({@code close_project}). */
	public void close(long projectId, UserAccount user) {
		setStatus(projectId, user, AccessControl.PROJECT_ACTIVE, AccessControl.PROJECT_CLOSED);
	}

	/** {@code Project#reopen}: the closed projects of the subtree become active ({@code close_project}). */
	public void reopen(long projectId, UserAccount user) {
		setStatus(projectId, user, AccessControl.PROJECT_CLOSED, AccessControl.PROJECT_ACTIVE);
	}

	private void setStatus(long projectId, UserAccount user, int from, int to) {
		Project p = project(projectId);
		if (!access(db, user).allowedTo("close_project", p.id())) {
			throw new ForbiddenException();
		}
		db.update(PreparedSql.of("update projects set status = ? where lft >= ? and rgt <= ? and status = ?", to, p.lft(), p.rgt(), from));
	}

	// =========================================================================================
	// delete
	// =========================================================================================

	/** {@code Project#deletable?}: administrators, else delete_project on a project without subprojects. */
	public boolean deletable(Project p, UserAccount user) {
		if (user != null && user.admin()) {
			return true;
		}
		return access(db, user).allowedTo("delete_project", p.id()) && p.rgt() == p.lft() + 1;
	}

	/**
	 * {@code ProjectsController#destroy}: {@code confirm} must be the identifier (not checked for the
	 * API, {@code confirm} null). Marks the subtree as scheduled for deletion
	 * ({@code Project.mark_for_deletion}); the caller runs {@link #perform} in the background.
	 */
	public void schedule(long projectId, UserAccount user, String confirm, boolean api) {
		Project p = project(projectId);
		if (p.status() == STATUS_SCHEDULED_FOR_DELETION) {
			throw new NotFoundException("project " + projectId);
		}
		if (!deletable(p, user)) {
			throw new ForbiddenException();
		}
		if (!api && !p.identifier().equals(confirm)) {
			throw new ConflictException("error.project.confirmIdentifier");
		}
		db.update(PreparedSql.of("update projects set status = ? where lft >= ? and rgt <= ?", STATUS_SCHEDULED_FOR_DELETION, p.lft(), p.rgt()));
	}

	/**
	 * {@code DestroyProjectJob#perform}: as the user (still active), the project (still there and
	 * deletable) is destroyed. Returns whether it was.
	 */
	public boolean perform(long projectId, UserAccount user) {
		boolean active = user != null && db.queryOne(PreparedSql.of("select status from users where id = ?", user.id()), r -> r.getInt(1))
				.orElse(0) == 1;
		if (!active) {
			LOG.info("User check failed: the user triggering project {} destroy is not active", projectId);
			return false;
		}
		Project p = new ProjectRepository(db).findById(projectId).orElse(null);
		if (p == null) {
			LOG.info("Project check failed: project {} has already been deleted", projectId);
			return false;
		}
		if (!deletable(p, user)) {
			LOG.info("Project check failed: user {} lacks permissions to delete project {}", user.id(), projectId);
			return false;
		}
		destroy(projectId, user);
		return true;
	}

	/** {@code Project#destroy}, in one transaction; then the parent journals ({@code after_commit}) and the files. */
	public void destroy(long projectId, UserAccount user) {
		Instant now = now();
		List<AttachmentService.Attachment> files = new ArrayList<>();
		List<long[]> journals = new ArrayList<>();
		db.inTransaction(tx -> {
			destroy(tx, user, projectId, false, now, files, journals);
			return null;
		});
		// after_commit: at the time it runs
		issues.parentJournals(user, journals, now());
		if (attachments != null) {
			files.forEach(attachments::deleteFileIfUnused);
		}
	}

	private void destroy(SqlOperations tx, UserAccount user, long projectId, boolean withoutNestedSetUpdate, Instant now,
			List<AttachmentService.Attachment> files, List<long[]> journals) {
		// destroy_children (ProjectNestedSet: the first before_destroy)
		int[] lr = tx.queryOne(PreparedSql.of("select lft, rgt from projects where id = ?", projectId), r -> new int[] { r.getInt(1),
				r.getInt(2) }).orElse(null);
		if (lr == null) {
			return;
		}
		for (long child : tx.queryList(PreparedSql.of("select id from projects where parent_id = ? order by lft", projectId), r -> r.getLong(1))) {
			destroy(tx, user, child, true, now, files, journals);
		}
		if (!withoutNestedSetUpdate) {
			int shift = lr[1] - lr[0] + 1;
			tx.update(PreparedSql.of("update projects set lft = case when lft > ? then lft - ? else lft end,"
					+ " rgt = case when rgt > ? then rgt - ? else rgt end where lft > ? or rgt > ?", lr[0], shift, lr[0], shift, lr[0], lr[0]));
		}
		// has_many ... dependent, in the order of the associations
		tx.update(PreparedSql.of("delete from enabled_modules where project_id = ?", projectId));
		journals.addAll(issues.destroyProjectIssues(tx, user, projectId, now, files));
		for (long v : ids(tx, "select id from versions where project_id = ? order by id", projectId)) {
			// before_destroy :nullify_projects_default_version; fixed_issues dependent: :nullify
			tx.update(PreparedSql.of("update projects set default_version_id = null where default_version_id = ?", v));
			// (Rails' nullify on a model with optimistic locking: lock_version + 1)
			tx.update(PreparedSql.of("update issues set fixed_version_id = null, lock_version = lock_version + 1 where fixed_version_id = ?", v));
			deleteCustomValues(tx, "Version", v, files);
			files.addAll(deleteAttachments(tx, "Version", v));
			tx.update(PreparedSql.of("delete from versions where id = ?", v));
		}
		for (long t : ids(tx, "select id from time_entries where project_id = ? order by id", projectId)) {
			deleteCustomValues(tx, "TimeEntry", t, files);
			tx.update(PreparedSql.of("delete from time_entries where id = ?", t));
		}
		for (long a : ids(tx, "select id from enumerations where project_id = ? order by position, id", projectId)) {
			deleteCustomValues(tx, "Enumeration", a, files);
			tx.update(PreparedSql.of("delete from enumerations where id = ?", a));
		}
		for (long q : ids(tx, "select id from queries where project_id = ? order by id", projectId)) {
			tx.update(PreparedSql.of("delete from queries_roles where query_id = ?", q));
			tx.update(PreparedSql.of("update projects set default_issue_query_id = null where default_issue_query_id = ?", q));
			tx.update(PreparedSql.of("delete from queries where id = ?", q));
		}
		for (long d : ids(tx, "select id from documents where project_id = ? order by id", projectId)) {
			files.addAll(deleteAttachments(tx, "Document", d));
			deleteCustomValues(tx, "Document", d, files);
			tx.update(PreparedSql.of("delete from documents where id = ?", d));
		}
		for (long n : ids(tx, "select id from news where project_id = ? order by id", projectId)) {
			// comments: delete_all (their reactions stay)
			tx.update(PreparedSql.of("delete from comments where commented_type = ? and commented_id = ?", "News", n));
			files.addAll(deleteAttachments(tx, "News", n));
			deleteWatchable(tx, "News", n);
			tx.update(PreparedSql.of("delete from news where id = ?", n));
		}
		tx.update(PreparedSql.of("delete from issue_categories where project_id = ?", projectId));
		for (long b : ids(tx, "select id from boards where project_id = ? order by position, id", projectId)) {
			for (long m : ids(tx, "select id from messages where board_id = ? order by id", b)) {
				files.addAll(deleteAttachments(tx, "Message", m));
				deleteWatchable(tx, "Message", m);
				tx.update(PreparedSql.of("delete from messages where id = ?", m));
			}
			tx.update(PreparedSql.of("delete from watchers where watchable_type = ? and watchable_id = ?", "Board", b));
			tx.update(PreparedSql.of("update boards set parent_id = null where parent_id = ?", b));
			tx.update(PreparedSql.of("delete from boards where id = ?", b));
		}
		for (long r : ids(tx, "select id from repositories where project_id = ? order by id", projectId)) {
			// Repository#clear_changesets
			String in = " where changeset_id in (select id from changesets where repository_id = " + r + ")";
			tx.update(PreparedSql.of("delete from changes" + in));
			tx.update(PreparedSql.of("delete from changesets_issues" + in));
			tx.update(PreparedSql.of("delete from changeset_parents" + in));
			tx.update(PreparedSql.of("delete from changesets where repository_id = ?", r));
			tx.update(PreparedSql.of("delete from repositories where id = ?", r));
		}
		for (long w : ids(tx, "select id from wikis where project_id = ? order by id", projectId)) {
			for (Object[] page : tx.queryList(PreparedSql.of("select id, title from wiki_pages where wiki_id = ? order by id", w),
					r -> new Object[] { r.getLong(1), r.getString(2) })) {
				long pageId = (Long) page[0];
				tx.update(PreparedSql.of("delete from wiki_content_versions where wiki_content_id in (select id from wiki_contents"
						+ " where page_id = ?)", pageId));
				tx.update(PreparedSql.of("delete from wiki_contents where page_id = ?", pageId));
				files.addAll(deleteAttachments(tx, "WikiPage", pageId));
				tx.update(PreparedSql.of("delete from watchers where watchable_type = ? and watchable_id = ?", "WikiPage", pageId));
				tx.update(PreparedSql.of("update wiki_pages set parent_id = null where parent_id = ?", pageId));
				tx.update(PreparedSql.of("delete from wiki_redirects where redirects_to_wiki_id = ? and redirects_to = ?", w, page[1]));
				tx.update(PreparedSql.of("delete from wiki_pages where id = ?", pageId));
			}
			// Wiki#delete_redirects
			tx.update(PreparedSql.of("delete from wiki_redirects where wiki_id = ?", w));
			tx.update(PreparedSql.of("delete from wiki_redirects where redirects_to_wiki_id = ?", w));
			tx.update(PreparedSql.of("delete from watchers where watchable_type = ? and watchable_id = ?", "Wiki", w));
			tx.update(PreparedSql.of("delete from wikis where id = ?", w));
		}
		// acts_as_attachable, acts_as_customizable, before_destroy :delete_all_members
		files.addAll(deleteAttachments(tx, "Project", projectId));
		deleteCustomValues(tx, "Project", projectId, files);
		tx.update(PreparedSql.of("delete from member_roles where member_id in (select id from members where project_id = ?)", projectId));
		tx.update(PreparedSql.of("delete from members where project_id = ?", projectId));
		// has_and_belongs_to_many
		tx.update(PreparedSql.of("delete from projects_trackers where project_id = ?", projectId));
		tx.update(PreparedSql.of("delete from custom_fields_projects where project_id = ?", projectId));
		tx.update(PreparedSql.of("delete from projects_webhooks where project_id = ?", projectId));
		tx.update(PreparedSql.of("delete from projects where id = ?", projectId));
	}

	private static List<Long> ids(SqlOperations tx, String sql, long id) {
		return tx.queryList(PreparedSql.of(sql, id), r -> r.getLong(1));
	}

	/** acts_as_watchable and the reactions: delete_all. */
	private static void deleteWatchable(SqlOperations tx, String type, long id) {
		tx.update(PreparedSql.of("delete from watchers where watchable_type = ? and watchable_id = ?", type, id));
		tx.update(PreparedSql.of("delete from reactions where reactable_type = ? and reactable_id = ?", type, id));
	}

	/** acts_as_customizable: the custom values, then the attachments of the attachment fields. */
	private static void deleteCustomValues(SqlOperations tx, String type, long id, List<AttachmentService.Attachment> files) {
		List<Long> attachmentValues = tx.queryList(PreparedSql.of("select cv.id from custom_values cv join custom_fields f on f.id"
				+ " = cv.custom_field_id where cv.customized_type = ? and cv.customized_id = ? and f.field_format = ?", type, id, "attachment"),
				r -> r.getLong(1));
		tx.update(PreparedSql.of("delete from custom_values where customized_type = ? and customized_id = ?", type, id));
		for (long cv : attachmentValues) {
			files.addAll(deleteAttachments(tx, "CustomValue", cv));
		}
	}

	private static List<AttachmentService.Attachment> deleteAttachments(SqlOperations tx, String type, long id) {
		List<AttachmentService.Attachment> list = tx.queryList(SqlFragment.of("container_type = ? and container_id = ?", type, id)
				.toSql("select id, disk_directory, disk_filename from attachments where").append("order by id"),
				x -> new AttachmentService.Attachment(x.getLong(1), null, type, null, x.getString(3), 0, null, null, 0, null, null,
						x.getString(2)));
		for (AttachmentService.Attachment a : list) {
			tx.update(PreparedSql.of("delete from attachments where id = ?", a.id()));
		}
		return list;
	}
}
