/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.httpd;

import java.util.HexFormat;

import org.tamacat.httpcore4.HttpEntityEnclosingRequest;
import org.tamacat.httpcore4.HttpRequest;
import org.tamacat.httpcore4.RequestLine;
import org.tamacat.httpcore4.message.BasicHttpEntityEnclosingRequest;
import org.tamacat.httpcore4.message.BasicHttpRequest;
import org.tamacat.httpcore4.message.BasicRequestLine;

/**
 * Percent-encodes the characters browsers and REST clients send as they are in a query although RFC 3986 does
 * not allow them: {@code ?f[]=status_id}, {@code ?tracker_id=1|2}. Redmine accepts them, but tamacat-httpd 1.7
 * answers 404 ({@code java.net.URI} refuses them) or, for the brackets, the embedded Tomcat answers 400 (its
 * relaxedQueryChars cannot be set from components.xml).
 *
 * <p>Only the query is changed, and only the characters Tomcat's relaxedQueryChars could allow. The path, a
 * wrong percent-encoding and every other character are passed on unchanged, to be refused as before.
 */
final class QueryEncoder {

	private static final String ENCODE = "\"<>[\\]^`{|}";
	private static final HexFormat HEX = HexFormat.of().withUpperCase();

	private QueryEncoder() {}

	/** The same request when there is nothing to encode, otherwise a copy with the encoded query. */
	static HttpRequest encodeQuery(HttpRequest request) {
		RequestLine line = request.getRequestLine();
		String uri = encodeQuery(line.getUri());
		if (uri.equals(line.getUri())) {
			return request;
		}
		RequestLine encoded = new BasicRequestLine(line.getMethod(), uri, line.getProtocolVersion());
		BasicHttpRequest copy;
		if (request instanceof HttpEntityEnclosingRequest withBody) {
			BasicHttpEntityEnclosingRequest r = new BasicHttpEntityEnclosingRequest(encoded);
			r.setEntity(withBody.getEntity());
			copy = r;
		} else {
			copy = new BasicHttpRequest(encoded);
		}
		copy.setHeaders(request.getAllHeaders());
		return copy;
	}

	static String encodeQuery(String uri) {
		int query = uri.indexOf('?');
		if (query < 0) {
			return uri;
		}
		StringBuilder sb = new StringBuilder(uri.length() + 16).append(uri, 0, query + 1);
		for (int i = query + 1; i < uri.length(); i++) {
			char c = uri.charAt(i);
			if (ENCODE.indexOf(c) >= 0) {
				sb.append('%').append(HEX.toHexDigits((byte) c));
			} else {
				sb.append(c);
			}
		}
		return sb.toString();
	}
}
