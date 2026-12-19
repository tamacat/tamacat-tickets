/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.httpd;

import java.io.IOException;

import org.tamacat.httpcore4.HttpRequest;
import org.tamacat.httpcore4.HttpResponse;
import org.tamacat.httpcore4.protocol.HttpContext;
import org.tamacat.httpd.tomcat.TomcatHandler;

/**
 * TomcatHandler that passes requests on with their query encoded by {@link QueryEncoder}. The filters, and so
 * the access log, still see the request line the client sent.
 */
public class QueryEncodingTomcatHandler extends TomcatHandler {

	@Override
	public void doRequest(HttpRequest request, HttpResponse response, HttpContext context) throws IOException {
		super.doRequest(QueryEncoder.encodeQuery(request), response, context);
	}
}
