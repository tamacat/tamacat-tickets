/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.storage.LocalAttachmentStorage;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-108 attachments against Redmine 7.0.3 (golden master): uploads (a row without container,
 * the disk file name, SHA-256, content type, a denied extension, a file identical to an earlier
 * one), attaching uploads when an issue is created or updated (journal "File added"), deleting
 * (journal "File deleted") and who may do it. The files themselves go to each side's own storage.
 */
class AttachmentCompatTest {

	static final String HELPERS = """
			require "active_support/testing/time_helpers"
			include ActiveSupport::Testing::TimeHelpers
			def tt_upload(login, filename, content, content_type)
			  u = User.find_by_login(login); User.current = u
			  return "forbidden" unless u.allowed_to?({controller: "attachments", action: "upload"}, nil, global: true)
			  a = Attachment.new(file: content)
			  a.author = u
			  a.filename = filename.presence || Redmine::Utils.random_hex(16)
			  a.content_type = content_type.presence
			  a.save ? "saved #{a.token}" : "errors " + a.errors.attribute_names.map(&:to_s).sort.join(",")
			end
			def tt_create(login, project, attrs)
			  u = User.find_by_login(login); User.current = u
			  i = Issue.new
			  i.project = Project.find_by_identifier(project)
			  i.author ||= u
			  attrs = attrs.dup
			  uploads = attrs.delete("uploads")
			  i.safe_attributes = attrs
			  i.tracker ||= i.allowed_target_trackers.first
			  i.save_attachments(uploads)
			  i.save ? "saved #{i.id}" : "errors " + i.errors.attribute_names.map(&:to_s).sort.join(",")
			end
			def tt_update(login, id, attrs)
			  u = User.find_by_login(login); User.current = u
			  i = Issue.find(id)
			  return "forbidden" unless i.visible?(u) && i.editable?(u)
			  i.init_journal(u)
			  attrs = attrs.dup
			  uploads = attrs.delete("uploads")
			  i.safe_attributes = attrs
			  i.save_attachments(uploads) if i.attachments_addable?
			  i.save ? "saved #{i.id}" : "errors " + i.errors.attribute_names.map(&:to_s).sort.join(",")
			end
			def tt_delete(login, id)
			  u = User.find_by_login(login); User.current = u
			  a = Attachment.find_by(id: id)
			  return "notfound" unless a
			  return "forbidden" unless a.deletable?(u)
			  a.container.init_journal(u) if a.container.respond_to?(:init_journal)
			  a.container ? a.container.attachments.delete(a) : a.destroy
			  "deleted"
			end
			""";

	private Compat compat;
	private Compat.Pair pair;
	private Path files;
	private final List<String> differences = new ArrayList<>();

	private interface Op {
		String run(RedmineDatabase db, AttachmentService attachments, IssueEditService issues, UserAccount user) throws IOException;
	}

	private String step(String name, String login, String rubyCall, Op ours) {
		Compat.Run byRedmine = compat.redmineWithOutput(pair, HELPERS + "travel_to(Time.now.change(usec: 0)) { puts \"OUT:\" + "
				+ rubyCall + " }\n");
		String redmineOut = byRedmine.out().isEmpty() ? "(nothing)" : byRedmine.out().get(byRedmine.out().size() - 1);
		String[] result = new String[1];
		List<String> byTickets = compat.tickets(pair, db -> {
			SettingsRepository settings = new SettingsRepository(db.database());
			AttachmentService attachments = new AttachmentService(db.database(), settings, new LocalAttachmentStorage(files),
					Clock.systemUTC());
			IssueEditService issues = new IssueEditService(db.database(), settings, Clock.systemUTC(), attachments);
			UserAccount user = new UserRepository(db.database()).findByLogin(login).orElseThrow();
			try {
				result[0] = ours.run(db, attachments, issues, user);
			} catch (ValidationException e) {
				result[0] = "errors " + String.join(",", new TreeSet<>(e.fieldErrors().keySet()));
			} catch (ForbiddenException e) {
				result[0] = "forbidden";
			} catch (NotFoundException e) {
				result[0] = "notfound";
			} catch (IOException e) {
				throw new java.io.UncheckedIOException(e);
			}
		});
		if (!redmineOut.equals(result[0])) {
			differences.add(name + " result\n    redmine: " + redmineOut + "\n    tickets: " + result[0]);
		}
		if (!byRedmine.diff().equals(byTickets)) {
			differences.add(name + " changes\n    redmine: " + String.join("\n             ", byRedmine.diff())
					+ "\n    tickets: " + String.join("\n             ", byTickets));
		}
		return redmineOut;
	}

