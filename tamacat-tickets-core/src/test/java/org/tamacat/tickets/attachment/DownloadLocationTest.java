/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.attachment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.storage.AttachmentStorage;
import org.tamacat.tickets.storage.StoredFile;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.user.UserRepository;

/** Downloads redirected to the storage (the s3 storage's presigned URLs): the same checks as the download itself. */
class DownloadLocationTest {

	private PooledDatabase pdb;
	private Database db;
	private final List<String> asked = new ArrayList<>();
	private boolean presign = true;

	/** A storage whose files all exist and which presigns when asked to. */
	private final AttachmentStorage storage = new AttachmentStorage() {
		@Override
		public String id() {
			return "stub";
		}

		@Override
		public StoredFile store(String filename, LocalDateTime localNow, InputStream in) {
			throw new UnsupportedOperationException();
		}

		@Override
		public InputStream open(String diskDirectory, String diskFilename) {
			return new ByteArrayInputStream(new byte[0]);
		}

		@Override
		public void delete(String diskDirectory, String diskFilename) {
		}

		@Override
		public boolean exists(String diskDirectory, String diskFilename) {
			return !diskFilename.contains("gone");
		}

		@Override
		public Optional<URI> presignedDownload(String diskDirectory, String diskFilename, String contentType, String contentDisposition) {
			asked.add(diskDirectory + "/" + diskFilename + " " + contentType + " " + contentDisposition);
			return presign ? Optional.of(URI.create("https://bucket.example/" + diskDirectory + "/" + diskFilename + "?sig")) : Optional.empty();
		}
	};

	@BeforeEach
	void setUp() {
		pdb = DatabaseFactory.create(new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "db.user",
				"sa")), "db", "dl");
		db = pdb.database();
		new DatabaseInitializer(db).initialize("en", "admin");
		Instant t = Instant.parse("2026-12-01T00:00:00Z");
		db.update(PreparedSql.of("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members)"
				+ " values (1, 'P', 'p', ?, 1, 1, 2, ?)", false, false));
		db.update(PreparedSql.of("insert into enabled_modules (project_id, name) values (1, 'issue_tracking')"));
		db.update(PreparedSql.of("insert into issues (id, tracker_id, project_id, subject, status_id, priority_id, author_id, lock_version,"
				+ " done_ratio, root_id, lft, rgt, is_private, created_on, updated_on) values (1, 1, 1, 'i', 1, 2, 1, 0, 0, 1, 1, 2, ?, ?, ?)",
				false, t, t));
		int id = 1;
		for (String[] f : new String[][] { { "spec.pdf", "text/html", "261201000000_spec.pdf" }, { "a.txt", "", "261201000000_a.txt" },
				{ "b.txt", "", "261201000000_gone.txt" } }) {
			db.update(PreparedSql.of("insert into attachments (id, container_id, container_type, filename, disk_filename, filesize,"
					+ " content_type, digest, downloads, author_id, created_on, description, disk_directory) values"
					+ " (?, 1, 'Issue', ?, ?, 3, ?, 'd', 0, 1, ?, '', '2026/12')", id++, f[0], f[2], f[1], t));
		}
	}

	@AfterEach
	void tearDown() {
		pdb.close();
	}

	private AttachmentService service() {
		return new AttachmentService(db, new SettingsRepository(db), storage, Clock.systemUTC());
	}

	@Test
	void redirectsAfterTheChecks() {
		var admin = new UserRepository(db).findById(1).orElseThrow();
		Optional<URI> u = service().downloadLocation(1, admin, (type, name) -> type + "; " + name);
		assertEquals("https://bucket.example/2026/12/261201000000_spec.pdf?sig", u.orElseThrow().toString());
		// a PDF is inline and always sent as a PDF (T-309), whatever type was uploaded
		assertEquals("2026/12/261201000000_spec.pdf application/pdf inline; spec.pdf", asked.get(0));
		service().downloadLocation(2, admin, (type, name) -> type + "; " + name);
		assertEquals("2026/12/261201000000_a.txt text/plain attachment; a.txt", asked.get(1));

		assertThrows(NotFoundException.class, () -> service().downloadLocation(3, admin, (a, b) -> a), "the file is gone");
		assertThrows(NotFoundException.class, () -> service().downloadLocation(99, admin, (a, b) -> a));
		assertThrows(ForbiddenException.class, () -> service().downloadLocation(1, null, (a, b) -> a), "private project");
		assertEquals(2, asked.size(), "nothing presigned for those");

		presign = false;
		assertTrue(service().downloadLocation(1, admin, (a, b) -> a).isEmpty(), "sent by the application");
	}
}
