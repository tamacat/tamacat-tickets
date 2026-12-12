/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.file;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.attachment.AttachmentService;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.storage.LocalAttachmentStorage;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserRepository;

/** Files on H2 (T-604). */
class FileServiceTest {

	@TempDir
	Path dir;

	private PooledDatabase pdb;
	private Database db;
	private AttachmentService attachments;
	private FileService service;

	private void sql(String s, Object... args) {
		db.update(PreparedSql.of(s, args));
	}

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
				"db.user", "sa")), "db", "files");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		attachments = new AttachmentService(db, new SettingsRepository(db), new LocalAttachmentStorage(dir), Clock.systemUTC());
		service = new FileService(db, attachments);
		for (Object[] u : new Object[][] { { 10, "bob" }, { 12, "dave" } }) {
			sql("insert into users (id, login, hashed_password, firstname, lastname, admin, status, language, type, mail_notification,"
					+ " must_change_passwd, twofa_required) values (?, ?, '', ?, 'X', ?, 1, '', 'User', 'all', ?, ?)", u[0], u[1], u[1], false,
					false, false);
		}
		// a public project where bob is a manager, a private one without members
		sql("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members) values (1, 'P', 'p', ?, 1, 1, 2, ?),"
				+ " (2, 'Q', 'q', ?, 1, 3, 4, ?)", true, false, false, false);
		sql("insert into enabled_modules (id, project_id, name) values (1, 1, 'files'), (2, 2, 'files')");
		sql("insert into members (id, user_id, project_id, created_on, mail_notification) values (1, 10, 1, ?, ?)", Instant.now(), false);
		long manager = db.queryOne(PreparedSql.of("select id from roles where name = 'Manager'"), r -> r.getLong(1)).orElseThrow();
		sql("insert into member_roles (member_id, role_id) values (1, ?)", manager);
		// versions: two dated on the same day (by name), one later, one without a date; one of another project
		Instant now = Instant.now();
		sql("insert into versions (id, project_id, name, effective_date, status, sharing, created_on, updated_on) values"
				+ " (1, 1, 'b', ?, 'open', 'none', ?, ?), (2, 1, 'a', ?, 'open', 'none', ?, ?), (3, 1, 'later', ?, 'open', 'none', ?, ?),"
				+ " (4, 1, 'undated', null, 'open', 'none', ?, ?), (5, 2, 'other', null, 'open', 'none', ?, ?)",
				LocalDate.of(2027, 1, 1), now, now, LocalDate.of(2027, 1, 1), now, now, LocalDate.of(2027, 2, 1), now, now, now, now, now, now);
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

	private List<Map<String, Object>> upload(UserAccount user, String... names) {
		List<Map<String, Object>> out = new ArrayList<>();
		for (String n : names) {
			AttachmentService.Attachment a = attachments.upload(user, n, "text/plain",
					new ByteArrayInputStream(("content of " + n).getBytes(StandardCharsets.UTF_8)));
			out.add(Map.of("token", a.token()));
		}
		return out;
	}

	@Test
	void createListAndDelete() {
		UserAccount bob = u("bob");
		UserAccount dave = u("dave");
		assertThrows(ForbiddenException.class, () -> service.create(1, null, dave, access(dave), upload(dave, "x.txt")));
		// nothing attached: label_attachment + invalid
		ValidationException e = assertThrows(ValidationException.class, () -> service.create(1, null, bob, access(bob), List.of(Map.of("token", "1.bad"))));
		assertEquals(Map.of("base", "error.file.invalid"), e.fieldErrors());
		// a version of another project: @project.versions.find_by_id
		assertThrows(NotFoundException.class, () -> service.create(1, 5L, bob, access(bob), upload(bob, "x.txt")));

		MailEvents.begin();
		List<Long> ids = service.create(1, null, bob, access(bob), upload(bob, "b.txt", "a.txt"));
		assertEquals(List.of(new MailEvents.AttachmentsAdded(ids)), MailEvents.end());
		service.create(1, 4L, bob, access(bob), upload(bob, "u.txt"));
		service.create(1, 2L, bob, access(bob), upload(bob, "v.txt"));

		// the project first, then the versions in reverse Version#<=>: undated, later, b, a (same date: by name)
		List<FileService.Container> cs = service.containers(1, access(dave), "filename", false);
		assertEquals(List.of("Project", "Version", "Version", "Version", "Version"), cs.stream().map(FileService.Container::type).toList());
		assertEquals(List.of(1L, 4L, 3L, 1L, 2L), cs.stream().map(FileService.Container::id).toList());
		assertEquals(List.of("a.txt", "b.txt"), cs.get(0).files().stream().map(FileService.FileRow::filename).toList());
		assertEquals(List.of("b.txt", "a.txt"), service.containers(1, access(dave), "filename", true).get(0).files().stream()
				.map(FileService.FileRow::filename).toList());
		assertEquals(List.of("u.txt"), cs.get(1).files().stream().map(FileService.FileRow::filename).toList());
		assertEquals("SHA256", cs.get(0).files().get(0).digestType());
		assertEquals("bob X", cs.get(0).files().get(0).authorName());

		// the downloads are counted for project and version files only
		long a = cs.get(0).files().get(0).id();
		attachments.countDownload(a);
		attachments.countDownload(a);
		assertEquals(List.of("a.txt", "b.txt"), service.containers(1, access(dave), "downloads", true).get(0).files().stream()
				.map(FileService.FileRow::filename).toList());
		assertEquals(2, service.containers(1, access(dave), "filename", false).get(0).files().get(0).downloads());

		// view_files: a visible project's files are visible to non-members, a private project's are not
		AttachmentService.Attachment att = attachments.find(a).orElseThrow();
		assertTrue(attachments.visible(att, access(dave), dave));
		assertThrows(ForbiddenException.class, () -> service.containers(2, access(dave), "filename", false));

		// delete: manage_files
		assertThrows(ForbiddenException.class, () -> service.deleteAttachment(a, dave, access(dave)));
		service.deleteAttachment(a, bob, access(bob));
		assertFalse(attachments.find(a).isPresent());
		assertEquals(List.of("b.txt"), service.containers(1, access(bob), "filename", false).get(0).files().stream()
				.map(FileService.FileRow::filename).toList());

		// new: the versions sorted (date, none last; name)
		assertEquals(List.of("a", "b", "later", "undated"), service.versions(1).stream().map(FileService.Version::name).toList());
	}

	@Test
	void versionOrder() {
		FileService.Version a = new FileService.Version(1, "B", LocalDate.of(2027, 1, 1));
		FileService.Version b = new FileService.Version(2, "a", LocalDate.of(2027, 1, 1));
		FileService.Version c = new FileService.Version(3, "z", null);
		// Ruby's String#<=>: "B" before "a" (by the bytes)
		assertTrue(FileService.VERSION_ORDER.compare(a, b) < 0);
		assertTrue(FileService.VERSION_ORDER.compare(b, c) < 0);
	}
}
