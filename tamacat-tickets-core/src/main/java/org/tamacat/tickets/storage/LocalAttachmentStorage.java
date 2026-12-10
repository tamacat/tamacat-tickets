/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.storage;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.tamacat.tickets.config.AppConfig;

/**
 * Files on a local file system, in Redmine's layout ({@code Attachment.create_diskfile}): the
 * directory is {@code YYYY/MM}; the name is {@code yyMMddHHmmss_} and the original name when it
 * is ASCII ({@code [a-zA-Z0-9_.-]}, 50 characters at most), else the MD5 hex of the name plus the
 * extension. An existing name moves the time stamp on by one ({@code String#succ}).
 * The root is {@code attachment.local.path} ({@code TTKT_ATTACHMENT_LOCAL_PATH}, default "files").
 */
public final class LocalAttachmentStorage implements AttachmentStorage {

	/** The "local" provider. */
	public static final class Provider implements AttachmentStorageProvider {
		@Override
		public String id() {
			return "local";
		}

		@Override
		public AttachmentStorage create(AppConfig config) {
			return new LocalAttachmentStorage(Path.of(config.get("attachment.local.path", "files")));
		}
	}

	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyMMddHHmmss");
	private static final DateTimeFormatter DIR = DateTimeFormatter.ofPattern("yyyy/MM");
	private static final Pattern ASCII = Pattern.compile("^[a-zA-Z0-9_.-]*$");
	private static final Pattern EXT = Pattern.compile("(\\.[a-zA-Z0-9]+)$");
	private static final int MAX_NAME = 50;

	private final Path root;

	public LocalAttachmentStorage(Path root) {
		this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
	}

	@Override
	public String id() {
		return "local";
	}

	/** The part of the disk file name after the time stamp (also the object keys of other storages). */
	public static String asciiName(String filename) {
		if (ASCII.matcher(filename).matches() && filename.length() <= MAX_NAME) {
			return filename;
		}
		String ascii = md5(filename);
		Matcher m = EXT.matcher(filename);
		if (m.find() && ascii.length() + m.group(1).length() <= MAX_NAME) {
			ascii += m.group(1);
		}
		return ascii;
	}

	@Override
	public StoredFile store(String filename, LocalDateTime localNow, InputStream in) throws IOException {
		String dir = localNow.format(DIR);
		Path path = resolve(dir, null);
		Files.createDirectories(path);
		String stamp = localNow.format(STAMP);
		String ascii = asciiName(filename);
		while (true) {
			String name = stamp + "_" + ascii;
			Path file = path.resolve(name);
			try (OutputStream out = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
				MessageDigest sha = sha256();
				byte[] buf = new byte[8192];
				long size = 0;
				int n;
				while ((n = in.read(buf)) > 0) {
					out.write(buf, 0, n);
					sha.update(buf, 0, n);
					size += n;
				}
				return new StoredFile(dir, name, size, HexFormat.of().formatHex(sha.digest()));
			} catch (FileAlreadyExistsException e) {
				stamp = succ(stamp);
			}
		}
	}

	/** Ruby's {@code String#succ} for digits ("261128235959" to "261128235960"). */
	public static String succ(String digits) {
		String next = new BigInteger(digits).add(BigInteger.ONE).toString();
		return next.length() < digits.length() ? "0".repeat(digits.length() - next.length()) + next : next;
	}

	@Override
	public InputStream open(String diskDirectory, String diskFilename) throws IOException {
		return Files.newInputStream(resolve(diskDirectory, diskFilename));
	}

	@Override
	public void delete(String diskDirectory, String diskFilename) throws IOException {
		Files.deleteIfExists(resolve(diskDirectory, diskFilename));
	}

	/** Redmine's "attachments directory is writable" check: a temporary file created and removed. */
	@Override
	public Status status() {
		try {
			Files.createDirectories(root);
			Path probe = Files.createTempFile(root, ".ttkt-probe", ".tmp");
			Files.delete(probe);
			return new Status(root.toString(), true, null);
		} catch (IOException | SecurityException e) {
			return new Status(root.toString(), false, e.getClass().getSimpleName() + ": " + e.getMessage());
		}
	}

	@Override
	public boolean exists(String diskDirectory, String diskFilename) {
		try {
			return Files.isReadable(resolve(diskDirectory, diskFilename));
		} catch (IOException e) {
			return false;
		}
	}

	/** A path under the root; names from the database must not leave it. */
	private Path resolve(String diskDirectory, String diskFilename) throws IOException {
		Path p = diskDirectory == null || diskDirectory.isEmpty() ? root : root.resolve(diskDirectory);
		if (diskFilename != null) {
			p = p.resolve(diskFilename);
		}
		p = p.normalize();
		if (!p.startsWith(root)) {
			throw new IOException("path outside the attachment directory");
		}
		return p;
	}

	private static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static String md5(String s) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
