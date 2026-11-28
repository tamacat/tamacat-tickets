/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.issue.CustomFieldValues.Value;
import org.tamacat.tickets.issue.IssueDetailService;
import org.tamacat.tickets.issue.IssueDetailService.Detail;
import org.tamacat.tickets.issue.IssueDetailService.IssueDetail;
import org.tamacat.tickets.issue.IssueDetailService.JournalView;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/**
 * T-105 the issue page against Redmine 7.0.3: for each user and issue, the custom field values,
 * the history (each change worded as Redmine's {@code show_detail} does in English), subtasks,
 * related issues, watchers, attachments, the total estimated time and the shown fields.
 */
class IssueDetailCompatTest {

	static final String DETAIL = """
			User.current = admin = User.find(1)
			Setting.notified_events = []
			Setting.cross_project_subtasks = "system"
			Setting.cross_project_issue_relations = "1"
			Setting.date_format = "%Y-%m-%d"
			developer = Role.where(builtin: 0).order(:id).to_a[1]
			alice, bob, carol, dave = %w[alice bob carol dave].map { |l| User.find_by_login(l) }
			g = Group.find_by(lastname: "G1")
			pub, priv, child = %w[pub priv child].map { |x| Project.find_by_identifier(x) }
			bug, feature = Tracker.order(:id).first(2)
			trk = Tracker.pluck(:id)
			ver = Version.where(project_id: pub.id).first
			mkcf = lambda do |name, fmt, opts = {}|
			  cf = IssueCustomField.new({name: name, field_format: fmt, is_for_all: true, tracker_ids: trk, visible: true}.merge(opts))
			  cf.save!
			  cf
			end
			cs = mkcf.call("cs", "string")
			ci = mkcf.call("ci", "int")
			cfl = mkcf.call("cfl", "float")
			cd = mkcf.call("cd", "date")
			cb = mkcf.call("cb", "bool")
			cl = mkcf.call("cl", "list", possible_values: %w[x y z], multiple: true)
			cu = mkcf.call("cu", "user", multiple: true)
			cv = mkcf.call("cv", "version")
			ce = mkcf.call("ce", "enumeration", multiple: true)
			%w[e3 e1 e2].each_with_index { |n, k| CustomFieldEnumeration.create!(custom_field: ce, name: n, position: 3 - k, active: true) }
			ct = mkcf.call("ct", "text", full_width_layout: "1")
			clk = mkcf.call("clk", "link")
			chid = mkcf.call("chid", "string", visible: false, role_ids: [developer.id])
			cpub = mkcf.call("cpub", "string", is_for_all: false, project_ids: [pub.id])
			cfeat = mkcf.call("cfeat", "string", tracker_ids: [feature.id])
			cgone = mkcf.call("cgone", "string")
			mk = lambda do |p, t, subj, attrs = {}|
			  i = Issue.new({project: p, tracker: t, subject: subj, author: admin, priority: IssuePriority.default || IssuePriority.first}.merge(attrs))
			  i.save!(validate: false)
			  i
			end
			top = mk.call(pub, bug, "top", description: "line1\\nline2", estimated_hours: 2.5)
			c1 = mk.call(pub, bug, "c1", parent_issue_id: top.id, estimated_hours: 1, due_date: Date.new(2026, 1, 1))
			gc = mk.call(pub, feature, "gc", parent_issue_id: c1.id, estimated_hours: 0.25)
			c2 = mk.call(priv, bug, "c2 in priv", parent_issue_id: top.id, estimated_hours: 4)
			c3 = mk.call(pub, bug, "c3 private", parent_issue_id: top.id, is_private: true)
			c4 = mk.call(child, feature, "c4 in child", parent_issue_id: top.id)
			other = mk.call(pub, feature, "other")
			other2 = mk.call(pub, bug, "other2")
			hidden = mk.call(priv, bug, "hidden")
			top = Issue.find(top.id)
			top.custom_field_values = {cs.id => "hello", ci.id => "12", cfl.id => "3.14159", cd.id => "2026-01-02", cb.id => "1",
			  cl.id => %w[z x], cu.id => [carol.id.to_s, alice.id.to_s], cv.id => ver.id.to_s,
			  ce.id => CustomFieldEnumeration.where(custom_field_id: ce.id).pluck(:id).map(&:to_s), ct.id => "long\\ntext",
			  clk.id => "http://example.com", chid.id => "secret", cpub.id => "pubonly", cfeat.id => "featonly", cgone.id => "gone"}
			top.save!(validate: false)
			top = Issue.find(top.id)
			top.init_journal(carol, "first note")
			top.status = IssueStatus.order(:id).to_a[1]
			top.assigned_to = carol
			top.priority = IssuePriority.order(:id).last
			top.due_date = Date.new(2026, 12, 24)
			top.estimated_hours = 3
			top.save!(validate: false)
			top = Issue.find(top.id)
			top.init_journal(admin, "")
			top.custom_field_values = {cs.id => "world", cl.id => ["y"], cb.id => "0", ct.id => "changed", chid.id => "secret2",
			  cgone.id => "gone2", cu.id => [carol.id.to_s], ci.id => "", cd.id => "2026-02-03"}
			top.description = "new desc"
			top.category = IssueCategory.where(project_id: pub.id).first
			top.fixed_version = nil
			top.is_private = true
			top.save!(validate: false)
			top = Issue.find(top.id)
			top.init_journal(admin, "")
			top.is_private = false
			top.save!(validate: false)
			Journal.create!(journalized: top, user: alice, notes: "alice private", private_notes: true)
			Journal.create!(journalized: top, user: admin, notes: "admin private", private_notes: true)
			top = Issue.find(top.id)
			top.init_journal(admin)
			top.custom_field_values = {chid.id => "secret3"}
			top.save!(validate: false)
			top = Issue.find(top.id)
			top.init_journal(admin, "files")
			a1 = Attachment.new(file: "hello", filename: "a1.txt", author: admin, content_type: "text/plain")
			a2 = Attachment.new(file: "bye", filename: "a2 b.txt", author: admin, content_type: "text/plain")
			top.attachments << a1
			top.attachments << a2
			top.save!(validate: false)
			top = Issue.find(top.id)
			top.init_journal(admin)
			top.attachments.delete(top.attachments.detect { |a| a.filename == "a2 b.txt" })
			top.save!(validate: false)
			rel = lambda do |from, to, type, delay = nil|
			  r = IssueRelation.new(issue_from: from, issue_to: to, relation_type: type, delay: delay)
			  r.init_journals(admin)
			  r.save!(validate: false)
			  r
			end
			rel.call(Issue.find(top.id), other, "relates")
			rel.call(Issue.find(top.id), hidden, "blocks")
			rel.call(Issue.find(other.id), Issue.find(top.id), "blocks")
			rel.call(Issue.find(top.id), other2, "precedes", 3)
			rel.call(Issue.find(top.id), c4.reload, "duplicates")
			r6 = rel.call(Issue.find(top.id), c3.reload, "copied_to")
			r6.init_journals(admin)
			r6.destroy
			[carol, alice, dave].each { |w| Watcher.create(watchable: top, user: w) }
			Watcher.new(watchable: top, user: g).save(validate: false)
			cgone.destroy
			CustomValue.where(customized_type: "Issue", customized_id: top.id, custom_field_id: cfl.id).update_all(value: "2.005")
			Tracker.where(id: feature.id).update_all(fields_bits: 2 + 64)
			pr = bob.pref; pr.comments_sorting = "desc"; pr.save!
			c1.reload
			c1.init_journal(admin, "")
			c1.due_date = nil
			c1.assigned_to = g
			c1.save!(validate: false)
			mv = mk.call(priv, bug, "moved")
			mv.reload
			mv.init_journal(admin, "moving")
			mv.project = pub
			mv.save!(validate: false)
			puts "OUT:ok #{top.id}"
			""";

