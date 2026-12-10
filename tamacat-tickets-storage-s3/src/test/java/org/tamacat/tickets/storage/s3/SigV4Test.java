/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.storage.s3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** The examples of the S3 documentation ("Signature Calculations for the Authorization Header", "Query String Authentication"). */
class SigV4Test {

	private static final SigV4 SIGNER = new SigV4(new SigV4.Credentials("AKIAIOSFODNN7EXAMPLE",
			"wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY", null), "us-east-1");
	private static final Instant NOW = Instant.parse("2013-05-24T00:00:00Z");

	@Test
	void getObject() {
		Map<String, String> h = new LinkedHashMap<>();
		h.put("Host", "examplebucket.s3.amazonaws.com");
		h.put("Range", "bytes=0-9");
		h.put("x-amz-content-sha256", SigV4.EMPTY_SHA256);
		h.put("x-amz-date", "20130524T000000Z");
		assertEquals("AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request,"
				+ "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date,"
				+ "Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41",
				SIGNER.authorization("GET", URI.create("https://examplebucket.s3.amazonaws.com/test.txt"), h, SigV4.EMPTY_SHA256, NOW));
	}

	@Test
	void putObject() {
		Map<String, String> h = new LinkedHashMap<>();
		h.put("Host", "examplebucket.s3.amazonaws.com");
		h.put("Date", "Fri, 24 May 2013 00:00:00 GMT");
		h.put("x-amz-date", "20130524T000000Z");
		h.put("x-amz-storage-class", "REDUCED_REDUNDANCY");
		String payload = "44ce7dd67c959e0d3524ffac1771dfbba87d2b6b4b4e99e42034a8b803f8b072"; // "Welcome to Amazon S3."
		h.put("x-amz-content-sha256", payload);
		assertEquals("AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request,"
				+ "SignedHeaders=date;host;x-amz-content-sha256;x-amz-date;x-amz-storage-class,"
				+ "Signature=98ad721746da40c64f1a55b78f14c238d841ea1380cd77a1b5971af0ece108bd",
				SIGNER.authorization("PUT", URI.create("https://examplebucket.s3.amazonaws.com/test%24file.text"), h, payload, NOW));
	}

	@Test
	void listObjects() {
		Map<String, String> h = new LinkedHashMap<>();
		h.put("Host", "examplebucket.s3.amazonaws.com");
		h.put("x-amz-content-sha256", SigV4.EMPTY_SHA256);
		h.put("x-amz-date", "20130524T000000Z");
		assertEquals("AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request,"
				+ "SignedHeaders=host;x-amz-content-sha256;x-amz-date,"
				+ "Signature=34b48302e7b5fa45bde8084f4b7868a86f0a534bc59db6670ed5711ef69dc6f7",
				SIGNER.authorization("GET", URI.create("https://examplebucket.s3.amazonaws.com/?max-keys=2&prefix=J"), h, SigV4.EMPTY_SHA256,
						NOW));
	}

	@Test
	void presignedUrl() {
		URI u = SIGNER.presign("GET", URI.create("https://examplebucket.s3.amazonaws.com/test.txt"), 86400, NOW);
		assertTrue(u.toString().endsWith("&X-Amz-Signature=aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404"),
				u.toString());
		assertTrue(u.toString().startsWith("https://examplebucket.s3.amazonaws.com/test.txt?X-Amz-Algorithm=AWS4-HMAC-SHA256"
				+ "&X-Amz-Credential=AKIAIOSFODNN7EXAMPLE%2F20130524%2Fus-east-1%2Fs3%2Faws4_request&X-Amz-Date=20130524T000000Z"
				+ "&X-Amz-Expires=86400&X-Amz-SignedHeaders=host"), u.toString());
	}

	@Test
	void encoding() {
		assertEquals("a%20b/%E6%97%A5~_.-", SigV4.encode("a b/日~_.-", false));
		assertEquals("a%2Fb", SigV4.encode("a/b", true));
		assertEquals("a=1&b=x%20y&c=", SigV4.canonicalQuery("c&b=x+y&a=1".replace("+", "%20")));
		assertEquals("example.com:9000", SigV4.host(URI.create("http://example.com:9000/b")));
		assertEquals("example.com", SigV4.host(URI.create("https://example.com:443/b")));
	}
}
