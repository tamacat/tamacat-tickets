/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.storage.s3;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * The few S3 operations the attachments need (PutObject, GetObject, HeadObject, DeleteObject,
 * ListObjectsV2) with {@code HttpURLConnection} (java.base: the jlink runtime of tamacat-httpd 1.7
 * has no java.net.http), signed with Signature Version 4. Keys are the object
 * keys within the bucket; virtual-hosted style ({@code bucket.endpoint}) or path style
 * ({@code endpoint/bucket}, MinIO and most other S3-compatible servers).
 */
final class S3Client {

	/** The settings: endpoint (scheme, host, port), region, bucket, path style, credentials. */
	record Settings(URI endpoint, String region, String bucket, boolean pathStyle, SigV4.Credentials credentials) {
		Settings {
			Objects.requireNonNull(endpoint, "endpoint");
			Objects.requireNonNull(region, "region");
			Objects.requireNonNull(bucket, "bucket");
			Objects.requireNonNull(credentials, "credentials");
		}
	}

	/** An answer that is not a success: the status and S3's error code. */
	static final class S3Exception extends IOException {
		private static final long serialVersionUID = 1L;
		final int status;

		S3Exception(String operation, String key, int status, String body) {
			super(operation + " " + key + ": HTTP " + status + errorCode(body));
			this.status = status;
		}

		private static String errorCode(String body) {
			if (body == null) {
				return "";
			}
			java.util.regex.Matcher m = java.util.regex.Pattern.compile("<Code>([^<]*)</Code>").matcher(body);
			return m.find() ? " " + m.group(1) : "";
		}
	}

	/** One object of a listing. */
	record S3Object(String key, long size) {
	}

	private final Settings settings;
	private final SigV4 signer;
	private final Clock clock;
	private final Duration timeout;

	S3Client(Settings settings, Clock clock, Duration timeout) {
		this.settings = settings;
		this.signer = new SigV4(settings.credentials(), settings.region());
		this.clock = clock;
		this.timeout = timeout;
	}

	Settings settings() {
		return settings;
	}

	/** The URI of a key (null: the bucket) with an encoded query ("a=b&c=d") or null. */
	URI uri(URI endpoint, String key, String query) {
		String base = endpoint.getScheme() + "://";
		String path;
		if (settings.pathStyle()) {
			base += endpoint.getRawAuthority();
			path = "/" + SigV4.encode(settings.bucket(), true) + (key == null ? "/" : "/" + SigV4.encode(key, false));
		} else {
			base += settings.bucket() + "." + endpoint.getRawAuthority();
			path = key == null ? "/" : "/" + SigV4.encode(key, false);
		}
		String prefix = endpoint.getRawPath() == null || endpoint.getRawPath().equals("/") ? "" : endpoint.getRawPath().replaceAll("/+$", "");
		return URI.create(base + prefix + path + (query == null || query.isEmpty() ? "" : "?" + query));
	}

	/** One signed request, not sent yet ({@code HttpURLConnection}: the runtime image has no java.net.http). */
	private HttpURLConnection request(String method, URI uri, String payloadHash) throws IOException {
		Instant now = clock.instant();
		String date = SigV4.AMZ_DATE.format(now);
		Map<String, String> signed = new LinkedHashMap<>();
		signed.put("host", SigV4.host(uri));
		signed.put("x-amz-content-sha256", payloadHash);
		signed.put("x-amz-date", date);
		if (settings.credentials().sessionToken() != null) {
			signed.put("x-amz-security-token", settings.credentials().sessionToken());
		}
		HttpURLConnection c = (HttpURLConnection) uri.toURL().openConnection();
		c.setRequestMethod(method);
		c.setConnectTimeout(10_000);
		c.setReadTimeout((int) timeout.toMillis());
		c.setInstanceFollowRedirects(false);
		c.setUseCaches(false);
		c.setRequestProperty("Authorization", signer.authorization(method, uri, signed, payloadHash, now));
		c.setRequestProperty("x-amz-content-sha256", payloadHash);
		c.setRequestProperty("x-amz-date", date);
		if (settings.credentials().sessionToken() != null) {
			c.setRequestProperty("x-amz-security-token", settings.credentials().sessionToken());
		}
		return c;
	}

	/** The status; the error body (4 KiB at most) is read and the connection released. */
	private static String errorBody(HttpURLConnection c) {
		try (InputStream err = c.getErrorStream()) {
			return err == null ? "" : new String(err.readNBytes(4096), StandardCharsets.UTF_8);
		} catch (IOException e) {
			return "";
		}
	}

	/** Reads and closes a success body (so the connection can be reused). */
	private static byte[] body(HttpURLConnection c) throws IOException {
		try (InputStream in = c.getInputStream()) {
			return in.readAllBytes();
		}
	}

	private static void upload(HttpURLConnection c, long length, InputStream content) throws IOException {
		c.setDoOutput(true);
		c.setFixedLengthStreamingMode(length);
		c.setRequestProperty("Content-Type", "application/octet-stream");
		try (OutputStream out = c.getOutputStream(); content) {
			content.transferTo(out);
		}
	}

