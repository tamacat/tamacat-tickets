/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.servlet.ServletContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.config.DatabaseFactory;
import org.tamacat.tickets.config.DatabaseFactory.PooledDatabase;
import org.tamacat.tickets.store.schema.DatabaseInitializer;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.web.AppContext;
import org.tamacat.tickets.web.AppLifecycleListener;
import org.tamacat.tickets.web.FakeHttp;
import org.tamacat.tickets.web.FakeHttp.Chain;
import org.tamacat.tickets.web.FakeHttp.Request;
import org.tamacat.tickets.web.FakeHttp.Response;

/**
 * The REST API's authentication, routing and JSON details (the answers themselves are compared
 * with Redmine 7.0.3 by docker/restcompat/compare.py).
 */
class RestApiTest {

	private static final String ADMIN_KEY = "a".repeat(40);
	private static final String TARO_KEY = "b".repeat(40);
	private static final String LOCKED_KEY = "c".repeat(40);

	private AppConfig config;
	private AppContext app;
	private ServletContext sc;

	@BeforeEach
	void setUp() {
		config = new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "db.user", "sa"));
		try (PooledDatabase p = DatabaseFactory.create(config, "db", "init")) {
			new DatabaseInitializer(p.database()).initialize("en", "admin");
			p.database().update(PreparedSql.of("insert into users (id, login, hashed_password, salt, firstname, lastname, admin, status,"
					+ " language, type, mail_notification, must_change_passwd, twofa_required, created_on, updated_on) values"
					+ " (5, 'taro', ?, 'salt', 'Taro', 'Yamada', 0, 1, 'ja', 'User', 'only_my_events', 0, 0, ?, ?),"
					+ " (6, 'locked', '', '', 'L', 'U', 0, 3, '', 'User', 'only_my_events', 0, 0, ?, ?)",
					org.tamacat.tickets.security.RedminePassword.hash("salt", "Secret-pass1"), java.time.Instant.parse("2026-11-01T00:00:00Z"),
					java.time.Instant.parse("2026-11-02T03:04:05Z"), java.time.Instant.parse("2026-11-01T00:00:00Z"),
					java.time.Instant.parse("2026-11-01T00:00:00Z")));
			for (Object[] t : new Object[][] { { 1, ADMIN_KEY }, { 5, TARO_KEY }, { 6, LOCKED_KEY } }) {
				p.database().update(PreparedSql.of("insert into tokens (user_id, action, `value`, created_on) values (?, 'api', ?, ?)", t[0],
						t[1], java.time.Instant.parse("2026-11-01T00:00:00Z")));
			}
			setting(p, "rest_api_enabled", "1");
		}
		open();
	}

	private static void setting(PooledDatabase p, String name, String value) {
		p.database().update(PreparedSql.of("delete from settings where name = ?", name));
		p.database().update(PreparedSql.of("insert into settings (name, `value`, updated_on) values (?, ?, ?)", name, value,
				java.time.Instant.parse("2026-11-01T00:00:00Z")));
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
		if (app != null) {
			app.close();
		}
	}

	private Response run(Request req, Chain chain) throws Exception {
		RestFilter f = new RestFilter();
		f.init(FakeHttp.filterConfig(sc));
		Response res = new Response();
		f.doFilter(req.build(), res.build(), chain.chain);
		return res;
	}

	private Response get(String path, String key) throws Exception {
		Request req = new Request("GET", path);
		if (key != null) {
			req.header("X-Redmine-API-Key", key);
		}
		return run(req, new Chain());
	}

	private static JsonObject json(Response res) {
		return Json.createReader(new StringReader(res.body())).readObject();
	}

	private static String basic(String login, String password) {
		return "Basic " + Base64.getEncoder().encodeToString((login + ":" + password).getBytes(StandardCharsets.UTF_8));
	}

	@Test
	void onlyTheApiResourcesAreHandled() throws Exception {
		for (String path : new String[] { "/issues", "/issues/1", "/api/issues.json", "/static/x.json",
				"/attachments/download/1/data.json", "/projects/demo/settings.json" }) {
			Chain chain = new Chain();
			run(new Request("GET", path), chain);
			assertTrue(chain.called(), path);
		}
		Chain chain = new Chain();
		Response res = run(new Request("POST", "/issue_statuses.json"), chain);
		assertFalse(chain.called());
		assertEquals(404, res.status()); // the resource exists, not with this method (no route in Redmine)
	}

	@Test
	void authentication() throws Exception {
		Response none = get("/users/current.json", null);
		assertEquals(401, none.status());
		assertEquals("Basic realm=\"Redmine API\"", none.header("WWW-Authenticate"));

		Response unknown = get("/users/current.json", "0".repeat(40));
		assertEquals(401, unknown.status());
		assertNull(unknown.header("WWW-Authenticate")); // a key was given

		assertEquals(401, get("/users/current.json", LOCKED_KEY).status());
		assertEquals(401, get("/users/current.json", "not a key!").status());

		Response taro = get("/users/current.json", TARO_KEY);
		assertEquals(200, taro.status());
		JsonObject user = json(taro).getJsonObject("user");
		assertEquals("taro", user.getString("login"));
		assertEquals(TARO_KEY, user.getString("api_key"));
		assertFalse(user.containsKey("status")); // administrators only

		Response param = run(new Request("GET", "/users/current.json").param("key", TARO_KEY), new Chain());
		assertEquals("taro", json(param).getJsonObject("user").getString("login"));

		Response password = run(new Request("GET", "/users/current.json").header("Authorization", basic("taro", "Secret-pass1")),
				new Chain());
		assertEquals("taro", json(password).getJsonObject("user").getString("login"));
		Response keyAsLogin = run(new Request("GET", "/users/current.json").header("Authorization", basic(TARO_KEY, "x")), new Chain());
		assertEquals("taro", json(keyAsLogin).getJsonObject("user").getString("login"));
		assertEquals(401, run(new Request("GET", "/users/current.json").header("Authorization", basic("taro", "wrong")), new Chain())
				.status());
		// the administrator must change the initial password: not with Basic
		assertEquals(403, run(new Request("GET", "/users/current.json").header("Authorization", basic("admin", "admin")), new Chain())
				.status());
	}

	@Test
	void administratorsMaySwitchUser() throws Exception {
		Response switched = run(new Request("GET", "/users/current.json").header("X-Redmine-API-Key", ADMIN_KEY)
				.header("X-Redmine-Switch-User", "taro"), new Chain());
		assertEquals("taro", json(switched).getJsonObject("user").getString("login"));
		assertEquals(412, run(new Request("GET", "/users/current.json").header("X-Redmine-API-Key", ADMIN_KEY)
				.header("X-Redmine-Switch-User", "locked"), new Chain()).status());
		// a user who is not an administrator stays himself
		Response notAdmin = run(new Request("GET", "/users/current.json").header("X-Redmine-API-Key", TARO_KEY)
				.header("X-Redmine-Switch-User", "admin"), new Chain());
		assertEquals("taro", json(notAdmin).getJsonObject("user").getString("login"));
	}

	@Test
	void restApiDisabledIsForbidden() throws Exception {
		try (PooledDatabase p = DatabaseFactory.create(config, "db", "setting")) {
			setting(p, "rest_api_enabled", "0");
		}
		open();
		assertEquals(403, get("/users/current.json", TARO_KEY).status());
	}

	@Test
	void userShapeAndVisibility() throws Exception {
		Response res = get("/users/5.json", ADMIN_KEY);
		JsonObject user = json(res).getJsonObject("user");
		assertEquals("[id, login, admin, firstname, lastname, mail, created_on, updated_on, last_login_on, passwd_changed_on,"
				+ " twofa_scheme, api_key, status]", user.keySet().toString());
		assertEquals("2026-11-02T03:04:05Z", user.getString("updated_on"));
		assertEquals(1, user.getInt("status"));
		// taro sees neither the locked user nor (without a shared project) the administrator
		assertEquals(404, get("/users/6.json", TARO_KEY).status());
		assertEquals(404, get("/users/1.json", TARO_KEY).status());
		assertEquals(404, get("/users/x.json", TARO_KEY).status());
	}

	@Test
	void mastersAndErrors() throws Exception {
		JsonObject statuses = json(get("/issue_statuses.json", TARO_KEY));
		JsonObject first = statuses.getJsonArray("issue_statuses").getJsonObject(0);
		assertEquals("[id, name, is_closed, description]", first.keySet().toString());
		assertEquals(404, get("/enumerations/unknown.json", TARO_KEY).status());
		assertEquals(403, get("/custom_fields.json", TARO_KEY).status());
		assertEquals(200, get("/custom_fields.json", ADMIN_KEY).status());
		assertEquals(404, get("/issues/1.json", TARO_KEY).status());
		assertEquals(404, get("/projects/nothing.json", TARO_KEY).status());
		JsonObject projects = json(get("/projects.json", TARO_KEY));
		assertEquals(0, projects.getInt("total_count"));
		assertEquals(25, projects.getInt("limit"));
		JsonObject nometa = json(run(new Request("GET", "/projects.json").header("X-Redmine-API-Key", TARO_KEY).param("nometa", "1"),
				new Chain()));
		assertEquals("[projects]", nometa.keySet().toString());
	}

	@Test
	void parametersAndFormats() {
		assertEquals(0, Rest.rubyToI(null));
		assertEquals(12, Rest.rubyToI(" 12abc"));
		assertEquals(-3, Rest.rubyToI("-3"));
		assertEquals(0, Rest.rubyToI("abc"));
		assertEquals("1.5", Rest.rubyFloat(1.5).toString());
		assertEquals("2.0", Rest.rubyFloat(2).toString());
		assertEquals("0.0", Rest.rubyFloat(0).toString());
		assertEquals("12345678.0", Rest.rubyFloat(12345678).toString());
		assertEquals("0.30000000000000004", Rest.rubyFloat(0.1 + 0.2).toString());
		assertEquals("%E3%83%86%E3%82%B9%E3%83%88.txt", Rest.escapeSegment("テスト.txt"));
		assertEquals("a%20b%2F(c)+d.txt", Rest.escapeSegment("a b/(c)+d.txt"));
	}

	@Test
	void offsetAndLimit() throws Exception {
		assertEquals("[0, 25]", ol(null, null, null));
		assertEquals("[0, 100]", ol(null, "500", null));
		assertEquals("[0, 25]", ol(null, "0", null));
		assertEquals("[7, 10]", ol("7", "10", "3"));
		assertEquals("[20, 10]", ol(null, "10", "3"));
		assertEquals("[0, 25]", ol("-5", null, null));
	}

	private String ol(String offset, String limit, String page) {
		Request req = new Request("GET", "/issues.json");
		if (offset != null) {
			req.param("offset", offset);
		}
		if (limit != null) {
			req.param("limit", limit);
		}
		if (page != null) {
			req.param("page", page);
		}
		return java.util.Arrays.toString(new Rest(req.build(), new Response().build(), app, app.users().findById(5).orElseThrow())
				.offsetAndLimit());
	}
}
