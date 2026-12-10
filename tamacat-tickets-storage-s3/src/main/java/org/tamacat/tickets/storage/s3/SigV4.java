/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.storage.s3;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * AWS Signature Version 4 for S3 (the "s3" service): the {@code Authorization} header of a request
 * and presigned URLs. S3 encodes the path once (no double encoding, "/" kept).
 */
final class SigV4 {

	static final String EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
	static final String UNSIGNED_PAYLOAD = "UNSIGNED-PAYLOAD";
	private static final String ALGORITHM = "AWS4-HMAC-SHA256";
	private static final String SERVICE = "s3";
	static final DateTimeFormatter AMZ_DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
	private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

	/** The access key, the secret and the session token (null without one). */
	record Credentials(String accessKeyId, String secretAccessKey, String sessionToken) {
		Credentials {
			Objects.requireNonNull(accessKeyId, "accessKeyId");
			Objects.requireNonNull(secretAccessKey, "secretAccessKey");
		}

		@Override
		public String toString() {
			return "Credentials[" + accessKeyId + "]"; // never the secret
		}
	}

	private final Credentials credentials;
	private final String region;

	SigV4(Credentials credentials, String region) {
		this.credentials = Objects.requireNonNull(credentials, "credentials");
		this.region = Objects.requireNonNull(region, "region");
	}

	/**
	 * The {@code Authorization} header for a request whose signed headers are {@code headers}
	 * (names in any case; {@code host}, {@code x-amz-date} and {@code x-amz-content-sha256} among them).
	 */
	String authorization(String method, URI uri, Map<String, String> headers, String payloadHash, Instant now) {
		TreeMap<String, String> canonical = new TreeMap<>();
		headers.forEach((k, v) -> canonical.put(k.toLowerCase(Locale.ROOT), v.strip().replaceAll("\\s+", " ")));
		String signedHeaders = String.join(";", canonical.keySet());
		String request = method + "\n" + canonicalPath(uri) + "\n" + canonicalQuery(uri.getRawQuery()) + "\n"
				+ canonical.entrySet().stream().map(e -> e.getKey() + ":" + e.getValue() + "\n").collect(Collectors.joining()) + "\n"
				+ signedHeaders + "\n" + payloadHash;
		String scope = DATE.format(now) + "/" + region + "/" + SERVICE + "/aws4_request";
		return ALGORITHM + " Credential=" + credentials.accessKeyId() + "/" + scope + ",SignedHeaders=" + signedHeaders + ",Signature="
				+ signature(request, now, scope);
	}

	/**
	 * A presigned URL ({@code X-Amz-*} query parameters, only {@code host} signed, unsigned payload)
	 * valid for {@code expiresSeconds}. {@code query}: further parameters, already in the URI's form
	 * ("response-content-type=..."), or empty.
	 */
	URI presign(String method, URI uri, long expiresSeconds, Instant now) {
		String scope = DATE.format(now) + "/" + region + "/" + SERVICE + "/aws4_request";
		TreeMap<String, String> q = new TreeMap<>();
		if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) {
			for (String p : uri.getRawQuery().split("&")) {
				int eq = p.indexOf('=');
				q.put(eq < 0 ? p : p.substring(0, eq), eq < 0 ? "" : p.substring(eq + 1));
			}
		}
		q.put("X-Amz-Algorithm", ALGORITHM);
		q.put("X-Amz-Credential", encode(credentials.accessKeyId() + "/" + scope, true));
		q.put("X-Amz-Date", AMZ_DATE.format(now));
		q.put("X-Amz-Expires", String.valueOf(expiresSeconds));
		if (credentials.sessionToken() != null) {
			q.put("X-Amz-Security-Token", encode(credentials.sessionToken(), true));
		}
		q.put("X-Amz-SignedHeaders", "host");
		String query = q.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining("&"));
		String request = method + "\n" + canonicalPath(uri) + "\n" + canonicalQuery(query) + "\nhost:" + host(uri) + "\n\nhost\n"
				+ UNSIGNED_PAYLOAD;
		String signature = signature(request, now, scope);
		return URI.create(uri.getScheme() + "://" + uri.getRawAuthority() + uri.getRawPath() + "?" + query + "&X-Amz-Signature=" + signature);
	}

	/** The {@code Host} header of a URI: the port only when it is not the scheme's default. */
	static String host(URI uri) {
		int port = uri.getPort();
		boolean dflt = port == -1 || (port == 80 && "http".equals(uri.getScheme())) || (port == 443 && "https".equals(uri.getScheme()));
		return dflt ? uri.getHost() : uri.getHost() + ":" + port;
	}

	private String signature(String canonicalRequest, Instant now, String scope) {
		String toSign = ALGORITHM + "\n" + AMZ_DATE.format(now) + "\n" + scope + "\n" + sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8));
		byte[] key = hmac(("AWS4" + credentials.secretAccessKey()).getBytes(StandardCharsets.UTF_8), DATE.format(now));
		key = hmac(key, region);
		key = hmac(key, SERVICE);
		key = hmac(key, "aws4_request");
		return HexFormat.of().formatHex(hmac(key, toSign));
	}

	/** The path as sent (already encoded once by {@link #encode}); "/" when empty. */
	private static String canonicalPath(URI uri) {
		String p = uri.getRawPath();
		return p == null || p.isEmpty() ? "/" : p;
	}

	/** The query parameters sorted by name (then value), each name and value encoded as SigV4 wants. */
	static String canonicalQuery(String rawQuery) {
		if (rawQuery == null || rawQuery.isEmpty()) {
			return "";
		}
		TreeMap<String, java.util.List<String>> params = new TreeMap<>();
		for (String p : rawQuery.split("&")) {
			int eq = p.indexOf('=');
			String k = reencode(eq < 0 ? p : p.substring(0, eq));
			String v = reencode(eq < 0 ? "" : p.substring(eq + 1));
			params.computeIfAbsent(k, x -> new java.util.ArrayList<>()).add(v);
		}
		return params.entrySet().stream().flatMap(e -> e.getValue().stream().sorted().map(v -> e.getKey() + "=" + v))
				.collect(Collectors.joining("&"));
	}

	/** Decodes a query component and encodes it again in SigV4's form (spaces as %20, "/" encoded). */
	private static String reencode(String s) {
		return encode(java.net.URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8), true);
	}

	/** RFC 3986 encoding of everything but the unreserved characters (and "/" unless {@code slash}). */
	static String encode(String s, boolean slash) {
		StringBuilder b = new StringBuilder();
		for (byte x : s.getBytes(StandardCharsets.UTF_8)) {
			char c = (char) (x & 0xff);
			if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == '~'
					|| (c == '/' && !slash)) {
				b.append(c);
			} else {
				b.append('%').append(String.format("%02X", x & 0xff));
			}
		}
		return b.toString();
	}

	static String sha256Hex(byte[] data) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	private static byte[] hmac(byte[] key, String data) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(key, "HmacSHA256"));
			return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}
}
