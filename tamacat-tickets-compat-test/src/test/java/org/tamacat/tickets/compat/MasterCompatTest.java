/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.master.Masters.Tracker;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserRepository;

/** T-102 against Redmine 7.0.3: the master data and its rules read the same. */
class MasterCompatTest {

	static final String SCENARIO = """
			User.current = User.find(1)
			developer, reporter = Role.where(builtin: 0).order(:id).to_a[1, 2]
			t1, t2, t3 = Tracker.sorted.to_a
			t2.core_fields = Tracker::CORE_FIELDS - %w(category_id due_date description)
			t2.save!
			t4 = Tracker.create!(name: "Task", default_status_id: IssueStatus.first.id, position: 2)
			IssueStatus.create!(name: "Waiting", position: 2)
			IssuePriority.create!(name: "Someday", active: false)
			IssuePriority.create!(name: "Second default", position: 1)
			trackers = Tracker.pluck(:id)
			mods = Redmine::AccessControl.available_project_modules.map(&:to_s)
			mk = lambda do |ident, parent, tracker_ids|
			  p = Project.new(name: ident, identifier: ident, is_public: true, enabled_module_names: mods, tracker_ids: tracker_ids)
			  p.save!
			  p.set_parent!(parent) if parent
			  p.reload
			end
			a = mk.call("a", nil, trackers)
			a1 = mk.call("a1", a, [t1.id, t2.id])
			a11 = mk.call("a11", a1, [t3.id, t4.id])
			a2 = mk.call("a2", a, trackers)
			b = mk.call("b", nil, [t2.id])
			c = mk.call("c", nil, trackers)
			[a, a1, a11, a2, b, c].each_with_index do |p, i|
			  Version::VERSION_SHARINGS.each_with_index do |s, j|
			    date = (i + j).even? ? nil : Date.new(2027, 1 + j, 1 + i)
			    Version.create!(project: p, name: "#{p.identifier}-#{s}", sharing: s, effective_date: date)
			  end
			end
			c.archive
			%w[Zeta alpha Beta].each { |n| IssueCategory.create!(project: a, name: n) }
			IssueCustomField.create!(name: "All", field_format: "string", is_for_all: true, tracker_ids: [t1.id, t2.id])
			IssueCustomField.create!(name: "Proj", field_format: "list", possible_values: ["x", "y", "日本語"], is_for_all: false,
			  project_ids: [a1.id], tracker_ids: trackers)
			IssueCustomField.create!(name: "Hidden", field_format: "string", is_for_all: true, visible: false,
			  role_ids: [developer.id], tracker_ids: trackers)
			IssueCustomField.create!(name: "Multi", field_format: "list", multiple: true, possible_values: %w[a b c], is_for_all: true,
			  tracker_ids: [t3.id])
			UserCustomField.create!(name: "UserCF", field_format: "string")
			%w[alice bob].each do |l|
			  u = User.new(firstname: l, lastname: "Test", mail: "#{l}@example.com"); u.login = l; u.password = "Password123!"; u.save!
			end
			Member.create!(project: a, principal: User.find_by_login("alice"), role_ids: [developer.id])
			Member.create!(project: a, principal: User.find_by_login("bob"), role_ids: [reporter.id])
			puts "OUT:ok"
			""";

	static final String QUESTIONS = """
			ids = ->(list) { list.map(&:id).join(",") }
			puts "OUT:T " + Tracker.sorted.map { |t| "#{t.id}:#{t.disabled_core_fields.join("/")}" }.join(",")
			puts "OUT:S " + ids.(IssueStatus.sorted)
			puts "OUT:PR " + ids.(IssuePriority.active.sorted)
			puts "OUT:PD #{IssuePriority.default&.id}"
			Project.order(:id).each do |p|
			  puts "OUT:PT#{p.id} " + ids.(p.trackers.sorted)
			  puts "OUT:V#{p.id} " + ids.(p.shared_versions.sorted)
			  puts "OUT:C#{p.id} " + ids.(p.issue_categories)
			  puts "OUT:CF#{p.id} " + ids.(p.all_issue_custom_fields)
			  Tracker.sorted.each { |t| puts "OUT:AC#{p.id}-#{t.id} " + ids.(Issue.new(project: p, tracker: t).available_custom_fields) }
			end
			CustomField.order(:id).each { |cf| puts "OUT:PV#{cf.id} #{cf.type} " + Array(cf.possible_values).join("|") }
			users = { "admin" => User.find(1), "alice" => User.find_by_login("alice"), "bob" => User.find_by_login("bob"), "anonymous" => User.anonymous }
			users.each do |name, u|
			  Project.order(:id).each do |p|
			    puts "OUT:VB#{name}-#{p.id} " + IssueCustomField.sorted.map { |cf| cf.visible_by?(p, u) ? 1 : 0 }.join
			  end
			end
			""";

