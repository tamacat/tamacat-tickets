/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.filter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpFilter;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.web.AppContext;
import org.tamacat.tickets.web.AppLifecycleListener;
import org.tamacat.tickets.web.FakeHttp;
import org.tamacat.tickets.web.FakeHttp.Chain;
import org.tamacat.tickets.web.FakeHttp.Request;
import org.tamacat.tickets.web.FakeHttp.Response;
import org.tamacat.tickets.web.FakeHttp.Session;
import org.tamacat.tickets.web.WebSession;

class FiltersTest {

	private AppConfig config;
	private AppContext app;
	private ServletContext sc;

	@BeforeEach
	void setUp() {
		config = new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "db.user", "sa"));
		try (PooledDatabase p = DatabaseFactory.create(config, "db", "init")) {
			new DatabaseInitializer(p.database()).initialize("en", "admin");
			// a second, active user who does not have to change the password; and a locked one
			p.database().update(PreparedSql.of("insert into users (id, login, hashed_password, firstname, lastname, admin, status,"
					+ " language, type, mail_notification, must_change_passwd, twofa_required) values"
					+ " (5, 'taro', '', 'Taro', 'Yamada', 0, 1, 'ja', 'User', 'only_my_events', 0, 0),"
					+ " (6, 'locked', '', 'L', 'U', 0, 3, '', 'User', 'only_my_events', 0, 0)"));
		}
		open();
	}

	private void open() {
		if (app != null) {
			app.close();
		}
		app = new AppContext(config, RedmineDatabase.open(config), Clock.systemUTC(), "test");
		Map<String, Object> attributes = new HashMap<>();
		attributes.put(AppLifecycleListener.APP_CONTEXT, app);
		sc = FakeHttp.context(attributes);
	}

	@AfterEach
	void tearDown() {
		app.close();
	}

	private <F extends HttpFilter> F filter(F f) throws Exception {
		f.init(FakeHttp.filterConfig(sc));
		return f;
	}

	private Response run(HttpFilter f, Request req, Chain chain) throws Exception {
		Response res = new Response();
		f.doFilter(req.build(), res.build(), chain.chain);
		return res;
	}

	@Test
	void securityHeaders() throws Exception {
		Chain chain = new Chain();
		Response res = run(filter(new SecurityHeadersFilter()), new Request("GET", "/"), chain);
		assertTrue(chain.called());
		assertEquals(SecurityHeadersFilter.CSP, res.header("Content-Security-Policy"));
		assertEquals("DENY", res.header("X-Frame-Options"));
		assertEquals("nosniff", res.header("X-Content-Type-Options"));
		assertEquals("no-store", res.header("Cache-Control"));
		assertNull(run(filter(new SecurityHeadersFilter()), new Request("GET", "/static/js/home.js"), new Chain())
				.header("Cache-Control"), "static files may be cached");
	}

	@Test
	void csrfTokenIsRequiredForStateChangingRequests() throws Exception {
		Session session = new Session();
		Request get = new Request("GET", "/").session(session);
		String token = WebSession.csrfToken(get.build());

		Chain c1 = new Chain();
		Response r1 = run(filter(new CsrfFilter()), new Request("POST", "/api/logout").session(session), c1);
		assertFalse(c1.called());
		assertEquals(403, r1.status());
		assertTrue(r1.body().contains("error.csrf"));

		Chain c2 = new Chain();
		run(filter(new CsrfFilter()), new Request("POST", "/api/logout").session(session).header("X-CSRF-Token", "x" + token), c2);
		assertFalse(c2.called());

		Chain c3 = new Chain();
		run(filter(new CsrfFilter()), new Request("POST", "/api/logout").session(session).header("X-CSRF-Token", token), c3);
		assertTrue(c3.called());

		Chain c4 = new Chain();
		run(filter(new CsrfFilter()), new Request("GET", "/issues"), c4);
		assertTrue(c4.called(), "GET needs no token");
	}

	@Test
	void readOnlyModeRefusesWritesButNotSigningInAndOut() throws Exception {
		Chain c1 = new Chain();
		run(filter(new ReadOnlyFilter()), new Request("POST", "/api/issues"), c1);
		assertTrue(c1.called(), "writable database");

		app.db().update(PreparedSql.of("insert into schema_migrations (version) values (?)", "1-some_plugin"));
		open();
		assertFalse(app.redmine().writable());
		Chain c2 = new Chain();
		Response r2 = run(filter(new ReadOnlyFilter()), new Request("POST", "/api/issues"), c2);
		assertFalse(c2.called());
		assertEquals(503, r2.status());
		assertTrue(r2.body().contains("error.readOnly"));
		for (String path : new String[] { "/api/login", "/api/logout", "/api/session/locale" }) {
			Chain c = new Chain();
			run(filter(new ReadOnlyFilter()), new Request("POST", path), c);
			assertTrue(c.called(), path);
		}
		Chain c3 = new Chain();
		run(filter(new ReadOnlyFilter()), new Request("GET", "/issues"), c3);
		assertTrue(c3.called());
	}

	@Test
	void authenticationReadsTheUserOnEachRequest() throws Exception {
		// not signed in: APIs answer 401, pages redirect to the sign-in page, public paths pass
		Response api = run(filter(new AuthFilter()), new Request("GET", "/api/issues"), new Chain());
		assertEquals(401, api.status());
		assertTrue(api.body().contains("error.unauthenticated"));
		Response page = run(filter(new AuthFilter()), new Request("GET", "/issues"), new Chain());
		assertEquals("/tickets/login?back_url=%2Ftickets%2Fissues", page.redirect(), "back to the page after signing in");
		assertEquals("/tickets/login", run(filter(new AuthFilter()), new Request("GET", "/"), new Chain()).redirect());
		assertEquals("/tickets/login", run(filter(new AuthFilter()), new Request("POST", "/issues"), new Chain()).redirect());
		for (String path : new String[] { "/login", "/api/login", "/api/logout", "/api/session/locale", "/health",
				"/static/js/login.js" }) {
			Chain c = new Chain();
			run(filter(new AuthFilter()), new Request("GET", path), c);
			assertTrue(c.called(), path);
		}

		// signed in as an active user
		Request ok = new Request("GET", "/issues").session(new Session().set("ttkt.userId", 5L));
		Chain c1 = new Chain();
		run(filter(new AuthFilter()), ok, c1);
		assertTrue(c1.called());
		UserAccount taro = (UserAccount) ok.attribute(WebSession.CURRENT_USER);
		assertEquals("Taro Yamada", taro.displayName());

		// the admin of a new database must change the password first
		Response mustChange = run(filter(new AuthFilter()),
				new Request("GET", "/issues").session(new Session().set("ttkt.userId", 1L)), new Chain());
		assertEquals("/tickets/my/password", mustChange.redirect());
		Chain c2 = new Chain();
		run(filter(new AuthFilter()), new Request("POST", "/api/logout").session(new Session().set("ttkt.userId", 1L)), c2);
		assertTrue(c2.called());

		// locked in Redmine (status 3): signed out at once
		Session locked = new Session().set("ttkt.userId", 6L);
		Response r = run(filter(new AuthFilter()), new Request("GET", "/api/issues").session(locked), new Chain());
		assertEquals(401, r.status());
		assertTrue(locked.invalidated());
		// a group or built-in user id is not a user
		assertEquals(401, run(filter(new AuthFilter()),
				new Request("GET", "/api/issues").session(new Session().set("ttkt.userId", 2L)), new Chain()).status());
	}

	@Test
	void sessionsEndWhenThePasswordChangesOrTwofaIsActivated() throws Exception {
		// Redmine's User#destroy_tokens (T-309): a session signed in before the change is signed out
		java.time.Instant signedIn = java.time.Instant.now().minusSeconds(3600).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
		Session before = new Session().set("ttkt.userId", 5L).set("ttkt.signedInAt", signedIn);
		Chain c1 = new Chain();
		run(filter(new AuthFilter()), new Request("GET", "/api/issues").session(before), c1);
		assertTrue(c1.called(), "nothing changed yet");

		app.db().update(PreparedSql.of("update users set passwd_changed_on = ? where id = 5", java.time.Instant.now().minusSeconds(60)));
		Response r = run(filter(new AuthFilter()), new Request("GET", "/api/issues").session(before), new Chain());
		assertEquals(401, r.status());
		assertTrue(before.invalidated());
		// a session signed in after the change (the one that made it signs in again) goes on
		Session after = new Session().set("ttkt.userId", 5L).set("ttkt.signedInAt", java.time.Instant.now());
		Chain c2 = new Chain();
		run(filter(new AuthFilter()), new Request("GET", "/api/issues").session(after), c2);
		assertTrue(c2.called());

		// two-factor authentication activated after the session's first request
		Chain c3 = new Chain();
		run(filter(new AuthFilter()), new Request("GET", "/api/issues").session(after), c3);
		assertTrue(c3.called());
		app.db().update(PreparedSql.of("update users set twofa_scheme = 'totp' where id = 5"));
		assertEquals(401, run(filter(new AuthFilter()), new Request("GET", "/api/issues").session(after), new Chain()).status());
		assertTrue(after.invalidated());
	}

	@Test
	void languageFromSessionThenUserThenBrowser() throws Exception {
		Request browser = new Request("GET", "/login").locale(Locale.JAPANESE);
		run(filter(new LocaleFilter()), browser, new Chain());
		assertEquals("ja", browser.attribute(WebSession.REQUEST_LOCALE));

		Request english = new Request("GET", "/login").locale(Locale.GERMAN);
		run(filter(new LocaleFilter()), english, new Chain());
		assertEquals("en", english.attribute(WebSession.REQUEST_LOCALE));

		Request user = new Request("GET", "/").locale(Locale.ENGLISH);
		user.build().setAttribute(WebSession.CURRENT_USER, new UserAccount(5, "taro", "", "", false, 1, "ja", false));
		run(filter(new LocaleFilter()), user, new Chain());
		assertEquals("ja", user.attribute(WebSession.REQUEST_LOCALE));

		Request chosen = new Request("GET", "/").locale(Locale.JAPANESE).session(new Session().set("ttkt.locale", "en"));
		run(filter(new LocaleFilter()), chosen, new Chain());
		assertEquals("en", chosen.attribute(WebSession.REQUEST_LOCALE));
	}
}
