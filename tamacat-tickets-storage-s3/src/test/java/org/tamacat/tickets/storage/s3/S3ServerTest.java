/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.storage.s3;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.storage.AttachmentStorage;
import org.tamacat.tickets.storage.AttachmentStorageProvider;
import org.tamacat.tickets.storage.StoredFile;

/**
 * Against a real S3-compatible server, when {@code TTKT_TEST_S3_ENDPOINT} is set (skipped
 * otherwise): {@code TTKT_TEST_S3_ACCESS_KEY_ID}, {@code TTKT_TEST_S3_SECRET_ACCESS_KEY},
 * {@code TTKT_TEST_S3_REGION} (us-east-1), {@code TTKT_TEST_S3_PATH_STYLE} (true). Each run uses a
 * new prefix in the bucket {@code ttkt-test}, created when missing.
 */
class S3ServerTest {

	private S3AttachmentStorage storage;
	private String prefix;

	@TempDir
	Path tmp;

	private static String env(String name, String dflt) {
		String v = System.getenv(name);
		return v == null || v.isBlank() ? dflt : v;
	}

	private Map<String, String> config(String prefix) {
		Map<String, String> m = new HashMap<>();
		m.put("attachment.storage", "s3");
		m.put("attachment.s3.endpoint", System.getenv("TTKT_TEST_S3_ENDPOINT"));
		m.put("attachment.s3.region", env("TTKT_TEST_S3_REGION", "us-east-1"));
		m.put("attachment.s3.bucket", env("TTKT_TEST_S3_BUCKET", "ttkt-test"));
		m.put("attachment.s3.path-style", env("TTKT_TEST_S3_PATH_STYLE", "true"));
		m.put("attachment.s3.access-key-id", System.getenv("TTKT_TEST_S3_ACCESS_KEY_ID"));
		m.put("attachment.s3.secret-access-key", System.getenv("TTKT_TEST_S3_SECRET_ACCESS_KEY"));
		m.put("attachment.s3.prefix", prefix);
		m.put("attachment.s3.presigned-download", "true");
		return m;
	}

	@BeforeEach
	void setUp() throws Exception {
		org.junit.jupiter.api.Assumptions.assumeTrue(System.getenv("TTKT_TEST_S3_ENDPOINT") != null, "TTKT_TEST_S3_ENDPOINT not set");
		prefix = "it-" + UUID.randomUUID();
		AttachmentStorage s = AttachmentStorageProvider.load(new AppConfig(config(prefix + "/files")));
		assertEquals("s3", s.id(), "found by the ServiceLoader");
		storage = (S3AttachmentStorage) s;
		storage.client().createBucket();
	}

	private static byte[] read(InputStream in) throws Exception {
		try (in) {
			return in.readAllBytes();
		}
	}

	@Test
	void storeOpenDelete() throws Exception {
		byte[] data = "hello S3\n".getBytes(StandardCharsets.UTF_8);
		LocalDateTime now = LocalDateTime.of(2026, 12, 10, 21, 30, 5);
		StoredFile f = storage.store("report.txt", now, new ByteArrayInputStream(data));
		assertEquals("2026/12", f.diskDirectory());
		assertEquals("261210213005_report.txt", f.diskFilename());
		assertEquals(data.length, f.size());
		assertEquals(SigV4.sha256Hex(data), f.sha256());
		assertTrue(storage.exists(f.diskDirectory(), f.diskFilename()));
		assertEquals(data.length, storage.client().head(prefix + "/files/2026/12/261210213005_report.txt").getAsLong(), "the key");
		assertArrayEquals(data, read(storage.open(f.diskDirectory(), f.diskFilename())));

		// the same name and second: the time stamp moves on, as Redmine's
		StoredFile g = storage.store("report.txt", now, new ByteArrayInputStream("other".getBytes(StandardCharsets.UTF_8)));
		assertEquals("261210213006_report.txt", g.diskFilename());
		assertArrayEquals(data, read(storage.open(f.diskDirectory(), f.diskFilename())), "not overwritten");

		// a Japanese name: the MD5 of the name and the extension
		StoredFile j = storage.store("報告書.pdf", now, new ByteArrayInputStream(new byte[0]));
		assertTrue(j.diskFilename().matches("261210213005_[0-9a-f]{32}\\.pdf"), j.diskFilename());
		assertEquals(0, j.size());

		// a presigned URL serves the file with the asked type and disposition
		URI u = storage.presignedDownload(f.diskDirectory(), f.diskFilename(), "text/plain", "attachment; filename=\"report.txt\"")
				.orElseThrow();
		HttpResponse<byte[]> res = HttpClient.newHttpClient().send(HttpRequest.newBuilder(u).build(), HttpResponse.BodyHandlers.ofByteArray());
		assertEquals(200, res.statusCode(), new String(res.body(), StandardCharsets.UTF_8));
		assertArrayEquals(data, res.body());
		assertEquals("attachment; filename=\"report.txt\"", res.headers().firstValue("Content-Disposition").orElse(null));
		assertTrue(res.headers().firstValue("Content-Type").orElse("").startsWith("text/plain"));
		HttpResponse<byte[]> tampered = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(u.toString()
				.replace("report.txt", "other.txt"))).build(), HttpResponse.BodyHandlers.ofByteArray());
		assertNotEquals(200, tampered.statusCode());

		storage.delete(f.diskDirectory(), f.diskFilename());
		assertFalse(storage.exists(f.diskDirectory(), f.diskFilename()));
		assertThrows(NoSuchFileException.class, () -> storage.open(f.diskDirectory(), f.diskFilename()));
		storage.delete(f.diskDirectory(), f.diskFilename()); // again: no error
		assertThrows(java.io.IOException.class, () -> storage.open("../x", "y"), "no way out of the prefix");

		AttachmentStorage.Status st = storage.status();
		assertTrue(st.writable(), st.error());
		assertTrue(st.location().startsWith("s3://"), st.location());
	}

	@Test
	void copyBothWays() throws Exception {
		Path files = tmp.resolve("files");
		Files.createDirectories(files.resolve("2026/11"));
		Files.writeString(files.resolve("2026/11/261101000000_a.txt"), "a");
		Files.write(files.resolve("2026/11/261101000001_b.bin"), new byte[100_000]);
		Files.writeString(files.resolve(".hidden"), "x");
		ByteArrayOutputStream log = new ByteArrayOutputStream();
		S3Copy copy = new S3Copy(storage, new PrintStream(log, true, StandardCharsets.UTF_8), false);
		assertEquals(new S3Copy.Result(2, 0, 0), new S3Copy(storage, new PrintStream(log, true, StandardCharsets.UTF_8), true).toS3(files),
				"dry run");
		assertFalse(storage.exists("2026/11", "261101000000_a.txt"), "nothing written by the dry run");
		assertEquals(new S3Copy.Result(2, 0, 0), copy.toS3(files));
		assertEquals(new S3Copy.Result(0, 2, 0), copy.toS3(files), "again: the same sizes are skipped");
		assertTrue(storage.exists("2026/11", "261101000001_b.bin"));
		assertEquals("a", new String(read(storage.open("2026/11", "261101000000_a.txt")), StandardCharsets.UTF_8));

		Path back = tmp.resolve("back");
		assertEquals(new S3Copy.Result(2, 0, 0), copy.toLocal(back));
		assertEquals("a", Files.readString(back.resolve("2026/11/261101000000_a.txt")));
		assertEquals(100_000, Files.size(back.resolve("2026/11/261101000001_b.bin")));
		assertEquals(new S3Copy.Result(0, 2, 0), copy.toLocal(back));
	}
}
