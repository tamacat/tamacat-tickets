/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.storage.s3;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.stream.Stream;

import org.tamacat.tickets.config.AppConfig;

/**
 * Copies the attachments between a local files directory (Redmine's {@code files/}) and the bucket
 * of the s3 storage, with the same names (DESIGN.md 5.6, OPERATIONS.md):
 *
 * <pre>
 * S3Copy to-s3 /path/to/files [--dry-run]     every file to &lt;prefix&gt;/YYYY/MM/name
 * S3Copy to-local /path/to/files [--dry-run]  every object under the prefix back to the directory
 * S3Copy create-bucket                         the bucket, in the region of the settings
 * </pre>
 *
 * A file that is already there with the same size is skipped, so the copy can be run again
 * (before the switch, then once more while both applications are stopped). The settings are the
 * application's ({@code TTKT_ATTACHMENT_S3_*}, {@code TTKT_CONFIG}). Exit code 1 when a file failed.
 */
public final class S3Copy {

	record Result(int copied, int skipped, int failed) {
	}

	private final S3AttachmentStorage storage;
	private final PrintStream out;
	private final boolean dryRun;

	S3Copy(S3AttachmentStorage storage, PrintStream out, boolean dryRun) {
		this.storage = storage;
		this.out = out;
		this.dryRun = dryRun;
	}

	public static void main(String[] args) throws IOException {
		List<String> a = new ArrayList<>(List.of(args));
		boolean dryRun = a.remove("--dry-run");
		if (a.equals(List.of("create-bucket"))) {
			new S3AttachmentStorage(S3AttachmentStorage.Options.of(AppConfig.load()), Clock.systemUTC()).client().createBucket();
			System.out.println("bucket ready");
			return;
		}
		if (a.size() != 2 || !(a.get(0).equals("to-s3") || a.get(0).equals("to-local"))) {
			System.err.println("usage: S3Copy to-s3|to-local <files directory> [--dry-run] | S3Copy create-bucket");
			System.exit(2);
			return;
		}
		S3AttachmentStorage storage = new S3AttachmentStorage(S3AttachmentStorage.Options.of(AppConfig.load()), Clock.systemUTC());
		S3Copy copy = new S3Copy(storage, System.out, dryRun);
		Path dir = Path.of(a.get(1)).toAbsolutePath().normalize();
		Result r = a.get(0).equals("to-s3") ? copy.toS3(dir) : copy.toLocal(dir);
		System.out.printf("%s: %d copied, %d skipped (same size), %d failed%s%n", a.get(0), r.copied(), r.skipped(), r.failed(),
				dryRun ? " (dry run: nothing written)" : "");
		System.exit(r.failed() == 0 ? 0 : 1);
	}

	/** Every regular file below {@code dir} (not the hidden ones) to its key. */
	Result toS3(Path dir) throws IOException {
		int copied = 0, skipped = 0, failed = 0;
		List<Path> files;
		try (Stream<Path> s = Files.walk(dir)) {
			files = s.filter(Files::isRegularFile).filter(p -> !dir.relativize(p).toString().replace('\\', '/').matches("(.*/)?\\..*"))
					.sorted().toList();
		}
		S3Client client = storage.client();
		for (Path f : files) {
			String rel = dir.relativize(f).toString().replace('\\', '/');
			int slash = rel.lastIndexOf('/');
			try {
				String key = storage.key(slash < 0 ? "" : rel.substring(0, slash), rel.substring(slash + 1));
				long size = Files.size(f);
				OptionalLong there = client.head(key);
				if (there.isPresent() && there.getAsLong() == size) {
					skipped++;
					continue;
				}
				out.println((dryRun ? "would copy " : "copy ") + rel + " -> " + key);
				if (!dryRun) {
					client.put(key, f, sha256(f), false);
				}
				copied++;
			} catch (IOException | RuntimeException e) {
				out.println("FAILED " + rel + ": " + e.getMessage());
				failed++;
			}
		}
		return new Result(copied, skipped, failed);
	}

	/** Every object under the prefix to {@code dir} (the key without the prefix as the path). */
	Result toLocal(Path dir) throws IOException {
		int copied = 0, skipped = 0, failed = 0;
		String prefix = storage.options().prefix();
		S3Client client = storage.client();
		for (S3Client.S3Object o : client.list(prefix.isEmpty() ? "" : prefix + "/")) {
			String rel = prefix.isEmpty() ? o.key() : o.key().substring(prefix.length() + 1);
			if (rel.isEmpty() || rel.startsWith(".") || rel.contains("/.")) {
				continue; // the write test's objects and other hidden ones
			}
			try {
				Path target = dir.resolve(rel).normalize();
				if (!target.startsWith(dir)) {
					throw new IOException("outside the directory");
				}
				if (Files.isRegularFile(target) && Files.size(target) == o.size()) {
					skipped++;
					continue;
				}
				out.println((dryRun ? "would copy " : "copy ") + o.key() + " -> " + rel);
				if (!dryRun) {
					Files.createDirectories(target.getParent());
					Path tmp = target.resolveSibling(target.getFileName() + ".part");
					try (InputStream in = client.get(o.key())) {
						Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
					}
					Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
				}
				copied++;
			} catch (IOException | RuntimeException e) {
				out.println("FAILED " + o.key() + ": " + e.getMessage());
				failed++;
			}
		}
		return new Result(copied, skipped, failed);
	}

	private static String sha256(Path f) throws IOException {
		java.security.MessageDigest sha;
		try {
			sha = java.security.MessageDigest.getInstance("SHA-256");
		} catch (java.security.NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
		try (InputStream in = Files.newInputStream(f)) {
			byte[] buf = new byte[8192];
			int n;
			while ((n = in.read(buf)) > 0) {
				sha.update(buf, 0, n);
			}
		}
		return java.util.HexFormat.of().formatHex(sha.digest());
	}
}
