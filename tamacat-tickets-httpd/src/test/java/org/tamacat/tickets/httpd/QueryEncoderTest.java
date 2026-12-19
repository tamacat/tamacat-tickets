/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.httpd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.net.URI;

import org.junit.jupiter.api.Test;
import org.tamacat.httpcore4.HttpEntityEnclosingRequest;
import org.tamacat.httpcore4.HttpRequest;
import org.tamacat.httpcore4.HttpVersion;
import org.tamacat.httpcore4.entity.StringEntity;
import org.tamacat.httpcore4.message.BasicHttpEntityEnclosingRequest;
import org.tamacat.httpcore4.message.BasicHttpRequest;

class QueryEncoderTest {

	private static String encode(String uri) {
		return QueryEncoder.encodeQuery(uri);
	}

	@Test
	void queriesRedmineAccepts() {
		assertEquals("/issues?f%5B%5D=status_id&op%5Bstatus_id%5D=o", encode("/issues?f[]=status_id&op[status_id]=o"));
		assertEquals("/issues?tracker_id=1%7C2", encode("/issues?tracker_id=1|2"));
		assertEquals("/issues?created_on=%3E%3C2026-12-01%7C2026-12-07", encode("/issues?created_on=><2026-12-01|2026-12-07"));
	}

	@Test
	void everyEncodedCharacterIsThenAValidUri() {
		String uri = encode("/a?x=\"<>[\\]^`{|}");
		assertEquals("/a?x=%22%3C%3E%5B%5C%5D%5E%60%7B%7C%7D", uri);
		assertEquals("x=\"<>[\\]^`{|}", URI.create(uri).getQuery());
	}

	@Test
	void theRestIsUnchanged() {
		for (String uri : new String[] { "/issues", "/issues?", "/issues?f%5B%5D=a&q=a+b%20c", "/issues?q=100%", "/issues?q=%zz",
				"/a[b]|c", "/a\\..\\b?x=1", "/issues?back_url=/a?b=c", "/issues?q=\u0001\u00e3", "*" }) {
			assertEquals(uri, encode(uri));
		}
		assertEquals("/a[b]?c%5B%5D=1", encode("/a[b]?c[]=1")); // the path stays
	}

	@Test
	void requestWithoutSuchCharactersIsPassedOnAsItIs() {
		HttpRequest request = new BasicHttpRequest("GET", "/issues?f%5B%5D=a");
		assertSame(request, QueryEncoder.encodeQuery(request));
	}

	@Test
	void copyKeepsMethodVersionHeadersAndBody() throws Exception {
		BasicHttpEntityEnclosingRequest request = new BasicHttpEntityEnclosingRequest("PUT", "/issues?ids[]=1", HttpVersion.HTTP_1_0);
		request.addHeader("Host", "localhost:8080");
		request.addHeader("X-Forwarded-For", "192.0.2.1");
		request.addHeader("X-Forwarded-For", "192.0.2.2");
		request.setEntity(new StringEntity("{}", "UTF-8"));
		HttpRequest copy = QueryEncoder.encodeQuery(request);
		assertEquals("PUT /issues?ids%5B%5D=1 HTTP/1.0", copy.getRequestLine().toString());
		assertEquals(3, copy.getAllHeaders().length);
		assertEquals("localhost:8080", copy.getFirstHeader("Host").getValue());
		assertEquals(2, copy.getHeaders("X-Forwarded-For").length);
		assertSame(request.getEntity(), assertInstanceOf(HttpEntityEnclosingRequest.class, copy).getEntity());
	}
}
