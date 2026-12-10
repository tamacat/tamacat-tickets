/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

/** Minimal servlet objects for filter tests (no mocking library). */
public final class FakeHttp {

	private FakeHttp() {
	}

	@SuppressWarnings("unchecked")
	private static <T> T proxy(Class<T> type, InvocationHandler h) {
		return (T) Proxy.newProxyInstance(FakeHttp.class.getClassLoader(), new Class<?>[] { type }, h);
	}

	private static Object defaultValue(Class<?> type) {
		if (type == boolean.class) {
			return false;
		}
		if (type == int.class || type == long.class) {
			return type == int.class ? (Object) 0 : (Object) 0L;
		}
		return null;
	}

	public static ServletContext context(Map<String, Object> attributes) {
		return proxy(ServletContext.class, (p, m, a) -> switch (m.getName()) {
			case "getAttribute" -> attributes.get((String) a[0]);
			case "setAttribute" -> attributes.put((String) a[0], a[1]);
			case "getContextPath" -> "/tickets";
			default -> defaultValue(m.getReturnType());
		});
	}

	public static FilterConfig filterConfig(ServletContext sc) {
		return proxy(FilterConfig.class, (p, m, a) -> switch (m.getName()) {
			case "getServletContext" -> sc;
			case "getFilterName" -> "test";
			case "getInitParameterNames" -> Collections.emptyEnumeration();
			default -> defaultValue(m.getReturnType());
		});
	}

	/** A session; {@link #invalidated()} tells whether it was invalidated. */
	public static final class Session {
		final Map<String, Object> attributes = new HashMap<>();
		boolean invalidated;
		final HttpSession session = proxy(HttpSession.class, (p, m, a) -> switch (m.getName()) {
			case "getAttribute" -> attributes.get((String) a[0]);
			case "setAttribute" -> attributes.put((String) a[0], a[1]);
			case "removeAttribute" -> attributes.remove((String) a[0]);
			case "invalidate" -> {
				invalidated = true;
				attributes.clear();
				yield null;
			}
			case "getId" -> "s1";
			default -> defaultValue(m.getReturnType());
		});

		public Session set(String name, Object value) {
			attributes.put(name, value);
			return this;
		}

		public boolean invalidated() {
			return invalidated;
		}
	}

	public static final class Request {
		final String method;
		final String path;
		final Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		final Map<String, Object> attributes = new HashMap<>();
		final Map<String, String[]> params = new java.util.LinkedHashMap<>();
		Session session;
		Locale locale = Locale.ENGLISH;

		public Request(String method, String path) {
			this.method = method;
			this.path = path;
		}

		public Request header(String name, String value) {
			headers.put(name, value);
			return this;
		}

		public Request param(String name, String... values) {
			params.put(name, values);
			return this;
		}

		public Request session(Session s) {
			this.session = s;
			return this;
		}

		public Request locale(Locale l) {
			this.locale = l;
			return this;
		}

		String contentType;
		byte[] content;

		/** A body of this type. */
		public Request body(String type, byte[] data) {
			this.contentType = type;
			this.content = data;
			return this;
		}

		public Request json(String json) {
			return body("application/json", json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
		}

		private jakarta.servlet.ServletInputStream input() {
			java.io.ByteArrayInputStream in = new java.io.ByteArrayInputStream(content == null ? new byte[0] : content);
			return new jakarta.servlet.ServletInputStream() {
				@Override
				public int read() {
					return in.read();
				}

				@Override
				public int read(byte[] b, int off, int len) {
					return in.read(b, off, len);
				}

				@Override
				public boolean isFinished() {
					return in.available() == 0;
				}

				@Override
				public boolean isReady() {
					return true;
				}

				@Override
				public void setReadListener(jakarta.servlet.ReadListener l) {
				}
			};
		}

		public Object attribute(String name) {
			return attributes.get(name);
		}

		public HttpServletRequest build() {
			return proxy(HttpServletRequest.class, (p, m, a) -> switch (m.getName()) {
				case "getMethod" -> method;
				case "getRequestURI" -> "/tickets" + path;
				case "getContextPath" -> "/tickets";
				case "getServletPath" -> path;
				case "getHeader" -> headers.get((String) a[0]);
				case "getAttribute" -> attributes.get((String) a[0]);
				case "setAttribute" -> attributes.put((String) a[0], a[1]);
				case "getRemoteAddr" -> "192.0.2.1";
				case "getParameter" -> params.containsKey((String) a[0]) ? params.get((String) a[0])[0] : null;
				case "getParameterValues" -> params.get((String) a[0]);
				case "getParameterMap" -> params;
				case "getScheme" -> "http";
				case "getServerName" -> "localhost";
				case "getServerPort" -> 8080;
				case "getLocale" -> locale;
				case "getContentType" -> contentType;
				case "getContentLengthLong" -> content == null ? -1L : (long) content.length;
				case "getContentLength" -> content == null ? -1 : content.length;
				case "getInputStream" -> input();
				case "getReader" -> new java.io.BufferedReader(new java.io.InputStreamReader(input(), java.nio.charset.StandardCharsets.UTF_8));
				case "isSecure" -> false;
				case "getSession" -> {
					boolean create = a == null || a.length == 0 || (Boolean) a[0];
					if (session == null && create) {
						session = new Session();
					}
					yield session == null || session.invalidated ? null : session.session;
				}
				case "changeSessionId" -> "s2";
				default -> defaultValue(m.getReturnType());
			});
		}
	}

	public static final class Response {
		int status = 200;
		String redirect;
		final Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		final StringWriter body = new StringWriter();

		public HttpServletResponse build() {
			return proxy(HttpServletResponse.class, (p, m, a) -> switch (m.getName()) {
				case "setStatus" -> {
					status = (Integer) a[0];
					yield null;
				}
				case "setHeader" -> headers.put((String) a[0], (String) a[1]);
				case "getHeader" -> headers.get((String) a[0]);
				case "sendRedirect" -> {
					status = 302;
					redirect = (String) a[0];
					yield null;
				}
				case "getWriter" -> new PrintWriter(body, true);
				default -> defaultValue(m.getReturnType());
			});
		}

		public int status() {
			return status;
		}

		public String redirect() {
			return redirect;
		}

		public String header(String name) {
			return headers.get(name);
		}

		public String body() {
			return body.toString();
		}
	}

	/** A chain that records whether it was called. */
	public static final class Chain {
		boolean called;
		public final FilterChain chain = (req, res) -> called = true;

		public boolean called() {
			return called;
		}
	}
}