	private String upload(String name, String login, String filename, String content, String contentType) {
		String ruby = "tt_upload(" + IssueEditCompatTest.ruby(login) + ", " + IssueEditCompatTest.ruby(filename) + ", "
				+ IssueEditCompatTest.ruby(content) + ", " + (contentType == null ? "nil" : IssueEditCompatTest.ruby(contentType)) + ")";
		return step(name, login, ruby, (db, a, i, u) -> "saved " + a.upload(u, filename, contentType,
				new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8))).token());
	}

	@Test
	void sameAttachmentsAsRedmine() throws IOException {
		compat = Compat.require();
		pair = compat.pair("attach");
		files = Files.createTempDirectory("ttkt-files");
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			compat.runner.run(db, "Setting.notified_events = []\nSetting.attachment_extensions_denied = 'exe, .bat'\nputs 'OUT:ok'");
		}
		String t1 = upload("upload", "carol", "report.txt", "hello", null).substring(6);
		String t2 = upload("upload japanese name", "carol", "報告書 (案).pdf", "%PDF-1.4 test", "application/pdf").substring(6);
		upload("upload denied extension", "carol", "tool.exe", "MZ", null);
		String t3 = upload("upload the same content", "alice", "again.txt", "hello", "text/plain").substring(6);
		upload("upload by a user without the permission", "dave", "x.txt", "x", null);

		String created = step("create with uploads", "carol", "tt_create(\"carol\", \"pub\", {\"tracker_id\" => \"1\", \"subject\" => \"with files\","
				+ " \"uploads\" => [{\"token\" => \"" + t1 + "\", \"filename\" => \"renamed.txt\", \"description\" => \" a file \"}]})",
				(db, a, i, u) -> "saved " + i.create(u, Map.of("project_id", "pub", "tracker_id", "1", "subject", "with files", "uploads",
						List.of(Map.of("token", t1, "filename", "renamed.txt", "description", " a file ")))).issueId());
		long issueId = Long.parseLong(created.substring(6));
		step("update with an upload", "carol", "tt_update(\"carol\", " + issueId + ", {\"notes\" => \"see the file\", \"subject\" => \"changed\","
				+ " \"uploads\" => [{\"token\" => \"" + t2 + "\"}]})",
				(db, a, i, u) -> "saved " + i.update(issueId, u, new java.util.LinkedHashMap<>(Map.of("notes", "see the file", "subject",
						"changed", "uploads", List.of(Map.of("token", t2))))).issueId());
		step("unknown token", "carol", "tt_update(\"carol\", " + issueId + ", {\"uploads\" => [{\"token\" => \"999.abc\"}]})",
				(db, a, i, u) -> "saved " + i.update(issueId, u, Map.of("uploads", List.of(Map.of("token", "999.abc")))).issueId());
		long attached = Long.parseLong(t2.substring(0, t2.indexOf('.')));
		step("delete without permission", "bob", "tt_delete(\"bob\", " + attached + ")", (db, a, i, u) -> {
			i.deleteAttachment(attached, u);
			return "deleted";
		});
		step("delete", "carol", "tt_delete(\"carol\", " + attached + ")", (db, a, i, u) -> {
			i.deleteAttachment(attached, u);
			return "deleted";
		});
		long lone = Long.parseLong(t3.substring(0, t3.indexOf('.')));
		step("delete another user's upload", "carol", "tt_delete(\"carol\", " + lone + ")", (db, a, i, u) -> {
			i.deleteAttachment(lone, u);
			return "deleted";
		});
		step("delete own upload", "alice", "tt_delete(\"alice\", " + lone + ")", (db, a, i, u) -> {
			i.deleteAttachment(lone, u);
			return "deleted";
		});
		assertEquals(List.of(), differences, differences.size() + " differences");
	}
}
