/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.master;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.master.Masters.Tracker;
import org.tamacat.tickets.master.Masters.Version;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserRepository;

/** The master data on H2 (compared with Redmine in MasterCompatTest). */
class MasterRepositoryTest {

	private PooledDatabase pdb;
	private Database db;
	private MasterRepository m;

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "master");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		m = new MasterRepository(db);
		// tree: 1 (lft 1..8) > 2 (2..5) > 3 (3..4); 1 > 4 (6..7); 5 root (9..10); 6 root archived (11..12)
		Object[][] projects = { { 1, null, 1, 8, 1 }, { 2, 1, 2, 5, 1 }, { 3, 2, 3, 4, 1 }, { 4, 1, 6, 7, 1 }, { 5, null, 9, 10, 1 },
				{ 6, null, 11, 12, 9 } };
		for (Object[] p : projects) {
			sql("insert into projects (id, name, identifier, is_public, status, parent_id, lft, rgt, inherit_members)"
					+ " values (?, ?, ?, ?, ?, ?, ?, ?, ?)", p[0], "p" + p[0], "p" + p[0], true, p[4],
					p[1] == null ? org.tamacat.dao.BindValue.ofNull(java.sql.Types.INTEGER) : p[1], p[2], p[3], false);
		}
		long v = 1;
		for (int p = 1; p <= 6; p++) {
			for (String s : Version.SHARINGS) {
				sql("insert into versions (id, project_id, name, status, sharing) values (?, ?, ?, 'open', ?)", v++, p, "p" + p + "-" + s, s);
			}
		}
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private List<String> sharedVersionNames(long projectId) {
		return m.sharedVersions(projectId).stream().map(Version::name).sorted().toList();
	}

	@Test
	void trackersStatusesPriorities() {
		sql("update trackers set fields_bits = ? where id = 2", (1 << 1) | (1 << 5) | (1 << 8));
		Tracker feature = m.trackers().stream().filter(t -> t.id() == 2).findFirst().orElseThrow();
		assertEquals(List.of("category_id", "due_date", "description"), feature.disabledCoreFields());
		assertEquals(7, feature.coreFields().size());
		assertEquals(List.of(1L, 2L, 3L), m.trackers().stream().map(Tracker::id).toList());
		assertEquals(6, m.statuses().size());
		assertEquals(List.of("Low", "Normal", "High", "Urgent", "Immediate"), m.priorities().stream().map(Masters.Enumeration::name).toList());
		assertEquals("Normal", m.defaultPriority().orElseThrow().name());
		sql("update enumerations set active = ? where name = 'Low'", false);
		assertEquals(4, m.priorities().size());
	}

	@Test
	void versionsAreSharedAlongTheTree() {
		// project 3 (grandchild): own; system of all live projects; tree of its tree; hierarchy / descendants of ancestors
		assertEquals(List.of("p1-descendants", "p1-hierarchy", "p1-system", "p1-tree", "p2-descendants", "p2-hierarchy", "p2-system",
				"p2-tree", "p3-descendants", "p3-hierarchy", "p3-none", "p3-system", "p3-tree", "p4-system", "p4-tree", "p5-system"),
				sharedVersionNames(3));
		// project 1 (root): hierarchy of descendants, not their descendants-only versions
		assertTrue(sharedVersionNames(1).contains("p3-hierarchy"));
		assertFalse(sharedVersionNames(1).contains("p3-descendants"));
		// another root sees only system-wide versions of others; nothing of the archived project 6
		assertEquals(List.of("p1-system", "p2-system", "p3-system", "p4-system", "p5-descendants", "p5-hierarchy", "p5-none",
				"p5-system", "p5-tree"), sharedVersionNames(5));
	}

	@Test
	void customFieldsOfProjectAndTracker() {
		sql("insert into custom_fields (id, type, name, field_format, possible_values, is_required, is_for_all, is_filter, position,"
				+ " searchable, editable, visible, multiple) values"
				+ " (1, 'IssueCustomField', 'All', 'string', null, false, true, false, 1, false, true, true, false),"
				+ " (2, 'IssueCustomField', 'Proj', 'list', ?, false, false, false, 2, false, true, true, false),"
				+ " (3, 'IssueCustomField', 'Hidden', 'string', null, false, true, false, 3, false, true, false, false)",
				"---\n- x\n- 日本語\n");
		sql("insert into custom_fields_trackers (custom_field_id, tracker_id) values (1, 1), (2, 1), (2, 2), (3, 1)");
		sql("insert into custom_fields_projects (custom_field_id, project_id) values (2, 2)");
		sql("insert into custom_fields_roles (custom_field_id, role_id) values (3, 4)");
		assertEquals(List.of(1L, 3L), m.issueCustomFields(1).stream().map(CustomField::id).toList());
		assertEquals(List.of(1L, 2L, 3L), m.availableCustomFields(2, 1).stream().map(CustomField::id).toList());
		assertEquals(List.of(2L), m.availableCustomFields(2, 2).stream().map(CustomField::id).toList());
		CustomField proj = m.issueCustomFields(2).get(1);
		assertEquals(List.of("x", "日本語"), proj.possibleValues());

		CustomField hidden = m.customFields("IssueCustomField").get(2);
		assertTrue(m.visibleBy(hidden, 2, AccessControl.forUser(db, new UserRepository(db).findById(1).orElseThrow())), "admin");
		assertFalse(m.visibleBy(hidden, 2, AccessControl.anonymous(db)));
	}
}