	private static String ids(List<?> list, Function<Object, Long> id) {
		return String.join(",", list.stream().map(x -> String.valueOf(id.apply(x))).toList());
	}

	@Test
	void sameMasterDataAsRedmine() {
		Compat compat = Compat.require();
		Compat.Pair p = compat.pair("master");
		assertEquals(List.of("ok"), compat.runner.run(p.redmineDb(), SCENARIO));
		List<String> expected = compat.runner.run(p.redmineDb(), QUESTIONS);
		if (System.getenv("TTKT_COMPAT_DEBUG") != null) {
			expected.forEach(l -> System.out.println("redmine> " + l));
		}

		List<String> actual = new ArrayList<>();
		try (RedmineDatabase db = RedmineDatabase.open(compat.config(p.redmineDb(), false))) {
			MasterRepository m = new MasterRepository(db.database());
			actual.add("T " + String.join(",", m.trackers().stream()
					.map(t -> t.id() + ":" + String.join("/", t.disabledCoreFields())).toList()));
			actual.add("S " + ids(m.statuses(), x -> ((org.tamacat.tickets.master.Masters.IssueStatus) x).id()));
			actual.add("PR " + ids(m.priorities(), x -> ((org.tamacat.tickets.master.Masters.Enumeration) x).id()));
			actual.add("PD " + m.defaultPriority().map(e -> String.valueOf(e.id())).orElse(""));
			List<Long> projects = db.database().queryList(PreparedSql.of("select id from projects order by id"), r -> r.getLong(1));
			List<Tracker> trackers = m.trackers();
			for (long pid : projects) {
				actual.add("PT" + pid + " " + ids(m.trackers(pid), x -> ((Tracker) x).id()));
				actual.add("V" + pid + " " + ids(m.sharedVersions(pid), x -> ((org.tamacat.tickets.master.Masters.Version) x).id()));
				actual.add("C" + pid + " " + ids(m.categories(pid), x -> ((org.tamacat.tickets.master.Masters.IssueCategory) x).id()));
				actual.add("CF" + pid + " " + ids(m.issueCustomFields(pid), x -> ((CustomField) x).id()));
				for (Tracker t : trackers) {
					actual.add("AC" + pid + "-" + t.id() + " " + ids(m.availableCustomFields(pid, t.id()), x -> ((CustomField) x).id()));
				}
			}
			List<CustomField> all = db.database().queryList(PreparedSql.of("select distinct type from custom_fields order by type"),
					r -> r.getString(1)).stream().flatMap(type -> m.customFields(type).stream())
					.sorted(java.util.Comparator.comparingLong(CustomField::id)).toList();
			for (CustomField cf : all) {
				actual.add("PV" + cf.id() + " " + cf.type() + " " + String.join("|", cf.possibleValues()));
			}
			UserRepository users = new UserRepository(db.database());
			List<CustomField> issueFields = m.customFields("IssueCustomField");
			for (String name : List.of("admin", "alice", "bob", "anonymous")) {
				AccessControl ac = name.equals("anonymous") ? AccessControl.anonymous(db.database())
						: AccessControl.forUser(db.database(), users.findByLogin(name).orElseThrow());
				for (long pid : projects) {
					StringBuilder sb = new StringBuilder("VB" + name + "-" + pid + " ");
					issueFields.forEach(cf -> sb.append(m.visibleBy(cf, pid, ac) ? '1' : '0'));
					actual.add(sb.toString());
				}
			}
		}
		List<String> differences = new ArrayList<>();
		for (int i = 0; i < Math.max(expected.size(), actual.size()); i++) {
			String e = i < expected.size() ? expected.get(i) : "(none)";
			String a = i < actual.size() ? actual.get(i) : "(none)";
			if (!e.strip().equals(a.strip())) {
				differences.add("redmine: " + e + "\n    tickets: " + a);
			}
		}
		assertTrue(expected.size() > 50, "answers: " + expected.size());
		assertEquals(List.of(), differences.subList(0, Math.min(15, differences.size())), differences.size() + " differences");
	}
}
