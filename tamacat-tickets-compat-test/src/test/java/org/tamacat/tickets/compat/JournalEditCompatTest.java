/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.issue.edit.JournalService;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-107 editing notes against Redmine 7.0.3 ({@code JournalsController#update}): who may edit
 * which journal (visible, edit_issue_notes / edit_own_issue_notes, set_notes_private) and the
 * rows it changes (notes, private_notes, updated_by_id, updated_on).
 */
class JournalEditCompatTest {

	static final String HELPERS = """
			def tt_journal(login, id, attrs)
			  u = User.find_by_login(login); User.current = u
			  j = Journal.visible(u).find_by(id: id)
			  return "notfound" unless j
			  return "forbidden" unless u.allowed_to?(:edit_issue_notes, j.project) || u.allowed_to?(:edit_own_issue_notes, j.project)
			  return "forbidden" unless j.editable_by?(u)
			  j.safe_attributes = attrs.merge("updated_by" => u)
			  j.save
			  "saved"
			end
			""";

	/** One edit: login, journal id, notes (null: unchanged), private flag ("1" / "0" or null). */
	record Edit(String login, long journalId, String notes, String privateNotes) {

		String ruby() {
			List<String> kv = new ArrayList<>();
			if (notes != null) {
				kv.add("\"notes\" => " + IssueEditCompatTest.ruby(notes));
			}
			if (privateNotes != null) {
				kv.add("\"private_notes\" => \"" + privateNotes + "\"");
			}
			return "puts \"OUT:\" + tt_journal(\"" + login + "\", " + journalId + ", {" + String.join(", ", kv) + "})\n";
		}
	}

	@Test
	void sameNoteEditsAsRedmine() {
		Compat compat = Compat.require();
		Compat.Pair p = compat.pair("journal");
		for (String db : List.of(p.redmineDb(), p.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			assertTrue(compat.runner.run(db, IssueQueryCompatTest.ATTRIBUTES).get(0).startsWith("ok"));
			// a developer may edit their own notes; dave's own note in pub
			compat.runner.run(db, """
					developer = Role.where(builtin: 0).order(:id).to_a[1]
					developer.add_permission!(:edit_own_issue_notes)
					developer.remove_permission!(:edit_issue_notes)
					i = Issue.joins(:project).where(projects: {identifier: "pub"}).order(:id).first
					Journal.create!(journalized: i, user: User.find_by_login("dave"), notes: "by dave")
					puts "OUT:ok"
					""");
		}
		List<Long> journals;
		try (RedmineDatabase db = RedmineDatabase.open(compat.config(p.redmineDb(), false))) {
			journals = db.database().queryList(PreparedSql.of("select j.id from journals j join issues i on i.id = j.journalized_id"
					+ " join projects p on p.id = i.project_id where p.identifier in ('pub', 'priv', 'child', 'closed', 'groupproj')"
					+ " order by j.private_notes desc, j.id"), r -> r.getLong(1));
		}
		assertFalse(journals.isEmpty());
		List<Edit> edits = new ArrayList<>();
		for (String login : List.of("carol", "alice", "bob", "dave", "admin")) {
			for (long j : journals.subList(0, Math.min(8, journals.size()))) {
				edits.add(new Edit(login, j, "edited by " + login + " #" + j, null));
			}
		}
		long first = journals.get(0);
		edits.add(new Edit("carol", first, "edited by carol #" + first, null)); // the same again: unchanged
		edits.add(new Edit("carol", first, null, "0")); // private flag
		edits.add(new Edit("alice", first, "", null)); // emptied
		edits.add(new Edit("admin", journals.get(journals.size() - 1), "multi\r\nline", "1"));

		StringBuilder ruby = new StringBuilder(HELPERS);
		edits.forEach(e -> ruby.append(e.ruby()));
		Compat.Run byRedmine = compat.redmineWithOutput(p, ruby.toString());
		List<String> results = new ArrayList<>();
		List<String> byTickets = compat.tickets(p, db -> {
			JournalService service = new JournalService(db.database(), Clock.systemUTC());
			UserRepository users = new UserRepository(db.database());
			for (Edit e : edits) {
				try {
					service.update(e.journalId(), users.findByLogin(e.login()).orElseThrow(), e.notes(),
							e.privateNotes() == null ? null : e.privateNotes().equals("1"));
					results.add("saved");
				} catch (NotFoundException ex) {
					results.add("notfound");
				} catch (ForbiddenException ex) {
					results.add("forbidden");
				}
			}
		});
		List<String> labeled = new ArrayList<>();
		for (int i = 0; i < edits.size(); i++) {
			labeled.add(edits.get(i).login() + " #" + edits.get(i).journalId() + " " + byRedmine.out().get(i));
		}
		List<String> ours = new ArrayList<>();
		for (int i = 0; i < edits.size(); i++) {
			ours.add(edits.get(i).login() + " #" + edits.get(i).journalId() + " " + results.get(i));
		}
		assertEquals(labeled, ours);
		assertTrue(labeled.stream().anyMatch(s -> s.endsWith("saved")) && labeled.stream().anyMatch(s -> !s.endsWith("saved")),
				"the scenario has both allowed and refused edits");
		assertEquals(byRedmine.diff(), byTickets);
	}
}