	static String questions(String login) {
		return """
				u = User.find_by_login("%s")
				User.current = u
				::I18n.locale = :en
				h = ApplicationController.helpers
				h.extend(IssuesHelper, CustomFieldsHelper)
				Issue.order(:id).each do |i|
				  unless i.visible?(u)
				    puts "OUT:#{i.id}.V 0"
				    next
				  end
				  puts "OUT:#{i.id}.V 1"
				  puts "OUT:#{i.id}.F " + i.visible_custom_field_values(u).map { |v| "#{v.custom_field_id}=#{h.format_object(v, html: false)}" }.join("|")
				  i.visible_journals_with_index(u).each do |j|
				    puts "OUT:#{i.id}.J#{j.id} #{j.indice}:#{j.notes.to_s.gsub(/\\s+/, ' ')}:" + j.visible_details(u).map { |d| h.show_detail(d, true) }.join("|")
				  end
				  cs = []
				  h.issue_list(i.descendants.visible(u).sort_by(&:lft)) { |c, l| cs << "#{c.id}/#{l}" }
				  puts "OUT:#{i.id}.C " + cs.join(",")
				  puts "OUT:#{i.id}.R " + i.relations.select { |r| r.other_issue(i)&.visible?(u) }.map { |r| "#{r.id}:#{r.relation_type_for(i)}:#{r.other_issue(i).id}" }.join(",")
				  w = u.allowed_to?(:view_issue_watchers, i.project) || u.allowed_to?(:add_issue_watchers, i.project)
				  puts "OUT:#{i.id}.W " + (w ? i.watcher_users.sorted.map(&:id).join(",") : "-")
				  puts "OUT:#{i.id}.A " + i.attachments.map(&:id).join(",")
				  puts "OUT:#{i.id}.E #{i.total_estimated_hours.inspect}"
				  puts "OUT:#{i.id}.D #{i.disabled_core_fields.sort.join(",")}:#{(i.disabled_core_fields.include?("category_id") || (i.category.nil? && i.project.issue_categories.none?)) ? 0 : 1}:#{(i.disabled_core_fields.include?("fixed_version_id") || (i.fixed_version.nil? && i.assignable_versions.none?)) ? 0 : 1}"
				  puts "OUT:#{i.id}.P #{u.wants_comments_in_reverse_order? ? 1 : 0}"
				end
				""".formatted(login);
	}

