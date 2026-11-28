/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.edit;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.user.UserAccount;

/**
 * Editing the notes of a journal (T-107), as Redmine's {@code JournalsController#update}: the
 * journal must be visible ({@code Journal.visible}), the user needs {@code edit_issue_notes} (or
 * {@code edit_own_issue_notes} for their own notes); {@code private_notes} needs
 * {@code set_notes_private}. The journal records who changed it ({@code updated_by_id},
 * {@code updated_on}). Emptied notes stay as a row (Redmine 7 does not delete it; the history hides it).
 */
public final class JournalService {

	/** The journal row this service reads and writes. */
	record JournalRow(long id, long issueId, long projectId, long userId, String notes, boolean privateNotes, Long updatedById) {
	}

	private final Database db;
	private final Clock clock;

	public JournalService(Database db, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	/** Journal#editable_by?: a signed-in user with edit_issue_notes, or edit_own_issue_notes on their own journal. */
	public static boolean editableBy(AccessControl access, UserAccount user, long projectId, long journalUserId) {
		return user != null && (access.allowedTo("edit_issue_notes", projectId)
				|| (journalUserId == user.id() && access.allowedTo("edit_own_issue_notes", projectId)));
	}

	/**
	 * Changes the notes and / or the private flag; {@code null} leaves a value as it is.
	 * Not visible (or not found): 404; not allowed: 403.
	 */
	public void update(long journalId, UserAccount user, String notes, Boolean privateNotes) {
		AccessControl access = AccessControl.forUser(db, user);
		JournalRow j = visible(journalId, access, user).orElseThrow(() -> new NotFoundException("journal " + journalId));
		// authorize: one of the permissions of journals#update; then editable_by?
		if (!access.allowedTo("edit_issue_notes", j.projectId()) && !access.allowedTo("edit_own_issue_notes", j.projectId())) {
			throw new ForbiddenException();
		}
		if (!editableBy(access, user, j.projectId(), j.userId())) {
			throw new ForbiddenException();
		}
		String newNotes = notes == null ? j.notes() : notes;
		boolean newPrivate = privateNotes != null && access.allowedTo("set_notes_private", j.projectId()) ? privateNotes : j.privateNotes();
		boolean changed = !Objects.equals(newNotes, j.notes()) || newPrivate != j.privateNotes()
				|| !Objects.equals(j.updatedById(), user.id());
		if (!changed) {
			return;
		}
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		db.update(PreparedSql.of("update journals set notes = ?, private_notes = ?, updated_by_id = ?, updated_on = ? where id = ?",
				newNotes == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : newNotes, newPrivate, user.id(), now, journalId));
	}

	/** Journal.visible(user): the issue is visible and the notes are public, the user's own or allowed. */
	private Optional<JournalRow> visible(long journalId, AccessControl access, UserAccount user) {
		SqlFragment privateOk = access.projectCondition("view_private_notes", true);
		SqlFragment where = SqlFragment.join("AND", List.of(
				SqlFragment.of("journals.id = ? AND journals.journalized_type = ?", journalId, "Issue"),
				access.issueVisibleCondition(),
				SqlFragment.of("(journals.private_notes = ? OR journals.user_id = ? OR (" + privateOk.sql() + "))",
						concat(false, user == null ? -1L : user.id(), privateOk.args()))));
		return db.queryOne(where.toSql("select journals.id, journals.journalized_id, issues.project_id, journals.user_id, journals.notes,"
				+ " journals.private_notes, journals.updated_by_id from journals join issues on issues.id = journals.journalized_id"
				+ " join projects on projects.id = issues.project_id where"),
				r -> new JournalRow(r.getLong("id"), r.getLong("journalized_id"), r.getLong("project_id"), r.getLong("user_id"),
						r.getString("notes"), r.getBoolean("private_notes"), r.getNullableLong("updated_by_id")));
	}

	private static Object[] concat(Object a, Object b, List<Object> rest) {
		Object[] out = new Object[rest.size() + 2];
		out[0] = a;
		out[1] = b;
		for (int i = 0; i < rest.size(); i++) {
			out[i + 2] = rest.get(i);
		}
		return out;
	}
}
