/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.project.ProjectCreateService;
import org.tamacat.tickets.project.ProjectLifecycleService;
import org.tamacat.tickets.project.ProjectRepository;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-302 against Redmine 7.0.3: creating projects (defaults, safe attributes, validations, the nested
 * set, the creator's membership, sequential identifiers), archive / unarchive, close / reopen, and
 * deleting a project with subprojects and all it holds ({@code DestroyProjectJob}): issues with
 * subtasks across projects, relations, journals, spent time, versions used by other projects,
 * categories, activities, queries, documents, news, boards, a repository, a wiki with redirects,
 * attachments, custom values, watchers, reactions and members.
 */
class ProjectLifecycleCompatTest {

	static final String SETUP = """
			User.current = User.find(1)
			admin = User.find(1)
			Setting.cross_project_subtasks = "system"
			Setting.cross_project_issue_relations = "1"
			manager, developer, reporter = Role.where(builtin: 0).order(:id).first(3)
			pub = Project.find_by_identifier("pub")
			all_modules = Redmine::AccessControl.available_project_modules.map(&:to_s)
			mk = lambda do |ident, parent = nil, inherit = false|
			  p = Project.new(name: ident, identifier: ident, is_public: true, enabled_module_names: all_modules, tracker_ids: Tracker.pluck(:id), inherit_members: inherit)
			  p.save!; p.set_parent!(parent) if parent; p.reload
			end
			doomed = mk.call("doomed")
			dsub = mk.call("doomed-sub", doomed, true)
			dsub2 = mk.call("doomed-sub2", dsub)
			leaf = mk.call("leaf")
			carol = User.find_by_login("carol"); g = Group.find_by(lastname: "G1")
			Member.create!(project: doomed, principal: carol, role_ids: [manager.id])
			Member.create!(project: doomed, principal: g, role_ids: [reporter.id])
			Member.create!(project: leaf, principal: carol, role_ids: [manager.id])
			pri = IssuePriority.default || IssuePriority.first
			tr = Tracker.order(:id).first
			mi = lambda { |proj, subj, extra = {}| Issue.create!({project: proj, tracker: tr, subject: subj, author: admin, priority: pri}.merge(extra)) }
			icf = IssueCustomField.create!(name: "DoomCF", field_format: "string", is_for_all: true, tracker_ids: Tracker.pluck(:id))
			pcf = ProjectCustomField.create!(name: "DoomPCF", field_format: "string")
			vcf = VersionCustomField.create!(name: "DoomVCF", field_format: "string")
			tcf = TimeEntryCustomField.create!(name: "DoomTCF", field_format: "string")
			doomed.reload; doomed.custom_field_values = {pcf.id.to_s => "pv"}; doomed.save!
			v_shared = Version.create!(project: doomed, name: "shared", sharing: "system", custom_field_values: {vcf.id.to_s => "vv"})
			v_local = Version.create!(project: doomed, name: "local")
			pub.update_column(:default_version_id, v_shared.id)
			cat = IssueCategory.create!(project: doomed, name: "cat")
			i1 = mi.call(doomed, "doomed parent", fixed_version: v_local, category: cat, custom_field_values: {icf.id.to_s => "iv"})
			i2 = mi.call(doomed, "doomed child", parent_issue_id: i1.id)
			pub_parent = mi.call(pub, "pub parent")
			i3 = mi.call(doomed, "doomed child of pub", parent_issue_id: pub_parent.id, start_date: Date.new(2026, 1, 5), due_date: Date.new(2026, 1, 9))
			mi.call(pub, "pub sibling", parent_issue_id: pub_parent.id, start_date: Date.new(2026, 2, 2), due_date: Date.new(2026, 2, 3))
			pub_child = mi.call(pub, "pub child of doomed", parent_issue_id: i1.id)
			pub_versioned = mi.call(pub, "pub uses the shared version", fixed_version: v_shared)
			mi.call(dsub2, "deep issue")
			IssueRelation.create!(issue_from: i2, issue_to: pub_versioned, relation_type: "relates")
			i1.reload; i1.init_journal(admin, "a note"); i1.subject = "doomed parent 2"; i1.save!
			pub_child.reload; pub_child.init_journal(admin, "on the pub child"); pub_child.save!
			Watcher.create!(watchable: i1, user: carol)
			act = TimeEntryActivity.where(project_id: nil).order(:position).first
			TimeEntry.create!(project: doomed, issue: i1, user: admin, author: admin, hours: 1, spent_on: Date.new(2026, 1, 5), activity: act, custom_field_values: {tcf.id.to_s => "tv"})
			TimeEntry.create!(project: doomed, user: admin, author: admin, hours: 2, spent_on: Date.new(2026, 1, 5), activity: act)
			TimeEntry.create!(project: pub, issue: pub_child, user: admin, author: admin, hours: 3, spent_on: Date.new(2026, 1, 5), activity: act)
			TimeEntryActivity.create!(name: act.name, parent: act, project: doomed, active: false)
			q = IssueQuery.new(project: doomed, name: "dq", user: admin, visibility: Query::VISIBILITY_ROLES, role_ids: [manager.id]); q.save!
			doomed.update_column(:default_issue_query_id, q.id)
			doc = Document.create!(project: doomed, title: "doc", category: DocumentCategory.first)
			n = News.create!(project: doomed, title: "n", description: "d", author: admin)
			c = Comment.create!(commented: n, content: "c", author: admin)
			Watcher.create!(watchable: n, user: carol)
			Reaction.create!(reactable: n, user: carol)
			Reaction.create!(reactable: c, user: carol)
			b = Board.create!(project: doomed, name: "b", description: "d")
			Board.create!(project: doomed, name: "b2", description: "d", parent: b)
			topic = Message.create!(board: b, subject: "t", content: "c", author: admin)
			reply = Message.create!(board: b, subject: "re", content: "r", author: admin, parent: topic)
			Watcher.create!(watchable: topic, user: carol)
			Watcher.create!(watchable: b, user: carol)
			Reaction.create!(reactable: reply, user: carol)
			w = doomed.wiki
			page = WikiPage.new(wiki: w, title: "Start"); page.content = WikiContent.new(text: "t", author: admin); page.save!
			page.content.text = "t2"; page.content.save!
			sub_page = WikiPage.new(wiki: w, title: "Old", parent: page); sub_page.content = WikiContent.new(text: "s", author: admin); sub_page.save!
			sub_page.title = "Renamed"; sub_page.save!
			Watcher.create!(watchable: page, user: carol)
			Watcher.create!(watchable: w, user: carol)
			moved = WikiPage.new(wiki: pub.wiki, title: "Moved"); moved.content = WikiContent.new(text: "m", author: admin); moved.save!
			moved.wiki_id = w.id; moved.save!
			k = 0
			[doomed, v_shared, i1, i2, pub_child, doc, n, topic, page].each do |cont|
			  k += 1
			  a = Attachment.new(container: cont, author: admin, filename: "f#{k}.txt", disk_filename: "d#{k}.txt", filesize: k, content_type: "text/plain", digest: k.to_s * 64)
			  a.save!(validate: false)
			end
			repo = Repository::Subversion.new(project: doomed, url: "file:///tmp/svn", identifier: "svn", is_default: true); repo.save!(validate: false)
			cs = Changeset.create!(repository: repo, revision: "1", committed_on: Time.now, comments: "c")
			cs.issues << Issue.find(pub_versioned.id)
			Change.create!(changeset: cs, action: "A", path: "/a")
			Issue.update_all(lock_version: 0) # saves without changes in the same second or not: not deterministic
			puts "OUT:ok"
			""";

	static final String HELPERS = """
			def tt_user(login) = (User.current = login ? User.find_by_login(login) : User.anonymous)
			def tt_errors(o) = "errors " + o.errors.attribute_names.map(&:to_s).uniq.sort.join(",")
			def tt_create(login, params)
			  u = tt_user(login)
			  return "forbidden" unless u.allowed_to?({controller: "projects", action: "create"}, nil, global: true)
			  p = Project.new; p.safe_attributes = params
			  return tt_errors(p) unless p.save
			  p.add_default_member(u) unless u.admin?
			  "created #{p.identifier}"
			rescue ActiveRecord::RecordNotFound
			  "notfound"
			end
			def tt_destroy(login, ident)
			  u = tt_user(login); p = Project.find_by_identifier(ident)
			  return "forbidden" unless p.deletable?(u)
			  # the parent journals (after_commit) in another second than the deletion, as tamacat-tickets with its clock
			  Issue.prepend(Module.new { def create_parent_issue_journal = (sleep 1.1; super) })
			  Project.mark_for_deletion(p)
			  DestroyProjectJob.perform_now(p.id, u.id, nil)
			  "scheduled"
			end
			""";

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private interface Op {
		String run(RedmineDatabase db, UserAccount user);
	}

	private void step(String name, String login, String ruby, Op ours) {
		Compat.Run byRedmine = compat.redmineWithOutput(pair, HELPERS + "puts \"OUT:\" + (" + ruby + ").to_s\n");
		String redmineOut = byRedmine.out().isEmpty() ? "(nothing)" : byRedmine.out().get(byRedmine.out().size() - 1);
		String[] result = new String[1];
		List<String> byTickets = compat.tickets(pair, db -> {
			UserAccount u = login == null ? null : new UserRepository(db.database()).findByLogin(login).orElseThrow();
			try {
				result[0] = ours.run(db, u);
			} catch (ValidationException e) {
				result[0] = "errors " + String.join(",", new TreeSet<>(e.fieldErrors().keySet().stream()
						.map(k -> k.startsWith("custom_field_values.") ? db.database().queryOne(PreparedSql.of(
								"select name from custom_fields where id = ?", Long.parseLong(k.substring(20))), r -> r.getString(1)).orElse(k)
								: k).toList()));
			} catch (ForbiddenException e) {
				result[0] = "forbidden";
			} catch (NotFoundException e) {
				result[0] = "notfound";
			} catch (ConflictException e) {
				result[0] = "failed";
			}
		});
		if (!redmineOut.equals(result[0])) {
			differences.add(name + " result\n    redmine: " + redmineOut + "\n    tickets: " + result[0]);
		}
		if (!byRedmine.diff().equals(byTickets)) {
			differences.add(name + " changes\n    redmine: " + String.join("\n             ", byRedmine.diff())
					+ "\n    tickets: " + String.join("\n             ", byTickets));
		}
	}

	private static ProjectLifecycleService lifecycle(RedmineDatabase db) {
		return new ProjectLifecycleService(db.database(), new SettingsRepository(db.database()), new TickingClock(), null);
	}

	/** Two seconds later at each reading (the deletion, then its parent journals). */
	static final class TickingClock extends Clock {
		private Instant next = Instant.now();

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public synchronized Instant instant() {
			Instant now = next;
			next = next.plusSeconds(2);
			return now;
		}
	}

	private static long projectId(RedmineDatabase db, String identifier) {
		return db.database().queryOne(PreparedSql.of("select id from projects where identifier = ?", identifier), r -> r.getLong(1))
				.orElseThrow(() -> new NotFoundException(identifier));
	}

	private void create(String name, String login, Map<String, Object> params) {
		step(name, login, "tt_create(" + rb(login) + ", " + IssueEditCompatTest.ruby(params) + ")", (db, u) -> {
			ProjectCreateService s = new ProjectCreateService(db.database(), new SettingsRepository(db.database()), Clock.systemUTC());
			long id = s.create(u, new LinkedHashMap<>(params));
			return "created " + new ProjectRepository(db.database()).findById(id).orElseThrow().identifier();
		});
	}

	private void archive(String name, String project) {
		step(name, "admin", "Project.find_by_identifier(" + rb(project) + ").archive ? \"ok\" : \"failed\"", (db, u) -> {
			lifecycle(db).archive(projectId(db, project), u);
			return "ok";
		});
	}

	private void unarchive(String name, String project) {
		step(name, "admin", "(p = Project.find_by_identifier(" + rb(project) + "); p.unarchive unless p.active?; \"ok\")", (db, u) -> {
			lifecycle(db).unarchive(projectId(db, project), u);
			return "ok";
		});
	}

	private void close(String name, String login, String project, boolean close) {
		String m = close ? "close" : "reopen";
		step(name, login, "(p = Project.find_by_identifier(" + rb(project) + "); tt_user(" + rb(login) + ").allowed_to?(:close_project, p) ? (p."
				+ m + "; \"ok\") : \"forbidden\")", (db, u) -> {
					if (close) {
						lifecycle(db).close(projectId(db, project), u);
					} else {
						lifecycle(db).reopen(projectId(db, project), u);
					}
					return "ok";
				});
	}

	private void destroy(String name, String login, String project) {
		step(name, login, "tt_destroy(" + rb(login) + ", " + rb(project) + ")", (db, u) -> {
			ProjectLifecycleService s = lifecycle(db);
			long id = projectId(db, project);
			s.schedule(id, u, null, true);
			s.perform(id, u);
			return "scheduled";
		});
	}

	private static String rb(Object v) {
		return v == null ? "nil" : IssueEditCompatTest.ruby(v);
	}

	private static Map<String, Object> attrs(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	private String query(String sql, Object... args) {
		String[] out = new String[1];
		compat.tickets(pair, db -> out[0] = db.database().queryList(PreparedSql.of(sql, args), r -> r.getString(1)).stream().findFirst()
				.orElse("0"));
		return out[0];
	}

	@Test
	void sameProjectLifecycleAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("lifecycle");
		String out = null;
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
			compat.runner.run(db, "Setting.notified_events = []\nputs 'OUT:ok'");
			out = compat.runner.run(db, SETUP).get(0);
		}
		assertTrue(out.startsWith("ok"), out);
		String pub = query("select id from projects where identifier = 'pub'");
		String priv = query("select id from projects where identifier = 'priv'");
		String archived = query("select id from projects where identifier = 'archived'");
		String firstTracker = query("select min(id) from trackers");
		String opt = query("select id from custom_fields where name = 'DoomCF'");
		String pcf = query("select id from custom_fields where name = 'DoomPCF'");

		// create
		create("defaults", "admin", attrs("name", "Newp", "identifier", "newp"));
		create("everything", "admin", attrs("name", "Full", "identifier", "full", "description", "d", "homepage", "http://h", "is_public", "0",
				"parent_id", pub, "inherit_members", "1", "enabled_module_names", List.of("wiki", "issue_tracking", ""), "tracker_ids",
				List.of(firstTracker, ""), "issue_custom_field_ids", List.of(opt, ""), "custom_field_values", attrs(pcf, "x")));
		create("before its siblings by name", "admin", attrs("name", "Aaa", "identifier", "aaa", "parent_id", pub));
		create("blank", "admin", attrs("name", "", "identifier", ""));
		create("reserved identifier", "admin", attrs("name", "x", "identifier", "new"));
		create("digits only", "admin", attrs("name", "x", "identifier", "123"));
		create("upper case, too long homepage", "admin", attrs("name", "x", "identifier", "Abc", "homepage", "h".repeat(256)));
		create("identifier taken", "admin", attrs("name", "x", "identifier", "pub"));
		create("archived parent", "admin", attrs("name", "x", "identifier", "x1", "parent_id", archived));
		create("no such tracker", "admin", attrs("name", "x", "identifier", "x2", "tracker_ids", List.of("99999")));
		create("no modules", "admin", attrs("name", "x", "identifier", "x3", "enabled_module_names", ""));
		create("subproject by a manager (default member)", "carol", attrs("name", "Csub", "identifier", "csub", "parent_id", pub, "is_public", "0"));
		create("parent not allowed", "carol", attrs("name", "x", "identifier", "x4", "parent_id", priv));
		create("root project by a manager", "carol", attrs("name", "Croot", "identifier", "croot"));
		create("without permission", "dave", attrs("name", "x", "identifier", "x5"));
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			compat.runner.run(db, "Setting.sequential_project_identifiers = '1'\nSetting.default_projects_public = '0'\n"
					+ "Setting.default_projects_tracker_ids = [" + firstTracker + "]\nSetting.default_projects_modules = ['wiki']\nputs 'OUT:ok'");
		}
		create("sequential identifier and the default settings", "admin", attrs("name", "Seq"));

		// archive, close
		archive("a version used outside", "doomed");
		archive("subprojects", "doomed-sub");
		unarchive("with its archived ancestors", "doomed-sub2");
		close("close with subprojects", "carol", "doomed", true);
		close("without close_project", "dave", "doomed", false);
		close("reopen", "carol", "doomed", false);
		archive("archive a subproject", "doomed-sub");
		close("close the parent", "carol", "doomed", true);
		unarchive("under a closed project", "doomed-sub");
		close("reopen all", "carol", "doomed", false);
		unarchive("the last one", "doomed-sub2");

		// delete
		destroy("with subprojects, by a manager", "carol", "doomed");
		destroy("everything", "admin", "doomed");
		destroy("a leaf by a manager", "carol", "leaf");

		assertEquals(List.of(), differences, differences.size() + " differences");
	}
}