	/** Redmine's English labels for the message keys the service gives. */
	static final Map<String, String> EN = Map.ofEntries(
			Map.entry("field.project", "Project"), Map.entry("field.tracker", "Tracker"), Map.entry("field.subject", "Subject"),
			Map.entry("field.description", "Description"), Map.entry("field.status", "Status"), Map.entry("field.priority", "Priority"),
			Map.entry("field.assignedTo", "Assignee"), Map.entry("field.category", "Category"),
			Map.entry("field.fixedVersion", "Target version"), Map.entry("field.parent", "Parent task"),
			Map.entry("field.subtask", "Subtask"), Map.entry("field.startDate", "Start date"), Map.entry("field.dueDate", "Due date"),
			Map.entry("field.doneRatio", "% Done"), Map.entry("field.estimatedHours", "Estimated time"),
			Map.entry("field.private", "Private"), Map.entry("label.attachment", "File"),
			Map.entry("relation.relates", "Related to"), Map.entry("relation.duplicates", "Is duplicate of"),
			Map.entry("relation.duplicated", "Has duplicate"), Map.entry("relation.blocks", "Blocks"),
			Map.entry("relation.blocked", "Blocked by"), Map.entry("relation.precedes", "Precedes"),
			Map.entry("relation.follows", "Follows"), Map.entry("relation.copied_to", "Copied to"),
			Map.entry("relation.copied_from", "Copied from"));

	static String en(Value v) {
		if (v == null) {
			return "";
		}
		return switch (v.type()) {
		case "bool" -> "1".equals(v.text()) ? "Yes" : "No";
		case "hours" -> v.text() + " h";
		default -> v.text();
		};
	}

	/** {@code show_detail(detail, true)} in English. */
	static String sentence(Detail d) {
		String label = d.labelKey() != null ? EN.getOrDefault(d.labelKey(), d.labelKey()) : d.label();
		return switch (d.mode()) {
		case "changed" -> label + " changed from " + en(d.oldValue()) + " to " + en(d.newValue());
		case "set" -> label + " set to " + en(d.newValue());
		case "added" -> label + " " + en(d.newValue()) + " added";
		case "deleted" -> label + " deleted (" + en(d.oldValue()) + ")";
		default -> label + " updated";
		};
	}

	static String rubyFloat(BigDecimal b) {
		return b == null ? "nil" : String.valueOf(b.doubleValue());
	}

