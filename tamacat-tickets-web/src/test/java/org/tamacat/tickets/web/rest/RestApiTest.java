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

	@org.junit.jupiter.api.io.TempDir
	java.nio.file.Path files;

	@BeforeEach
	void setUp() {
		config = new AppConfig(Map.of("db.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "db.user", "sa",
				"attachment.local.path", files.toString()));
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
			// a project with issues, time tracking and a wiki (for the writes)
			p.database().update(PreparedSql.of("insert into projects (id, name, identifier, is_public, status, lft, rgt, inherit_members)"
					+ " values (1, 'P', 'p', ?, 1, 1, 2, ?)", false, false));
			p.database().update(PreparedSql.of("insert into enabled_modules (project_id, name) values (1, 'issue_tracking'),"
					+ " (1, 'time_tracking'), (1, 'wiki')"));
			p.database().update(PreparedSql.of("insert into projects_trackers (project_id, tracker_id) values (1, 1)"));
			p.database().update(PreparedSql.of("insert into wikis (project_id, start_page, status) values (1, 'Wiki', 1)"));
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
		Response res = new Response().jar(req.jar());
		jakarta.servlet.http.HttpServletRequest r = req.build();
		jakarta.servlet.http.HttpServletResponse s = res.build();
		org.tamacat.tickets.web.WebSession.bind(r, s, app.sessions(), java.time.Instant.now().getEpochSecond());
		f.doFilter(r, s, chain.chain);
		return res;
	}

	private Response get(String path, String key) throws Exception {
		Request req = new Request("GET", path);
		if (key != null) {
			req.header("X-Redmine-API-Key", key);
		}
		return run(req, new Chain());
	}

	private Response include(String path, String include) throws Exception {
		return run(new Request("GET", path).header("X-Redmine-API-Key", ADMIN_KEY).param("include", include), new Chain());
	}

	private Response send(String method, String path, String key, String json) throws Exception {
		Request req = new Request(method, path).header("X-Redmine-API-Key", key);
		if (json != null) {
			req.json(json);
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
		chain = new Chain();
		res = run(new Request("POST", "/users.json"), chain);
		assertFalse(chain.called(), "a resource of Redmine's API that is not served");
		assertEquals(404, res.status());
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

	@Test
	void issueWrites() throws Exception {
		Response res = send("POST", "/issues.json", ADMIN_KEY, "{\"issue\": {\"project_id\": \"p\", \"subject\": \"First\","
				+ " \"description\": \"a\\nb\"}}");
		assertEquals(201, res.status(), res.body());
		JsonObject issue = json(res).getJsonObject("issue");
		long id = issue.getJsonNumber("id").longValue();
		assertEquals("http://localhost:8080/tickets/issues/" + id, res.header("Location"));
		assertEquals("First", issue.getString("subject"));
		assertEquals("a\r\nb", issue.getString("description"));
		assertFalse(issue.containsKey("spent_hours"), "no @project for /issues.json");
		res = send("POST", "/projects/p/issues.json", ADMIN_KEY, "{\"issue\": {\"subject\": \"Second\"}}");
		assertEquals(201, res.status());
		assertTrue(json(res).getJsonObject("issue").containsKey("spent_hours"));

		res = send("POST", "/issues.json", ADMIN_KEY, "{\"issue\": {\"project_id\": \"p\"}}");
		assertEquals(422, res.status());
		assertEquals("[\"Subject cannot be blank\"]", json(res).getJsonArray("errors").toString());
		res = send("POST", "/issues.json", ADMIN_KEY, "{\"issue\": {\"subject\": \"x\"}}");
		assertEquals(422, res.status(), "no project: an issue without project, tracker and status");
		assertEquals(3, json(res).getJsonArray("errors").size());
		res = send("POST", "/projects/nosuch/issues.json", ADMIN_KEY, "{\"issue\": {\"subject\": \"x\"}}");
		assertEquals(404, res.status());
		res = send("POST", "/issues.json", ADMIN_KEY, "{");
		assertEquals(400, res.status());
		assertEquals("{\"status\":400,\"error\":\"Bad Request\"}", res.body());

		res = send("PUT", "/issues/" + id + ".json", ADMIN_KEY, "{\"issue\": {\"subject\": \"Changed\", \"notes\": \"why\"}}");
		assertEquals(204, res.status(), res.body());
		assertEquals("", res.body());
		JsonObject shown = json(include("/issues/" + id + ".json", "journals")).getJsonObject("issue");
		assertEquals("Changed", shown.getString("subject"));
		assertEquals("why", shown.getJsonArray("journals").getJsonObject(0).getString("notes"));
		res = send("PUT", "/issues/" + id + ".json", ADMIN_KEY, "{\"issue\": {\"subject\": \"x\", \"lock_version\": 0}}");
		assertEquals(422, res.status(), "stale: no messages, as Redmine");
		assertEquals("[]", json(res).getJsonArray("errors").toString());

		res = send("POST", "/issues/" + id + "/relations.json", ADMIN_KEY, "{\"relation\": {\"issue_to_id\": " + (id + 1)
				+ ", \"relation_type\": \"blocks\"}}");
		assertEquals(201, res.status(), res.body());
		long rel = json(res).getJsonObject("relation").getJsonNumber("id").longValue();
		assertEquals(200, get("/relations/" + rel + ".json", ADMIN_KEY).status());
		assertEquals(1, json(get("/issues/" + id + "/relations.json", ADMIN_KEY)).getJsonArray("relations").size());
		assertEquals(204, send("DELETE", "/relations/" + rel + ".json", ADMIN_KEY, null).status());

		assertEquals(204, send("POST", "/issues/" + id + "/watchers.json", ADMIN_KEY, "{\"user_id\": 1}").status());
		assertEquals(1, json(include("/issues/" + id + ".json", "watchers")).getJsonObject("issue").getJsonArray("watchers")
				.size());
		assertEquals(204, send("DELETE", "/issues/" + id + "/watchers/1.json", ADMIN_KEY, null).status());
		assertEquals(404, send("DELETE", "/issues/" + id + "/watchers/999.json", ADMIN_KEY, null).status());

		assertEquals(204, send("DELETE", "/issues/" + id + ".json", ADMIN_KEY, null).status());
		assertEquals(404, get("/issues/" + id + ".json", ADMIN_KEY).status());
	}

	@Test
	void namesFollowUserFormat() throws Exception {
		app.db().update(PreparedSql.of("update users set firstname = '太郎', lastname = '山田' where id = 1"));
		Response res = send("POST", "/issues.json", ADMIN_KEY, "{\"issue\": {\"project_id\": \"p\", \"subject\": \"First\"}}");
		assertEquals(201, res.status(), res.body());
		long id = json(res).getJsonObject("issue").getJsonNumber("id").longValue();
		for (String[] c : new String[][] { { "firstname_lastname", "太郎 山田" }, { "lastname_firstname", "山田 太郎" }, { "username", "admin" } }) {
			app.db().update(PreparedSql.of("delete from settings where name = 'user_format'"));
			app.db().update(PreparedSql.of("insert into settings (name, `value`) values ('user_format', ?)", c[0]));
			assertEquals(c[1], json(get("/issues/" + id + ".json", ADMIN_KEY)).getJsonObject("issue").getJsonObject("author").getString("name"));
			assertEquals(c[1], json(get("/issues.json", ADMIN_KEY)).getJsonArray("issues").getJsonObject(0).getJsonObject("author")
					.getString("name"));
		}
	}

	@Test
	void validationMessagesAreInTheUsersLanguage() throws Exception {
		// taro (ja) is a member with the default "Manager" role
		try (PooledDatabase p = DatabaseFactory.create(config, "db", "member")) {
			p.database().update(PreparedSql.of("insert into members (id, user_id, project_id, created_on, mail_notification)"
					+ " values (1, 5, 1, ?, ?)", java.time.Instant.parse("2026-11-01T00:00:00Z"), false));
			p.database().update(PreparedSql.of("insert into member_roles (member_id, role_id) values (1, 3)"));
		}
		Response res = send("POST", "/projects/p/issues.json", TARO_KEY, "{\"issue\": {\"subject\": \"\"}}");
		assertEquals(422, res.status(), res.body());
		// Rails' "%{attribute} %{message}": a space in Japanese too (Redmine's ja.yml has no errors.format)
		assertEquals("[\"題名 を入力してください\"]", json(res).getJsonArray("errors").toString());
	}

	@Test
	void uploadsAndTimeEntries() throws Exception {
		Response res = run(new Request("POST", "/uploads.json").param("filename", "a.txt").header("X-Redmine-API-Key", ADMIN_KEY)
				.body("text/plain", "hello".getBytes(StandardCharsets.UTF_8)), new Chain());
		assertEquals(406, res.status());
		res = run(new Request("POST", "/uploads.json").param("filename", "a.txt").header("X-Redmine-API-Key", ADMIN_KEY)
				.body("application/octet-stream", "hello".getBytes(StandardCharsets.UTF_8)), new Chain());
		assertEquals(201, res.status(), res.body());
		String token = json(res).getJsonObject("upload").getString("token");
		res = send("POST", "/issues.json", ADMIN_KEY, "{\"issue\": {\"project_id\": 1, \"subject\": \"With file\", \"uploads\":"
				+ " [{\"token\": \"" + token + "\", \"filename\": \"a.txt\", \"content_type\": \"text/plain\"}]}}");
		assertEquals(201, res.status(), res.body());
		long issueId = json(res).getJsonObject("issue").getJsonNumber("id").longValue();
		JsonObject attachment = json(include("/issues/" + issueId + ".json", "attachments")).getJsonObject("issue")
				.getJsonArray("attachments").getJsonObject(0);
		assertEquals("a.txt", attachment.getString("filename"));
		assertEquals(5, attachment.getInt("filesize"));
		assertEquals(204, send("DELETE", "/attachments/" + attachment.getInt("id") + ".json", ADMIN_KEY, null).status());

		long activity = app.db().queryOne(PreparedSql.of("select min(id) from enumerations where type = 'TimeEntryActivity'"),
				x -> x.getLong(1)).orElseThrow();
		res = send("POST", "/issues/" + issueId + "/time_entries.json", ADMIN_KEY, "{\"time_entry\": {\"hours\": \"1:30\","
				+ " \"activity_id\": " + activity + ", \"spent_on\": \"2026-12-01\"}}");
		assertEquals(201, res.status(), res.body());
		JsonObject entry = json(res).getJsonObject("time_entry");
		long entryId = entry.getJsonNumber("id").longValue();
		assertEquals("http://localhost:8080/tickets/time_entries/" + entryId, res.header("Location"));
		assertEquals(1.5, entry.getJsonNumber("hours").doubleValue());
		assertEquals(issueId, entry.getJsonObject("issue").getJsonNumber("id").longValue());
		res = send("POST", "/time_entries.json", ADMIN_KEY, "{\"time_entry\": {\"project_id\": 1, \"activity_id\": " + activity + "}}");
		assertEquals(422, res.status());
		assertEquals("[\"Hours cannot be blank\"]", json(res).getJsonArray("errors").toString());
		assertEquals(204, send("PUT", "/time_entries/" + entryId + ".json", ADMIN_KEY, "{\"time_entry\": {\"hours\": 2}}").status());
		assertEquals(2.0, json(get("/time_entries/" + entryId + ".json", ADMIN_KEY)).getJsonObject("time_entry").getJsonNumber("hours")
				.doubleValue());
		assertEquals(204, send("DELETE", "/time_entries/" + entryId + ".json", ADMIN_KEY, null).status());
		assertEquals(404, get("/time_entries/" + entryId + ".json", ADMIN_KEY).status());
	}

	@Test
	void wikiWrites() throws Exception {
		Response res = send("PUT", "/projects/p/wiki/Start.json", ADMIN_KEY, "{\"wiki_page\": {\"text\": \"h1. Start\","
				+ " \"comments\": \"new\"}}");
		assertEquals(201, res.status(), res.body());
		assertEquals("/tickets/projects/p/wiki/Start", res.header("Location"), "a path, as Redmine");
		assertEquals(1, json(res).getJsonObject("wiki_page").getInt("version"));
		res = send("PUT", "/projects/p/wiki/Start.json", ADMIN_KEY, "{\"wiki_page\": {\"text\": \"changed\", \"version\": 1}}");
		assertEquals(204, res.status(), res.body());
		res = send("PUT", "/projects/p/wiki/Start.json", ADMIN_KEY, "{\"wiki_page\": {\"text\": \"stale\", \"version\": 1}}");
		assertEquals(409, res.status());
		res = send("PUT", "/projects/p/wiki/Child.json", ADMIN_KEY, "{\"wiki_page\": {\"text\": \"c\", \"parent_title\": \"Start\"}}");
		assertEquals(201, res.status(), res.body());
		assertEquals("Start", json(res).getJsonObject("wiki_page").getJsonObject("parent").getString("title"));
		res = send("PUT", "/projects/p/wiki/Orphan.json", ADMIN_KEY, "{\"wiki_page\": {\"text\": \"o\", \"parent_title\": \"None\"}}");
		assertEquals(422, res.status());
		assertEquals(204, send("DELETE", "/projects/p/wiki/Start.json", ADMIN_KEY, null).status());
		assertFalse(json(get("/projects/p/wiki/Child.json", ADMIN_KEY)).getJsonObject("wiki_page").containsKey("parent"),
				"the pages below become root pages");
		assertEquals(404, send("DELETE", "/projects/p/wiki/Start.json", ADMIN_KEY, null).status());
	}
}
