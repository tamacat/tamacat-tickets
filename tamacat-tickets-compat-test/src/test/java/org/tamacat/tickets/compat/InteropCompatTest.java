/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.issue.IssueDetailService;
import org.tamacat.tickets.issue.edit.IssueEditService;
import org.tamacat.tickets.issue.edit.JournalService;
import org.tamacat.tickets.issue.edit.WatcherService;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.storage.LocalAttachmentStorage;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-113 interoperability with Redmine 7.0.3 on ONE shared database (the other compat tests
 * compare the changes on two copies). Issues created, updated, noted, edited and given files,
 * watchers, subtasks and relations by tamacat-tickets are read by Redmine (REST API, the issue
 * page, the file download) and Redmine goes on updating them; issues Redmine made are read and
 * updated by tamacat-tickets. Both sides must show the same issue at every step, and the
 * optimistic lock (lock_version) must hold across them.
 * <p>
 * The files: Redmine keeps them in the container ({@code /tmp/ttkt-interop}), tamacat-tickets in
 * a local directory; each call to Redmine copies the files across both ways, as a shared
 * volume would.
 */
class InteropCompatTest {

	static final String HELPERS = """
			require "base64"
			Attachment.storage_path = "/tmp/ttkt-interop"
			Setting.notified_events = []
			def tt_session
			  s = ActionDispatch::Integration::Session.new(Rails.application); s.host! "localhost"; s
			end
			def tt_api(path)
			  s = tt_session
			  s.get path, headers: {"X-Redmine-API-Key" => User.find(1).api_key}
			  raise "#{path}: #{s.response.status}" unless s.response.status == 200
			  JSON.parse(s.response.body)
			end
			def tt_page(path)
			  s = tt_session; s.get path; [s.response.status, s.response.body]
			end
			def tt_text(s) = s.to_s.gsub(/\\r?\\n/, "~")
			# the issue as Redmine's REST API gives it, one line per item
			def tt_summary(id)
			  i = tt_api("/issues/#{id}.json?include=children,attachments,relations,journals,watchers")["issue"]
			  issue = Issue.find(id)
			  n = ->(x) { x ? x["name"] : "-" }
			  out = ["subject=#{i["subject"]}",
			    "tracker=#{n[i["tracker"]]} status=#{n[i["status"]]} priority=#{n[i["priority"]]} author=#{n[i["author"]]} assigned=#{n[i["assigned_to"]]}",
			    "start=#{i["start_date"] || "-"} due=#{i["due_date"] || "-"} done=#{i["done_ratio"]} private=#{i["is_private"]} parent=#{i.dig("parent", "id") || "-"}",
			    "description=#{tt_text(i["description"])}"]
			  sorted = []
			  (i["custom_fields"] || []).each { |c| v = Array(c["value"]).reject(&:blank?); sorted << "cf #{c["name"]}=#{v.sort.join(",")}" unless v.empty? }
			  (i["attachments"] || []).each { |a| out << "attachment #{a["filename"]} #{a["filesize"]} #{a["author"]["name"]} #{tt_text(a["description"])}" }
			  flat = ->(cs) { cs.flat_map { |c| [c["id"]] + flat[c["children"] || []] } }
			  flat[i["children"] || []].each { |c| sorted << "child #{c}" }
			  (i["relations"] || []).each { |r| rel = IssueRelation.find(r["id"]); sorted << "relation #{rel.relation_type_for(issue)} #{rel.other_issue(issue).id}" }
			  (i["watchers"] || []).each { |w| sorted << "watcher #{w["name"]}" }
			  (i["journals"] || []).each do |j|
			    out << "journal #{j["user"]["name"]} private=#{j["private_notes"]} notes=#{tt_text(j["notes"])} " + j["details"].map { |d| "#{d["property"]}/#{d["name"]}" }.join(",")
			  end
			  out + sorted.sort
			end
			def tt_print(id) = tt_summary(id).each { |l| puts "OUT:#{l}" }
			def tt_carol = (User.current = User.find_by_login("carol"))
			def tt_upload(filename, content)
			  a = Attachment.new(file: content); a.author = User.current; a.filename = filename; a.content_type = "text/plain"; a.save!; a.token
			end
			""";

	private static final String FILE = "FILE ";

	private Compat compat;
	private String database;
	private Path files;
	private boolean firstCall = true;