	static Map<String, String> answers(IssueDetailService service, AccessControl ac, UserAccount user, List<Long> ids) {
		Map<String, String> m = new TreeMap<>();
		for (long id : ids) {
			IssueDetail d;
			try {
				d = service.detail(id, ac, user);
			} catch (ForbiddenException e) {
				m.put(id + ".V", "0");
				continue;
			}
			m.put(id + ".V", "1");
			m.put(id + ".F", d.customFields().stream().map(f -> f.id() + "=" + f.values().stream().map(IssueDetailCompatTest::en)
					.collect(Collectors.joining(", "))).collect(Collectors.joining("|")));
			for (JournalView j : d.journals()) {
				m.put(id + ".J" + j.id(), j.indice() + ":" + (j.notes() == null ? "" : j.notes().replaceAll("\\s+", " ")) + ":"
						+ j.details().stream().map(IssueDetailCompatTest::sentence).collect(Collectors.joining("|")));
			}
			m.put(id + ".C", d.children().stream().map(c -> c.issue().id() + "/" + c.level()).collect(Collectors.joining(",")));
			m.put(id + ".R", d.relations().stream().map(r -> r.id() + ":" + r.type() + ":" + r.other().id()).collect(Collectors.joining(",")));
			m.put(id + ".W", d.watchers() == null ? "-" : d.watchers().stream().map(w -> String.valueOf(w.id())).collect(Collectors.joining(",")));
			m.put(id + ".A", d.attachments().stream().map(a -> String.valueOf(a.id())).collect(Collectors.joining(",")));
			m.put(id + ".E", rubyFloat(d.totalEstimatedHours()));
			m.put(id + ".D", d.disabledCoreFields().stream().sorted().collect(Collectors.joining(",")) + ":" + (d.showCategory() ? 1 : 0)
					+ ":" + (d.showFixedVersion() ? 1 : 0));
			m.put(id + ".P", d.commentsInReverseOrder() ? "1" : "0");
		}
		return m;
	}

	@Test
	void sameIssuePagesAsRedmine() {
		Compat compat = Compat.require();
		Compat.Pair p = compat.pair("detail");
		assertTrue(compat.runner.run(p.redmineDb(), PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
		assertTrue(compat.runner.run(p.redmineDb(), IssueQueryCompatTest.ATTRIBUTES).get(0).startsWith("ok"));
		assertTrue(compat.runner.run(p.redmineDb(), DETAIL).get(0).startsWith("ok"));
		List<String> differences = new ArrayList<>();
		boolean debug = System.getenv("TTKT_COMPAT_DEBUG") != null;
		try (RedmineDatabase db = RedmineDatabase.open(compat.config(p.redmineDb(), false))) {
			IssueDetailService service = new IssueDetailService(db.database(), new SettingsRepository(db.database()));
			List<Long> ids = db.database().queryList(PreparedSql.of("select id from issues order by id"), r -> r.getLong(1));
			for (String login : List.of("admin", "alice", "bob", "carol", "dave")) {
				Map<String, String> expected = new TreeMap<>();
				for (String line : compat.runner.run(p.redmineDb(), questions(login))) {
					int sp = line.indexOf(' ');
					expected.put(sp < 0 ? line : line.substring(0, sp), sp < 0 ? "" : line.substring(sp + 1).strip());
				}
				UserAccount user = new UserRepository(db.database()).findByLogin(login).orElseThrow();
				Map<String, String> actual = answers(service, AccessControl.forUser(db.database(), user), user, ids);
				if (debug) {
					expected.forEach((k, v) -> System.out.println("case> " + login + " " + k + " " + v));
				}
				for (String k : new java.util.TreeSet<>(java.util.stream.Stream.concat(expected.keySet().stream(),
						actual.keySet().stream()).toList())) {
					String e = expected.get(k);
					String a = actual.get(k);
					if (!java.util.Objects.equals(e, a == null ? null : a.strip())) {
						differences.add(login + " " + k + "\n    redmine: " + e + "\n    tickets: " + a);
					}
				}
			}
		}
		assertEquals(List.of(), differences.subList(0, Math.min(20, differences.size())), differences.size() + " differences");
	}
}
