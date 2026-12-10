/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.storage.s3;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.storage.AttachmentStorage;
import org.tamacat.tickets.storage.AttachmentStorageProvider;
import org.tamacat.tickets.storage.LocalAttachmentStorage;
import org.tamacat.tickets.storage.StoredFile;

/**
 * Attachments in an S3-compatible bucket (DESIGN.md 5.6). The object key is
 * {@code <prefix>/<disk_directory>/<disk_filename>} with the names of the local storage (Redmine's
 * layout), so a copy of the files directory to the bucket, or back, is all a move needs.
 * <p>
 * A new file is written to a temporary file first (its SHA-256 is signed and stored in
 * {@code attachments.digest}), then put with {@code If-None-Match: *}: a name in use moves the
 * time stamp on, as the local storage does.
 */
public final class S3AttachmentStorage implements AttachmentStorage {

	private static final Logger LOG = LoggerFactory.getLogger(S3AttachmentStorage.class);
	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyMMddHHmmss");
	private static final DateTimeFormatter DIR = DateTimeFormatter.ofPattern("yyyy/MM");

	/**
	 * The "s3" provider. Settings ({@code TTKT_ATTACHMENT_S3_*}):
	 * <ul>
	 * <li>{@code attachment.s3.bucket} (required), {@code attachment.s3.prefix} (none)</li>
	 * <li>{@code attachment.s3.region} ({@code us-east-1}), {@code attachment.s3.endpoint}
	 * ({@code https://s3.<region>.amazonaws.com}), {@code attachment.s3.path-style} (false; true
	 * for MinIO and most other servers)</li>
	 * <li>{@code attachment.s3.access-key-id}, {@code attachment.s3.secret-access-key(.file)},
	 * {@code attachment.s3.session-token(.file)}; without them {@code AWS_ACCESS_KEY_ID},
	 * {@code AWS_SECRET_ACCESS_KEY}, {@code AWS_SESSION_TOKEN}</li>
	 * <li>{@code attachment.s3.presigned-download} (false): downloads redirect to a presigned URL
	 * valid for {@code attachment.s3.presigned-ttl} seconds (300) on
	 * {@code attachment.s3.presigned-endpoint} (the endpoint)</li>
	 * <li>{@code attachment.s3.timeout} (60 seconds)</li>
	 * </ul>
	 */
	public static final class Provider implements AttachmentStorageProvider {
		@Override
		public String id() {
			return "s3";
		}

		@Override
		public AttachmentStorage create(AppConfig config) {
			return new S3AttachmentStorage(Options.of(config), Clock.systemUTC());
		}
	}

	/** The settings of the storage. */
	record Options(S3Client.Settings settings, String prefix, boolean presignedDownload, Duration presignedTtl, URI presignedEndpoint,
			Duration timeout) {

		static Options of(AppConfig config) {
			String region = config.get("attachment.s3.region", "us-east-1");
			URI endpoint = URI.create(config.get("attachment.s3.endpoint", "https://s3." + region + ".amazonaws.com"));
			String keyId = config.get("attachment.s3.access-key-id").orElseGet(() -> System.getenv("AWS_ACCESS_KEY_ID"));
			String secret = config.secret("attachment.s3.secret-access-key").orElseGet(() -> System.getenv("AWS_SECRET_ACCESS_KEY"));
			String token = config.secret("attachment.s3.session-token").orElseGet(() -> System.getenv("AWS_SESSION_TOKEN"));
			if (keyId == null || keyId.isBlank() || secret == null || secret.isBlank()) {
				throw new IllegalStateException("Missing configuration: attachment.s3.access-key-id and attachment.s3.secret-access-key"
						+ " (env TTKT_ATTACHMENT_S3_ACCESS_KEY_ID, TTKT_ATTACHMENT_S3_SECRET_ACCESS_KEY(_FILE))");
			}
			S3Client.Settings settings = new S3Client.Settings(endpoint, region, config.required("attachment.s3.bucket"),
					config.getBoolean("attachment.s3.path-style", false), new SigV4.Credentials(keyId.strip(), secret.strip(),
							token == null || token.isBlank() ? null : token.strip()));
			String prefix = config.get("attachment.s3.prefix", "").replaceAll("^/+|/+$", "");
			return new Options(settings, prefix, config.getBoolean("attachment.s3.presigned-download", false),
					Duration.ofSeconds(config.getInt("attachment.s3.presigned-ttl", 300)),
					URI.create(config.get("attachment.s3.presigned-endpoint", endpoint.toString())),
					Duration.ofSeconds(config.getInt("attachment.s3.timeout", 60)));
		}
	}

