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

	/**
	 * The cookies of a browser (T-407: the session is signed cookies). Responses built with
	 * {@link Response#jar} store their Set-Cookie headers here; {@link #invalidated()} tells whether
	 * the session cookie was removed.
	 */
	public static final class Session {
		final Map<String, String> cookies = new java.util.LinkedHashMap<>();
		boolean invalidated;

		/** A browser signed in as the user at {@code authTime} (epoch second). */
		public static Session signedIn(org.tamacat.tickets.web.session.SessionTokens tokens, long userId, long authTime) {
			tokens.keys().forSignIn(userId);
			long now = java.time.Instant.now().getEpochSecond();
			Session s = new Session();
			s.cookies.put(org.tamacat.tickets.web.session.SessionTokens.SESSION_COOKIE, tokens.writeSession(
					new org.tamacat.tickets.web.session.SessionTokens.Session(userId, "csrf-" + userId, authTime, now, 0, null, null, false), now));
			return s;
		}

		/** A browser not signed in that chose a language. */
		public static Session withLocale(org.tamacat.tickets.web.session.SessionTokens tokens, String locale) {
			long now = java.time.Instant.now().getEpochSecond();
			Session s = new Session();
			s.cookies.put(org.tamacat.tickets.web.session.SessionTokens.SESSION_COOKIE,
					tokens.writeSession(org.tamacat.tickets.web.session.SessionTokens.Session.anonymous("csrf", locale, now), now));
			return s;
		}

		public String cookie(String name) {
			return cookies.get(name);
		}

		public boolean invalidated() {
			return invalidated;
		}

		void setCookie(String header) {
			String pair = header.split(";", 2)[0];
			int eq = pair.indexOf('=');
			String name = pair.substring(0, eq);
			if (header.contains("Max-Age=0")) {
				cookies.remove(name);
				if (name.equals(org.tamacat.tickets.web.session.SessionTokens.SESSION_COOKIE)) {
					invalidated = true;
				}
			} else {
				cookies.put(name, pair.substring(eq + 1));
			}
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

		/** The cookies of this request's browser (created when missing). */
		public Session jar() {
			if (session == null) {
				session = new Session();
			}
			return session;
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
				case "getCookies" -> session == null || session.cookies.isEmpty() ? null
						: session.cookies.entrySet().stream().map(e -> new jakarta.servlet.http.Cookie(e.getKey(), e.getValue()))
								.toArray(jakarta.servlet.http.Cookie[]::new);
				case "getSession", "changeSessionId" -> throw new UnsupportedOperationException("T-407: HttpSession is not used");
				default -> defaultValue(m.getReturnType());
			});
		}
	}

	public static final class Response {
		int status = 200;
		String redirect;
		final Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		final StringWriter body = new StringWriter();
		final java.util.List<String> setCookies = new java.util.ArrayList<>();
		Session jar;

		/** Set-Cookie headers go to these cookies. */
		public Response jar(Session s) {
			this.jar = s;
			return this;
		}

		public java.util.List<String> setCookies() {
			return setCookies;
		}

		public HttpServletResponse build() {
			return proxy(HttpServletResponse.class, (p, m, a) -> switch (m.getName()) {
				case "setStatus" -> {
					status = (Integer) a[0];
					yield null;
				}
				case "setHeader" -> headers.put((String) a[0], (String) a[1]);
				case "addHeader" -> {
					if ("Set-Cookie".equalsIgnoreCase((String) a[0])) {
						setCookies.add((String) a[1]);
						if (jar != null) {
							jar.setCookie((String) a[1]);
						}
					}
					yield headers.put((String) a[0], (String) a[1]);
				}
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
