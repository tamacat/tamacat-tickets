/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.document;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/** Documents on H2 (T-603). */
class DocumentServiceTest {

	private PooledDatabase pdb;
	private Database db;
	private DocumentService service;

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	private long count(String s, Object... args) {
		return db.queryOne(PreparedSql.of(s, args), r -> r.getLong(1)).orElseThrow();
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "documents");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		service = new DocumentService(db, Clock.fixed(Instant.parse("2026-12-12T10:00:00Z"), ZoneOffset.UTC), null);
		for (Object[] u : new Object[][] { { 10, "bob" }, { 12, "dave" } }) {
			sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type, mail_notification,"
					+ " must_change_passwd, twofa_required) values (?, ?, '', ?, 'X', ?, 1, '', 'User', 'all', ?, ?)", u[0], u[1], u[1], false,
					false, false);
		}
		// a public project where bob is a manager, a private one without members
		sql("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members) values (1, 'P', 'p', ?, 1, 1, 2, ?),"
				+ " (2, 'Q', 'q', ?, 1, 3, 4, ?)", true, false, false, false);
		sql("insert into enabled_modules (id, project_id, name) values (1, 1, 'documents'), (2, 2, 'documents')");
		sql("insert into members (id, user_id, project_id, created_on, mail_notification) values (1, 10, 1, ?, ?)", Instant.now(), false);
		long manager = db.queryOne(PreparedSql.of("select id from roles where name = 'Manager'"), r -> r.getLong(1)).orElseThrow();
		sql("insert into member_roles (member_id, role_id) values (1, ?)", manager);
	}

	@AfterEach
	void tearDown() {
		MailEvents.end();
		pdb.close();
	}

	private UserAccount u(String login) {
		return new UserRepository(db).findByLogin(login).orElseThrow();
	}

	private AccessControl access(UserAccount user) {
		return AccessControl.forUser(db, user);
	}

	private static Map<String, Object> p(Object... kv) {
		Map<String, Object> m = new HashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	private long category(String name) {
		return db.queryOne(PreparedSql.of("select id from enumerations where type = 'DocumentCategory' and name = ?", name), r -> r.getLong(1))
				.orElseThrow();
	}

	@Test
	void createValidatesAndNotifies() {
		UserAccount bob = u("bob");
		UserAccount dave = u("dave");
		assertThrows(ForbiddenException.class, () -> service.create(1, dave, access(dave), p("title", "t")));
		// an unknown category gives the default on create (Document#initialize), not on update
		ValidationException e = assertThrows(ValidationException.class, () -> service.create(1, bob, access(bob), p("title", "", "category_id", "999")));
		assertEquals(List.of("title"), List.copyOf(e.fieldErrors().keySet()));
		e = assertThrows(ValidationException.class, () -> service.create(1, bob, access(bob), p("title", "x".repeat(256))));
		assertEquals(Map.of("title", "error.tooLong"), e.fieldErrors());
		MailEvents.begin();
		long id = service.create(1, bob, access(bob), p("title", "Spec", "description", "text")).id();
		assertEquals(List.of(new MailEvents.DocumentAdded(id, 10)), MailEvents.end());
		DocumentService.Document d = service.find(id, access(bob));
		assertEquals(service.defaultCategory().orElseThrow().id(), d.categoryId(), "the default category (or the first)");
		assertEquals(Instant.parse("2026-12-12T10:00:00Z"), d.updatedOn(), "no file: its own date");
		assertTrue(service.find(id, access(dave)).title().equals("Spec"), "a public project's documents are visible");
		// edit and delete need their permissions
		assertThrows(ForbiddenException.class, () -> service.update(id, dave, access(dave), p("title", "x")));
		service.update(id, bob, access(bob), p("title", "Spec 2"));
		e = assertThrows(ValidationException.class, () -> service.update(id, bob, access(bob), p("category_id", "999")));
		assertEquals(Map.of("category_id", "error.blank"), e.fieldErrors());
		assertEquals("Spec 2", service.get(id).title());
		assertThrows(ForbiddenException.class, () -> service.destroy(id, dave, access(dave)));
		assertEquals(1L, service.destroy(id, bob, access(bob)));
		assertEquals(0, count("select count(*) from documents"));
	}

	@Test
	void customFieldsAndVisibility() {
		UserAccount bob = u("bob");
		UserAccount dave = u("dave");
		sql("insert into custom_fields (id, type, name, field_format, is_required, visible, position, default_value, possible_values, multiple,"
				+ " is_for_all, is_filter, searchable, editable) values (50, 'DocumentCustomField', 'Owner', 'string', ?, ?, 1, 'x', null, ?, ?, ?, ?, ?)",
				true, true, false, false, false, false, true);
		ValidationException e = assertThrows(ValidationException.class, () -> service.create(1, bob, access(bob), p("title", "",
				"custom_field_values", Map.of("50", ""))));
		assertEquals(List.of("custom_field_values.50", "title"), List.copyOf(e.fieldErrors().keySet()), "custom values first, as Redmine");
		long id = service.create(1, bob, access(bob), p("title", "t", "category_id", String.valueOf(category("Technical documentation")))).id();
		assertEquals("x", service.fields(id, 1, access(bob)).get(0).value(), "the default value");
		service.update(id, bob, access(bob), p("custom_field_values", Map.of("50", "bob")));
		assertEquals("bob", service.fields(id, 1, access(bob)).get(0).value());
		// a private project
		sql("insert into documents (id, project_id, category_id, title, description, created_on) values (90, 2, ?, 'q', '', ?)",
				category("Technical documentation"), Instant.now());
		assertThrows(ForbiddenException.class, () -> service.find(90, access(dave)));
		assertThrows(NotFoundException.class, () -> service.find(91, access(dave)));
		assertEquals(List.of(id), service.documents(1, access(dave)).stream().map(DocumentService.Document::id).toList());
	}
}