	/**
	 * Runs Ruby with Redmine on the shared database: our files go to Redmine first, Redmine's
	 * files come back afterwards. Returns the printed lines.
	 */
	private List<String> redmine(String ruby) {
		StringBuilder b = new StringBuilder(HELPERS);
		if (firstCall) {
			b.append("FileUtils.rm_rf(Attachment.storage_path)\n");
			firstCall = false;
		}
		try (Stream<Path> s = Files.walk(files)) {
			for (Path f : s.filter(Files::isRegularFile).toList()) {
				String rel = files.relativize(f).toString().replace('\\', '/');
				b.append("f = File.join(Attachment.storage_path, \"").append(rel).append("\"); unless File.exist?(f) then FileUtils.mkdir_p(File.dirname(f));")
						.append(" File.binwrite(f, Base64.strict_decode64(\"").append(Base64.getEncoder().encodeToString(Files.readAllBytes(f)))
						.append("\")) end\n");
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		b.append(ruby).append("\n");
		b.append("""
				Dir.glob(File.join(Attachment.storage_path, "**", "*")).select { |f| File.file?(f) }.each do |f|
				  puts "OUT:FILE " + f.delete_prefix(Attachment.storage_path + "/") + " " + Base64.strict_encode64(File.binread(f))
				end
				""");
		List<String> out = new ArrayList<>();
		for (String line : compat.runner.run(database, b.toString())) {
			if (line.startsWith(FILE)) {
				String[] p = line.substring(FILE.length()).split(" ", 2);
				Path f = files.resolve(p[0]);
				try {
					if (!Files.exists(f)) {
						Files.createDirectories(f.getParent());
						Files.write(f, Base64.getDecoder().decode(p[1]));
					}
				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			} else {
				out.add(line);
			}
		}
		return out;
	}

	/** The services of tamacat-tickets on the shared database. */
	private record Ours(RedmineDatabase db, IssueEditService issues, AttachmentService attachments, JournalService journals,
			WatcherService watchers, IssueDetailService detail, UserRepository users) {

		UserAccount user(String login) {
			return users.findByLogin(login).orElseThrow();
		}

		/** The issue as tamacat-tickets shows it to the administrator, in the lines of tt_summary. */
		List<String> summary(long id) {
			UserAccount admin = users.findById(1).orElseThrow();
			IssueDetailService.IssueDetail d = detail.detail(id, AccessControl.forUser(db.database(), admin), admin);
			var i = d.issue();
			List<String> out = new ArrayList<>(List.of("subject=" + i.subject(),
					"tracker=" + i.trackerName() + " status=" + i.statusName() + " priority=" + i.priorityName() + " author="
							+ dash(i.authorName()) + " assigned=" + dash(i.assignedToName()),
					"start=" + dash(i.startDate()) + " due=" + dash(i.dueDate()) + " done=" + i.doneRatio() + " private=" + i.isPrivate()
							+ " parent=" + dash(i.parentId()),
					"description=" + text(d.description())));
			List<String> sorted = new ArrayList<>();
			d.customFields().forEach(c -> {
				List<String> v = c.values().stream().map(x -> x.text()).filter(x -> x != null && !x.isBlank()).sorted().toList();
				if (!v.isEmpty()) {
					sorted.add("cf " + c.name() + "=" + String.join(",", v));
				}
			});
			d.attachments().forEach(a -> out.add("attachment " + a.filename() + " " + a.filesize() + " " + a.authorName() + " "
					+ text(a.description())));
			d.children().forEach(c -> sorted.add("child " + c.issue().id()));
			d.relations().forEach(r -> sorted.add("relation " + r.type() + " " + r.other().id()));
			d.watchers().forEach(w -> sorted.add("watcher " + w.name()));
			d.journals().stream().sorted((a, b) -> Long.compare(a.id(), b.id())).forEach(j -> out.add("journal " + j.userName()
					+ " private=" + j.privateNotes() + " notes=" + text(j.notes()) + " "
					+ String.join(",", j.details().stream().map(x -> x.property() + "/" + x.propKey()).toList())));
			out.addAll(sorted.stream().sorted().toList());
			return out;
		}

		int lockVersion(long id) {
			UserAccount admin = users.findById(1).orElseThrow();
			return detail.detail(id, AccessControl.forUser(db.database(), admin), admin).lockVersion();
		}

		/** The file as tamacat-tickets downloads it, as SHA-256. */
		String download(long attachmentId, String login) {
			try (InputStream in = attachments.download(attachmentId, user(login)).content()) {
				return sha256(in.readAllBytes());
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}

		long attachmentId(long issueId, String filename) {
			return db.database().queryOne(PreparedSql.of("select id from attachments where container_type = 'Issue' and container_id = ?"
					+ " and filename = ?", issueId, filename), r -> r.getLong(1)).orElseThrow();
		}
	}

	private static String dash(Object v) {
		return v == null ? "-" : String.valueOf(v);
	}

	private static String text(String s) {
		return s == null ? "" : s.replaceAll("\r?\n", "~");
	}

	static String sha256(byte[] b) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private <T> T tickets(Function<Ours, T> operation) {
		try (RedmineDatabase db = RedmineDatabase.open(compat.config(database, true))) {
			SettingsRepository settings = new SettingsRepository(db.database());
			AttachmentService attachments = new AttachmentService(db.database(), settings, new LocalAttachmentStorage(files),
					Clock.systemUTC());
			return operation.apply(new Ours(db, new IssueEditService(db.database(), settings, Clock.systemUTC(), attachments), attachments,
					new JournalService(db.database(), Clock.systemUTC()), new WatcherService(db.database()),
					new IssueDetailService(db.database(), settings), new UserRepository(db.database())));
		}
	}

	private final List<String> differences = new ArrayList<>();

	/** Redmine and tamacat-tickets show the same issue. */
	private void sameView(String step, long id) {
		List<String> byRedmine = redmine("tt_print(" + id + ")");
		List<String> byTickets = tickets(o -> o.summary(id));
		if (System.getenv("TTKT_COMPAT_DEBUG") != null) {
			System.out.println("---- " + step + " #" + id);
			byRedmine.forEach(l -> System.out.println("  " + l));
		}
		if (!byRedmine.equals(byTickets)) {
			differences.add(step + " #" + id + "\n    redmine: " + String.join("\n             ", byRedmine) + "\n    tickets: "
					+ String.join("\n             ", byTickets));
		}
	}

	private static Map<String, Object> attrs(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	@Test
	void sharedDatabase() throws IOException {
		compat = Compat.require();
		database = compat.shared("interop");
		files = Files.createTempDirectory("ttkt-interop");
		assertTrue(compat.runner.run(database, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
		long cf = tickets(o -> o.db().database().queryOne(PreparedSql.of("select id from custom_fields where name = ?", "顧客"),
				r -> r.getLong(1)).orElseThrow());

		// ---- tamacat-tickets writes, Redmine reads and goes on ---------------------------------------
		String memo = "一行目\n二行目\n";
		long a = tickets(o -> {
			UserAccount carol = o.user("carol");
			String token = o.attachments().upload(carol, "設計メモ.txt", "text/plain",
					new ByteArrayInputStream(memo.getBytes(StandardCharsets.UTF_8))).token();
			return o.issues().create(carol, attrs("project_id", "pub", "tracker_id", "1", "subject", "tamacat-tickets で作成",
					"description", "**太字** と `code`\n\n- 項目", "start_date", "2026-12-01", "due_date", "2026-12-10", "done_ratio", "10",
					"custom_field_values", Map.of(String.valueOf(cf), "A社"),
					"uploads", List.of(Map.of("token", token, "description", "メモ")))).issueId();
		});
		sameView("created by tamacat-tickets", a);
		long child = tickets(o -> o.issues().create(o.user("carol"), attrs("project_id", "pub", "tracker_id", "1", "subject",
				"子チケット (tamacat-tickets)", "parent_issue_id", String.valueOf(a))).issueId());
		long other = tickets(o -> o.issues().create(o.user("carol"), attrs("project_id", "pub", "tracker_id", "2", "subject",
				"関連先")).issueId());
		tickets(o -> {
			UserAccount carol = o.user("carol");
			o.issues().update(a, carol, attrs("notes", "tamacat-tickets から注記", "status_id", "2", "priority_id", "3",
					"lock_version", String.valueOf(o.lockVersion(a))));
			o.issues().update(a, carol, attrs("notes", "非公開の注記", "private_notes", "1"));
			String token = o.attachments().upload(carol, "second.txt", null, new ByteArrayInputStream("2nd".getBytes(StandardCharsets.UTF_8)))
					.token();
			o.issues().update(a, carol, attrs("uploads", List.of(Map.of("token", token))));
			o.watchers().add(a, carol, List.of(o.user("bob").id()));
			o.issues().addRelations(a, carol, "relates", String.valueOf(other), null);
			long first = o.db().database().queryOne(PreparedSql.of("select min(id) from journals where journalized_id = ? and notes <> ''", a),
					r -> r.getLong(1)).orElseThrow();
			o.journals().update(first, carol, "tamacat-tickets から注記 (編集済み)", null);
			return null;
		});
		sameView("updated by tamacat-tickets", a);
		sameView("child by tamacat-tickets", child);
		sameView("related by tamacat-tickets", other);

		long memoId = tickets(o -> o.attachmentId(a, "設計メモ.txt"));
		List<String> page = redmine("""
				st, body = tt_page("/issues/%d")
				puts "OUT:#{st} " + ["tamacat-tickets で作成", "tamacat-tickets から注記 (編集済み)", "設計メモ.txt", "second.txt", "子チケット (tamacat-tickets)",
				  "<strong>太字</strong>", "非公開の注記"].map { |t| body.include?(t) ? "1" : "0" }.join
				st, body = tt_page("/attachments/download/%d")
				puts "OUT:#{st} #{Digest::SHA256.hexdigest(body)}"
				puts "OUT:#{Issue.find(%d).lft},#{Issue.find(%d).rgt}"
				Issue.rebuild_single_tree!(Issue.find(%d).root_id)
				puts "OUT:#{Issue.find(%d).lft},#{Issue.find(%d).rgt}"
				""".formatted(a, memoId, a, a, a, a, a));
		// anonymous sees the issue, the edited note, both files, the subtask and the formatted text, not the private note
		assertEquals("200 1111110", page.get(0), "the issue page in Redmine");
		assertEquals("200 " + sha256(memo.getBytes(StandardCharsets.UTF_8)), page.get(1), "the file downloaded from Redmine");
		assertEquals(page.get(2), page.get(3), "the nested set as Redmine rebuilds it");

		// Redmine goes on with the issue tamacat-tickets made; a stale lock_version is refused on both sides
		int before = tickets(o -> o.lockVersion(a));
		assertEquals(List.of("saved"), redmine("""
				tt_carol; i = Issue.find(%d); i.init_journal(User.current, "Redmine から注記"); i.status_id = 3; i.done_ratio = 50
				i.save_attachments([{"token" => tt_upload("redmine.txt", "from redmine")}]); i.save!; puts "OUT:saved"
				""".formatted(a)));
		sameView("updated by Redmine", a);
		assertThrows(ConflictException.class, () -> tickets(o -> o.issues().update(a, o.user("carol"),
				attrs("notes", "stale", "lock_version", String.valueOf(before)))));
		assertEquals(List.of("stale"), redmine("""
				tt_carol; i = Issue.find(%d); i.init_journal(User.current, "stale"); i.lock_version = %d
				begin; i.save!; puts "OUT:saved"; rescue ActiveRecord::StaleObjectError; puts "OUT:stale"; end
				""".formatted(a, before)));
		long fromRedmine = tickets(o -> o.attachmentId(a, "redmine.txt"));
		assertEquals(sha256("from redmine".getBytes(StandardCharsets.UTF_8)), tickets(o -> o.download(fromRedmine, "carol")),
				"Redmine's file downloaded from tamacat-tickets");

		// ---- Redmine writes, tamacat-tickets reads and goes on ---------------------------------------
		List<String> made = redmine("""
				tt_carol
				i = Issue.new(project: Project.find_by_identifier("pub"), tracker: Tracker.first, author: User.current, subject: "Redmine で作成",
				  description: "* 項目\\n* 項目2", priority: IssuePriority.default || IssuePriority.first, start_date: Date.new(2026, 12, 3), done_ratio: 20)
				i.custom_field_values = {%d => "B社"}
				i.save_attachments([{"token" => tt_upload("redmine-file.txt", "redmine content"), "description" => "説明"}]); i.save!
				c = Issue.new(project: i.project, tracker: Tracker.first, author: User.current, subject: "子 (Redmine)", parent_issue_id: i.id,
				  priority: IssuePriority.first); c.save!
				i.reload; i.init_journal(User.current, "Redmine の注記"); i.status_id = 2; i.assigned_to = User.current; i.save!
				Watcher.create!(watchable: i, user: User.find_by_login("bob"))
				r = IssueRelation.new(issue_from: i, issue_to: Issue.find(%d), relation_type: "blocks"); r.init_journals(User.current); r.save!
				puts "OUT:#{i.id} #{c.id}"
				""".formatted(cf, a));
		long b = Long.parseLong(made.get(0).split(" ")[0]);
		long bChild = Long.parseLong(made.get(0).split(" ")[1]);
		sameView("created by Redmine", b);
		sameView("child by Redmine", bChild);
		sameView("related by Redmine", a);
		long rf = tickets(o -> o.attachmentId(b, "redmine-file.txt"));
		assertEquals(sha256("redmine content".getBytes(StandardCharsets.UTF_8)), tickets(o -> o.download(rf, "carol")));

		tickets(o -> {
			UserAccount carol = o.user("carol");
			o.issues().update(b, carol, attrs("notes", "tamacat-tickets で更新", "status_id", "3", "done_ratio", "80",
					"lock_version", String.valueOf(o.lockVersion(b))));
			o.issues().update(bChild, carol, attrs("subject", "子 (tamacat-tickets で改名)", "due_date", "2026-12-24"));
			o.watchers().watch(b, carol);
			return null;
		});
		sameView("Redmine's issue updated by tamacat-tickets", b);
		sameView("Redmine's child updated by tamacat-tickets", bChild);
		assertEquals(List.of("saved"), redmine("""
				tt_carol; i = Issue.find(%d); i.init_journal(User.current, "Redmine で再度"); i.status_id = 4; i.save!; puts "OUT:saved"
				""".formatted(b)));
		sameView("closed by Redmine", b);
		assertEquals(List.of(), differences, differences.size() + " differences");
	}
}