	/**
	 * PutObject of a file whose SHA-256 is known. {@code onlyIfAbsent}: {@code If-None-Match: *},
	 * false when the key exists (412, or 409 for a concurrent conditional write).
	 */
	boolean put(String key, Path file, String sha256Hex, boolean onlyIfAbsent) throws IOException {
		HttpURLConnection c = request("PUT", uri(settings.endpoint(), key, null), sha256Hex);
		if (onlyIfAbsent) {
			c.setRequestProperty("If-None-Match", "*");
		}
		upload(c, Files.size(file), Files.newInputStream(file));
		int status = c.getResponseCode();
		if (onlyIfAbsent && (status == 412 || status == 409)) {
			errorBody(c);
			return false;
		}
		if (status / 100 != 2) {
			throw new S3Exception("PutObject", key, status, errorBody(c));
		}
		body(c);
		return true;
	}

	/** PutObject of a few bytes (the write test). */
	void put(String key, byte[] data) throws IOException {
		HttpURLConnection c = request("PUT", uri(settings.endpoint(), key, null), SigV4.sha256Hex(data));
		upload(c, data.length, new java.io.ByteArrayInputStream(data));
		int status = c.getResponseCode();
		if (status / 100 != 2) {
			throw new S3Exception("PutObject", key, status, errorBody(c));
		}
		body(c);
	}

	/** GetObject: the content as it arrives; {@link NoSuchFileException} when there is no such key. */
	InputStream get(String key) throws IOException {
		HttpURLConnection c = request("GET", uri(settings.endpoint(), key, null), SigV4.EMPTY_SHA256);
		int status = c.getResponseCode();
		if (status == 200) {
			return c.getInputStream();
		}
		String body = errorBody(c);
		if (status == 404) {
			throw new NoSuchFileException(key);
		}
		throw new S3Exception("GetObject", key, status, body);
	}

	/** HeadObject: the size, or empty when there is no such key. */
	OptionalLong head(String key) throws IOException {
		HttpURLConnection c = request("HEAD", uri(settings.endpoint(), key, null), SigV4.EMPTY_SHA256);
		int status = c.getResponseCode();
		errorBody(c);
		if (status == 404) {
			return OptionalLong.empty();
		}
		if (status != 200) {
			throw new S3Exception("HeadObject", key, status, null);
		}
		return OptionalLong.of(c.getContentLengthLong());
	}

	/** DeleteObject (no error for a missing key, as S3). */
	void delete(String key) throws IOException {
		HttpURLConnection c = request("DELETE", uri(settings.endpoint(), key, null), SigV4.EMPTY_SHA256);
		int status = c.getResponseCode();
		if (status / 100 != 2 && status != 404) {
			throw new S3Exception("DeleteObject", key, status, errorBody(c));
		}
		if (status / 100 == 2) {
			body(c);
		} else {
			errorBody(c);
		}
	}

	/** ListObjectsV2 of every key under {@code prefix} (all the pages). */
	List<S3Object> list(String prefix) throws IOException {
		List<S3Object> objects = new ArrayList<>();
		String token = null;
		do {
			StringBuilder q = new StringBuilder("list-type=2");
			if (token != null) {
				q.append("&continuation-token=").append(SigV4.encode(token, true));
			}
			if (prefix != null && !prefix.isEmpty()) {
				q.append("&prefix=").append(SigV4.encode(prefix, true));
			}
			HttpURLConnection c = request("GET", uri(settings.endpoint(), null, q.toString()), SigV4.EMPTY_SHA256);
			int status = c.getResponseCode();
			if (status != 200) {
				throw new S3Exception("ListObjectsV2", prefix, status, errorBody(c));
			}
			Document doc = parse(body(c));
			NodeList contents = doc.getElementsByTagName("Contents");
			for (int i = 0; i < contents.getLength(); i++) {
				Element e = (Element) contents.item(i);
				objects.add(new S3Object(text(e, "Key"), Long.parseLong(text(e, "Size"))));
			}
			token = "true".equals(text(doc.getDocumentElement(), "IsTruncated")) ? text(doc.getDocumentElement(), "NextContinuationToken")
					: null;
		} while (token != null && !token.isEmpty());
		return objects;
	}

	/** CreateBucket in the client's region (for tests and first set-ups); an existing bucket of the same owner is fine. */
	void createBucket() throws IOException {
		byte[] body = settings.region().equals("us-east-1") ? new byte[0]
				: ("<CreateBucketConfiguration xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\"><LocationConstraint>" + settings.region()
						+ "</LocationConstraint></CreateBucketConfiguration>").getBytes(StandardCharsets.UTF_8);
		HttpURLConnection c = request("PUT", uri(settings.endpoint(), null, null), SigV4.sha256Hex(body));
		upload(c, body.length, new java.io.ByteArrayInputStream(body));
		int status = c.getResponseCode();
		if (status / 100 == 2) {
			body(c);
			return;
		}
		String err = errorBody(c);
		if (!err.contains("BucketAlreadyOwnedByYou")) {
			throw new S3Exception("CreateBucket", settings.bucket(), status, err);
		}
	}

	/** A presigned GET of a key, on {@code endpoint} (the address the browsers reach). */
	URI presignGet(URI endpoint, String key, String query, Duration ttl) {
		return signer.presign("GET", uri(endpoint, key, query), ttl.toSeconds(), clock.instant());
	}

	private static String text(Element e, String tag) {
		NodeList l = e.getElementsByTagName(tag);
		return l.getLength() == 0 ? null : l.item(0).getTextContent();
	}

	/** XML without DTDs or external entities. */
	private static Document parse(byte[] xml) throws IOException {
		try {
			DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
			f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			f.setXIncludeAware(false);
			f.setExpandEntityReferences(false);
			return f.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(xml));
		} catch (javax.xml.parsers.ParserConfigurationException | org.xml.sax.SAXException e) {
			throw new IOException("invalid ListObjectsV2 answer", e);
		}
	}
}