	private final Options options;
	private final S3Client client;

	S3AttachmentStorage(Options options, Clock clock) {
		this.options = Objects.requireNonNull(options, "options");
		this.client = new S3Client(options.settings(), clock, options.timeout());
	}

	@Override
	public String id() {
		return "s3";
	}

	/** The object key of a file: {@code <prefix>/<directory>/<name>} (no empty parts). */
	String key(String diskDirectory, String diskFilename) throws IOException {
		StringBuilder k = new StringBuilder(options.prefix());
		for (String part : new String[] { diskDirectory, diskFilename }) {
			if (part == null || part.isEmpty()) {
				continue;
			}
			// names from the database: no way out of the prefix
			for (String seg : part.split("/")) {
				if (seg.isEmpty() || seg.equals(".") || seg.equals("..")) {
					throw new IOException("invalid attachment path: " + diskDirectory + "/" + diskFilename);
				}
			}
			if (!k.isEmpty()) {
				k.append('/');
			}
			k.append(part);
		}
		return k.toString();
	}

	@Override
	public StoredFile store(String filename, LocalDateTime localNow, InputStream in) throws IOException {
		Path tmp = Files.createTempFile("ttkt-upload", ".tmp");
		try {
			MessageDigest sha = sha256();
			long size = 0;
			try (OutputStream out = Files.newOutputStream(tmp)) {
				byte[] buf = new byte[8192];
				int n;
				while ((n = in.read(buf)) > 0) {
					out.write(buf, 0, n);
					sha.update(buf, 0, n);
					size += n;
				}
			}
			String digest = HexFormat.of().formatHex(sha.digest());
			String dir = localNow.format(DIR);
			String stamp = localNow.format(STAMP);
			String ascii = LocalAttachmentStorage.asciiName(filename);
			for (int attempt = 0; attempt < 100; attempt++) {
				String name = stamp + "_" + ascii;
				String key = key(dir, name);
				// HEAD first: not every S3-compatible server refuses an existing key with If-None-Match
				if (client.head(key).isEmpty() && client.put(key, tmp, digest, true)) {
					return new StoredFile(dir, name, size, digest);
				}
				stamp = LocalAttachmentStorage.succ(stamp);
			}
			throw new IOException("no free name for " + filename + " in " + dir);
		} finally {
			Files.deleteIfExists(tmp);
		}
	}

	@Override
	public InputStream open(String diskDirectory, String diskFilename) throws IOException {
		return client.get(key(diskDirectory, diskFilename));
	}

	@Override
	public void delete(String diskDirectory, String diskFilename) throws IOException {
		client.delete(key(diskDirectory, diskFilename));
	}

	@Override
	public boolean exists(String diskDirectory, String diskFilename) {
		try {
			return client.head(key(diskDirectory, diskFilename)).isPresent();
		} catch (IOException e) {
			LOG.warn("Cannot check {}/{}: {}", diskDirectory, diskFilename, e.getMessage());
			return false;
		}
	}

	/** {@code s3://bucket/prefix (endpoint)}, writable when a small object can be put and deleted. */
	@Override
	public Status status() {
		S3Client.Settings s = options.settings();
		String location = "s3://" + s.bucket() + (options.prefix().isEmpty() ? "" : "/" + options.prefix()) + " (" + s.endpoint() + ")";
		try {
			String probe = key(".ttkt-probe", UUID.randomUUID() + ".tmp");
			client.put(probe, "probe".getBytes(StandardCharsets.US_ASCII));
			client.delete(probe);
			return new Status(location, true, null);
		} catch (IOException | RuntimeException e) {
			return new Status(location, false, e.getClass().getSimpleName() + ": " + e.getMessage());
		}
	}

	@Override
	public Optional<URI> presignedDownload(String diskDirectory, String diskFilename, String contentType, String contentDisposition) {
		if (!options.presignedDownload()) {
			return Optional.empty();
		}
		try {
			String query = "response-content-disposition=" + SigV4.encode(contentDisposition, true) + "&response-content-type="
					+ SigV4.encode(contentType, true);
			return Optional.of(client.presignGet(options.presignedEndpoint(), key(diskDirectory, diskFilename), query, options.presignedTtl()));
		} catch (IOException e) {
			LOG.warn("Cannot presign {}/{}: {}", diskDirectory, diskFilename, e.getMessage());
			return Optional.empty();
		}
	}

	S3Client client() {
		return client;
	}

	Options options() {
		return options;
	}

	private static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
