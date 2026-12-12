/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.search;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.LikeEscape;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.AccountService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.yaml.RubySymbol;

/**
 * Redmine 7.0.3's search ({@code SearchController#index}, {@code Redmine::Search::Fetcher},
 * {@code acts_as_searchable}) for issues, wiki pages and projects (DESIGN.md 5.14): the tokens of
 * the question, LIKE on the searchable columns, the issues' notes, searchable custom fields and
 * attachments, visibility by permission, the results ranked by their date (newest first).
 * News (T-601), messages (T-602), documents (T-603) and changesets (T-607) are searched too.
 */
public final class SearchService {

	/** Redmine's {@code available_search_types} that tamacat-tickets has, in Redmine's order. */
	public static final List<String> TYPES = List.of("issues", "news", "documents", "changesets", "wiki_pages", "messages", "projects");

	private static final Map<String, String> VIEW_PERMISSION = Map.of("issues", "view_issues", "news", "view_news", "wiki_pages", "view_wiki_pages", "messages", "view_messages", "documents", "view_documents", "changesets", "view_changesets", "projects",
			"view_projects");

	private static final Pattern TOKEN = Pattern.compile("\"[^\"]+\"|[^\\p{Zs}]+");
	private static final Pattern QUOTES = Pattern.compile("\\A\"\\p{Zs}*|\\p{Zs}*\"\\Z");
	private static final Pattern HAN = Pattern.compile("\\p{IsHan}");
	private static final Pattern ISSUE_ID = Pattern.compile("^#?(\\d+)$");

	/** The search options ({@code all_words}, {@code titles_only}, {@code attachments}: 0, 1 or only, {@code open_issues}). */
	public record Options(boolean allWords, boolean titlesOnly, String attachments, boolean openIssues) {
		public Options {
			attachments = attachments == null || attachments.isBlank() ? "0" : attachments;
		}
	}

	/** A result's rank (its date as seconds) and id. */
	public record Ref(String type, long rank, long id) {
	}

	/** A result to show: {@code eventType} is Redmine's (issue, issue-closed, wiki-page, project). */
	public record Hit(String type, long id, String eventType, Instant datetime, long projectId, String projectIdentifier, String projectName,
			Map<String, Object> data, String description) {
	}

	/**
	 * The search page.
	 *
	 * @param objectTypes the types offered; {@code scope} the types searched
	 * @param redirectIssueId the issue to open instead ("#123" or "123" of a visible issue)
	 */
	public record Result(String question, List<String> tokens, List<String> objectTypes, List<String> scope, long count,
			Map<String, Long> countByType, List<Hit> hits, int page, int perPage, Long redirectIssueId) {
	}

	private final Database db;
	private final SettingsRepository settings;
	private final Clock clock;

	public SearchService(Database db, SettingsRepository settings, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = clock == null ? Clock.systemUTC() : clock;
	}

	// ---- the page -----------------------------------------------------------------------------

	/**
	 * {@code SearchController#index}.
	 *
	 * @param project       the project of /projects/{id}/search, or null
	 * @param scopeParam    {@code scope}: all, my_projects, bookmarks, subprojects, or the project
	 * @param selectedTypes the types checked (none: all offered)
	 * @param page          1-based
	 */
	public Result search(String question, Project project, String scopeParam, Collection<String> selectedTypes, Options options, int page,
			UserAccount user, AccessControl access) {
		String q = question == null ? "" : question.strip();
		int limit = settings.getInt("search_results_per_page", 10);
		if (limit <= 0) {
			limit = 10;
		}
		Matcher m = ISSUE_ID.matcher(q);
		if (m.matches()) {
			Long id = visibleIssue(m.group(1), access);
			if (id != null) {
				return new Result(q, List.of(), List.of(), List.of(), 0, Map.of(), List.of(), 1, limit, id);
			}
		}
		if (user != null) {
			// the page's project select reads User#bookmarked_project_ids: User#pref saves a row with the defaults
			new AccountService(db, settings, clock).ensurePreferences(user.id());
		}
		List<Long> projects;
		boolean single = false;
		String scope = scopeParam == null ? "" : scopeParam;
		switch (scope) {
			case "all" -> projects = null;
			case "my_projects" -> projects = access.memberProjectIds();
			case "bookmarks" -> projects = bookmarks(user == null ? null : user.id());
			case "subprojects" -> projects = project == null ? null
					: db.queryList(PreparedSql.of("select id from projects where lft >= ? and rgt <= ? order by lft", project.lft(), project.rgt()),
							r -> r.getLong(1));
			default -> {
				projects = project == null ? null : List.of(project.id());
				single = project != null;
			}
		}
		List<String> objectTypes = new ArrayList<>(TYPES);
		if (single) {
			objectTypes.remove("projects");
			long pid = project.id();
			objectTypes.removeIf(t -> !access.allowedTo(VIEW_PERMISSION.get(t), pid));
		}
		List<String> types = objectTypes.stream().filter(t -> selectedTypes != null && selectedTypes.contains(t)).toList();
		if (types.isEmpty()) {
			types = objectTypes;
		}
		List<String> tokens = tokens(q);
		if (tokens.isEmpty()) {
			return new Result("", tokens, objectTypes, types, 0, Map.of(), List.of(), 1, limit, null);
		}
		List<Ref> refs = resultIds(tokens, types, projects, options, user == null ? null : user.id(), access);
		Map<String, Long> byType = new LinkedHashMap<>();
		refs.forEach(r -> byType.merge(r.type(), 1L, Long::sum));
		int p = Math.max(page, 1);
		int offset = (p - 1) * limit;
		List<Ref> shown = offset >= refs.size() ? List.of() : refs.subList(offset, Math.min(refs.size(), offset + limit));
		return new Result(q, tokens, objectTypes, types, refs.size(), byType, hits(shown), p, limit, null);
	}

	private Long visibleIssue(String digits, AccessControl access) {
		long id;
		try {
			id = Long.parseLong(digits);
		} catch (NumberFormatException e) {
			return null;
		}
		return db.queryOne(access.issueVisibleCondition().toSql("select issues.id from issues join projects on projects.id = issues.project_id where")
				.append("and issues.id = ?", id), r -> r.getLong(1)).orElse(null);
	}

	/** {@code User#bookmarked_project_ids} (none for an anonymous visitor). */
	public List<Long> bookmarks(Long userId) {
		if (userId == null) {
			return List.of();
		}
		Object v = new AccountService(db, settings, clock).preferenceOthers(userId).get(RubySymbol.of("bookmarked_project_ids"));
		List<Long> ids = new ArrayList<>();
		if (v != null) {
			for (String s : String.valueOf(v).split(",")) {
				Matcher m = Pattern.compile("^\\s*[+-]?\\d+").matcher(s);
				ids.add(m.find() ? Long.parseLong(m.group().strip()) : 0L);
			}
		}
		return ids;
	}

	// ---- tokens ------------------------------------------------------------------------------

	/**
	 * {@code Redmine::Search::Tokenizer}: words and "quoted phrases", at least 2 characters (or a
	 * Han character), the first 5 distinct ones.
	 */
	public static List<String> tokens(String question) {
		Set<String> tokens = new LinkedHashSet<>();
		Matcher m = TOKEN.matcher(question == null ? "" : question);
		while (m.find()) {
			tokens.add(QUOTES.matcher(m.group()).replaceAll(""));
		}
		return tokens.stream().filter(t -> t.codePointCount(0, t.length()) > 1 || HAN.matcher(t).find()).limit(5).toList();
	}

	// ---- ranks and ids -------------------------------------------------------------------------

	/** {@code Fetcher#load_result_ids}: the results of every type, the highest rank (newest) and id first. */
	public List<Ref> resultIds(List<String> tokens, List<String> types, List<Long> projects, Options options, Long userId,
			AccessControl access) {
		List<Ref> all = new ArrayList<>();
		for (String type : types) {
			for (long[] r : ranksAndIds(type, tokens, projects, options, userId, access)) {
				all.add(new Ref(type, r[0], r[1]));
			}
		}
		all.sort(Comparator.comparingLong(Ref::rank).thenComparingLong(Ref::id).reversed());
		return all;
	}

	/** {@code search_result_ranks_and_ids} of one type: [rank, id], newest first. */
	List<long[]> ranksAndIds(String type, List<String> tokens, List<Long> projects, Options options, Long userId, AccessControl access) {
		Scope scope = scope(type, projects, options, access);
		if (scope == null) {
			return List.of();
		}
		List<String> columns = switch (type) {
			case "issues" -> List.of("issues.subject", "issues.description");
			case "wiki_pages" -> List.of("wiki_pages.title", "wiki_contents.text");
			case "news" -> List.of("news.title", "news.summary", "news.description");
			case "messages" -> List.of("messages.subject", "messages.content");
			case "documents" -> List.of("documents.title", "documents.description");
			case "changesets" -> List.of("changesets.comments");
			default -> List.of("projects.name", "projects.identifier", "projects.description");
		};
		if (options.titlesOnly()) {
			columns = columns.subList(0, 1);
		}
		List<long[]> r = new ArrayList<>();
		int queries = 0;
		if (!options.attachments().equals("only")) {
			r = fetch(scope, "", tokens(columns, tokens, options.allWords()));
			queries++;
			if (!options.titlesOnly() && (type.equals("issues") || type.equals("projects"))) {
				List<long[]> byCustomFields = customFields(type, scope, tokens, options, userId, access);
				if (byCustomFields != null) {
					r = union(r, byCustomFields);
					queries++;
				}
			}
			if (!options.titlesOnly() && type.equals("issues")) {
				SqlFragment notes = SqlFragment.join("OR", List.of(SqlFragment.of("journals.private_notes = ?", false),
						access.projectCondition("view_private_notes")));
				r = union(r, fetch(scope, " INNER JOIN journals ON journals.journalized_id = issues.id AND journals.journalized_type = 'Issue'",
						and(notes, tokens(List.of("journals.notes"), tokens, options.allWords()))));
				queries++;
			}
		}
		// changesets have no attachments (searchable_options[:search_attachments])
		if (!type.equals("changesets") && (options.titlesOnly() ? options.attachments().equals("only") : !options.attachments().equals("0"))) {
			String container = switch (type) {
				case "issues" -> "Issue";
				case "wiki_pages" -> "WikiPage";
				case "news" -> "News";
				case "messages" -> "Message";
				case "documents" -> "Document";
				default -> "Project";
			};
			r = union(r, fetch(scope, " INNER JOIN attachments ON attachments.container_id = " + scope.table() + ".id"
					+ " AND attachments.container_type = '" + container + "'",
					tokens(List.of("attachments.filename", "attachments.description"), tokens, options.allWords())));
			queries++;
		}
		if (queries > 1) {
			r.sort(Comparator.<long[]>comparingLong(a -> a[0]).thenComparingLong(a -> a[1]).reversed());
		}
		return r;
	}

	/** {@code search_scope}: the type's tables and visibility, the projects searched. */
	private record Scope(String table, String from, SqlFragment where, String dateColumn) {
	}

	private Scope scope(String type, List<Long> projects, Options options, AccessControl access) {
		if (projects != null && projects.isEmpty()) {
			return null;
		}
		String from;
		SqlFragment where;
		String projectKey;
		switch (type) {
			case "issues" -> {
				from = "issues INNER JOIN projects ON projects.id = issues.project_id";
				where = access.issueVisibleCondition();
				if (options.openIssues()) {
					from += " INNER JOIN issue_statuses ON issue_statuses.id = issues.status_id";
					where = where.and(SqlFragment.of("issue_statuses.is_closed = ?", false));
				}
				projectKey = "issues.project_id";
			}
			case "wiki_pages" -> {
				from = "wiki_pages INNER JOIN wiki_contents ON wiki_contents.page_id = wiki_pages.id INNER JOIN wikis ON wikis.id = wiki_pages.wiki_id"
						+ " INNER JOIN projects ON projects.id = wikis.project_id";
				where = access.projectCondition("view_wiki_pages");
				projectKey = "wikis.project_id";
			}
			case "news" -> {
				from = "news INNER JOIN projects ON projects.id = news.project_id";
				where = access.projectCondition("view_news");
				projectKey = "news.project_id";
			}
			case "documents" -> {
				from = "documents INNER JOIN projects ON projects.id = documents.project_id";
				where = access.projectCondition("view_documents");
				projectKey = "documents.project_id";
			}
			case "changesets" -> {
				from = "changesets INNER JOIN repositories ON repositories.id = changesets.repository_id"
						+ " INNER JOIN projects ON projects.id = repositories.project_id";
				where = access.projectCondition("view_changesets");
				projectKey = "repositories.project_id";
			}
			case "messages" -> {
				from = "messages INNER JOIN boards ON boards.id = messages.board_id INNER JOIN projects ON projects.id = boards.project_id";
				where = access.projectCondition("view_messages");
				projectKey = "boards.project_id";
			}
			case "projects" -> {
				from = "projects";
				where = access.projectCondition("view_project");
				projectKey = "projects.id";
			}
			default -> throw new IllegalArgumentException(type);
		}
		if (projects != null) {
			where = where.and(SqlFragment.in(projectKey, projects));
		}
		return new Scope(type, from, where, type.equals("changesets") ? "committed_on" : "created_on");
	}

	/** {@code fetch_ranks_and_ids}: distinct (date, id), newest first. */
	private List<long[]> fetch(Scope scope, String join, SqlFragment condition) {
		String t = scope.table();
		SqlFragment where = condition == null ? scope.where() : scope.where().and(condition);
		String date = scope.dateColumn();
		return db.queryList(where.toSql("SELECT DISTINCT " + t + "." + date + ", " + t + ".id FROM " + scope.from() + join + " WHERE")
				.append("ORDER BY " + t + "." + date + " DESC, " + t + ".id DESC"), r -> {
					Instant at = r.getInstant(date);
					return new long[] { at == null ? 0 : at.getEpochSecond(), r.getLong("id") };
				});
	}

	/** {@code search_tokens_condition}: each token in one of the columns (all tokens, or any); none: no condition. */
	static SqlFragment tokens(List<String> columns, List<String> tokens, boolean allWords) {
		if (tokens.isEmpty()) {
			return null;
		}
		List<SqlFragment> perToken = new ArrayList<>();
		for (String token : tokens) {
			String pattern = "%" + LikeEscape.escape(token) + "%";
			perToken.add(SqlFragment.join("OR", columns.stream().map(c -> SqlFragment.of(c + " LIKE ? ESCAPE '!'", pattern)).toList()));
		}
		return SqlFragment.join(allWords ? "AND" : "OR", perToken);
	}

	/** Searchable custom fields of issues / projects, each with its visibility ({@code visibility_by_project_condition}). */
	private List<long[]> customFields(String type, Scope scope, List<String> tokens, Options options, Long userId, AccessControl access) {
		String cfType = type.equals("issues") ? "IssueCustomField" : "ProjectCustomField";
		List<Object[]> fields = db.queryList(PreparedSql.of("select id, visible from custom_fields where type = ? and searchable = ? order by id",
				cfType, true), r -> new Object[] { r.getLong("id"), r.getBoolean("visible") });
		if (fields.isEmpty()) {
			return null;
		}
		String projectKey = type.equals("issues") ? "issues.project_id" : "projects.id";
		List<SqlFragment> clauses = new ArrayList<>();
		for (Object[] f : fields) {
			long id = (Long) f[0];
			SqlFragment base;
			if ((Boolean) f[1] || access.admin()) {
				base = SqlFragment.of("1=1");
			} else if (userId == null) {
				base = SqlFragment.of("1=0");
			} else {
				base = SqlFragment.of(projectKey + " IN (SELECT DISTINCT m.project_id FROM members m INNER JOIN member_roles mr ON mr.member_id = m.id"
						+ " INNER JOIN custom_fields_roles cfr ON cfr.role_id = mr.role_id WHERE m.user_id = ? AND cfr.custom_field_id = ?)", userId,
						id);
			}
			SqlFragment visibility = base;
			if (type.equals("issues")) {
				visibility = SqlFragment.join("AND", List.of(base,
						SqlFragment.of("issues.tracker_id IN (SELECT tracker_id FROM custom_fields_trackers WHERE custom_field_id = ?)", id),
						SqlFragment.of("EXISTS (SELECT 1 FROM custom_fields ifa WHERE ifa.is_for_all = ? AND ifa.id = ?)"
								+ " OR issues.project_id IN (SELECT project_id FROM custom_fields_projects WHERE custom_field_id = ?)", true, id, id),
						access.issueVisibleCondition()));
			}
			clauses.add(SqlFragment.of("custom_values.custom_field_id = ?", id).and(visibility));
		}
		SqlFragment condition = SqlFragment.join("OR", clauses);
		SqlFragment match = tokens(List.of("custom_values.value"), tokens, options.allWords());
		String customized = type.equals("issues") ? "Issue" : "Project";
		return fetch(scope, " INNER JOIN custom_values ON custom_values.customized_id = " + scope.table() + ".id AND custom_values.customized_type = '"
				+ customized + "'", and(condition, match));
	}

	private static SqlFragment and(SqlFragment a, SqlFragment b) {
		return b == null ? a : a.and(b);
	}

	/** Ruby's {@code a | b} on [rank, id] pairs. */
	private static List<long[]> union(List<long[]> a, List<long[]> b) {
		List<long[]> out = new ArrayList<>(a);
		Set<String> seen = new java.util.HashSet<>();
		a.forEach(x -> seen.add(x[0] + ":" + x[1]));
		for (long[] x : b) {
			if (seen.add(x[0] + ":" + x[1])) {
				out.add(x);
			}
		}
		return out;
	}

	// ---- issue ids for the any_searchable filter -----------------------------------------------

	/**
	 * {@code IssueQuery#sql_for_any_searchable_field}: the ids of the issues the question finds
	 * (issues only, no attachments), in the projects given (null: all).
	 */
	public List<Long> issueIds(String question, List<Long> projects, boolean allWords, boolean openIssues, Long userId,
			AccessControl access) {
		List<String> tokens = tokens(question == null ? "" : question.strip());
		return ranksAndIds("issues", tokens, projects, new Options(allWords, false, "0", openIssues), userId, access).stream().map(r -> r[1])
				.toList();
	}

	// ---- results ------------------------------------------------------------------------------

	/** {@code Fetcher#results}: the records of the refs, in their order. */
	List<Hit> hits(List<Ref> refs) {
		Map<String, Map<Long, Hit>> byType = new HashMap<>();
		Map<String, List<Long>> ids = new LinkedHashMap<>();
		refs.forEach(r -> ids.computeIfAbsent(r.type(), k -> new ArrayList<>()).add(r.id()));
		ids.forEach((type, list) -> byType.put(type, load(type, list)));
		List<Hit> out = new ArrayList<>();
		for (Ref r : refs) {
			Hit h = byType.getOrDefault(r.type(), Map.of()).get(r.id());
			if (h != null) {
				out.add(h);
			}
		}
		return out;
	}

	private Map<Long, Hit> load(String type, List<Long> ids) {
		Map<Long, Hit> out = new HashMap<>();
		SqlFragment in;
		switch (type) {
			case "issues" -> {
				in = SqlFragment.in("issues.id", ids);
				db.queryList(in.toSql("select issues.id, issues.subject, issues.description, issues.created_on, projects.id project_id,"
						+ " projects.identifier, projects.name project_name, trackers.name tracker_name, issue_statuses.name status_name,"
						+ " issue_statuses.is_closed from issues join projects on projects.id = issues.project_id"
						+ " left join trackers on trackers.id = issues.tracker_id left join issue_statuses on issue_statuses.id = issues.status_id where"),
						r -> {
							Map<String, Object> data = new LinkedHashMap<>();
							data.put("tracker", nz(r.getString("tracker_name")));
							data.put("status", nz(r.getString("status_name")));
							data.put("subject", nz(r.getString("subject")));
							boolean closed = r.getBoolean("is_closed");
							return new Hit(type, r.getLong("id"), closed ? "issue-closed" : "issue", r.getInstant("created_on"), r.getLong("project_id"),
									r.getString("identifier"), r.getString("project_name"), data, r.getString("description"));
						}).forEach(h -> out.put(h.id(), h));
			}
			case "wiki_pages" -> {
				in = SqlFragment.in("wiki_pages.id", ids);
				db.queryList(in.toSql("select wiki_pages.id, wiki_pages.title, wiki_pages.created_on, wiki_contents.text, projects.id project_id,"
						+ " projects.identifier, projects.name project_name from wiki_pages join wikis on wikis.id = wiki_pages.wiki_id"
						+ " join projects on projects.id = wikis.project_id left join wiki_contents on wiki_contents.page_id = wiki_pages.id where"),
						r -> {
							Map<String, Object> data = new LinkedHashMap<>();
							data.put("title", nz(r.getString("title")));
							return new Hit(type, r.getLong("id"), "wiki-page", r.getInstant("created_on"), r.getLong("project_id"),
									r.getString("identifier"), r.getString("project_name"), data, r.getString("text"));
						}).forEach(h -> out.put(h.id(), h));
			}
			case "documents" -> {
				in = SqlFragment.in("documents.id", ids);
				db.queryList(in.toSql("select documents.id, documents.title, documents.description, documents.created_on, projects.id project_id,"
						+ " projects.identifier, projects.name project_name from documents join projects on projects.id = documents.project_id where"),
						r -> {
							Map<String, Object> data = new LinkedHashMap<>();
							data.put("title", nz(r.getString("title")));
							return new Hit(type, r.getLong("id"), "document", r.getInstant("created_on"), r.getLong("project_id"),
									r.getString("identifier"), r.getString("project_name"), data, r.getString("description"));
						}).forEach(h -> out.put(h.id(), h));
			}
			case "changesets" -> {
				in = SqlFragment.in("changesets.id", ids);
				db.queryList(in.toSql("select changesets.id, changesets.repository_id, changesets.revision, changesets.scmid, changesets.committer,"
						+ " changesets.committed_on, changesets.comments, changesets.user_id, rp.identifier repo_identifier, rp.is_default, rp.type,"
						+ " projects.id project_id, projects.identifier, projects.name project_name from changesets"
						+ " join repositories rp on rp.id = changesets.repository_id join projects on projects.id = rp.project_id where"),
						r -> {
							var c = new org.tamacat.tickets.repository.RepositoryService.Changeset(r.getLong("id"), r.getLong("repository_id"),
									r.getString("revision"), r.getString("scmid"), r.getString("committer"), r.getInstant("committed_on"),
									r.getString("comments"), r.getNullableLong("user_id"), null);
							var repo = new org.tamacat.tickets.repository.RepositoryService.Repo(c.repositoryId(), r.getLong("project_id"),
									r.getString("repo_identifier"), r.getBoolean("is_default"), r.getString("type"));
							Map<String, Object> data = new LinkedHashMap<>();
							data.put("formatIdentifier", org.tamacat.tickets.repository.RepositoryService.formatIdentifier(repo, c));
							data.put("identifier", org.tamacat.tickets.repository.RepositoryService.identifier(repo, c));
							data.put("repository", nz(repo.identifier()));
							data.put("repositoryParam", repo.identifierParam());
							data.put("shortComments", c.shortComments());
							return new Hit(type, c.id(), "changeset", c.committedOn(), r.getLong("project_id"), r.getString("identifier"),
									r.getString("project_name"), data, c.longComments());
						}).forEach(h -> out.put(h.id(), h));
			}
			case "news" -> {
				in = SqlFragment.in("news.id", ids);
				db.queryList(in.toSql("select news.id, news.title, news.description, news.created_on, projects.id project_id, projects.identifier,"
						+ " projects.name project_name from news join projects on projects.id = news.project_id where"),
						r -> {
							Map<String, Object> data = new LinkedHashMap<>();
							data.put("title", nz(r.getString("title")));
							return new Hit(type, r.getLong("id"), "news", r.getInstant("created_on"), r.getLong("project_id"),
									r.getString("identifier"), r.getString("project_name"), data, r.getString("description"));
						}).forEach(h -> out.put(h.id(), h));
			}
			case "messages" -> {
				in = SqlFragment.in("messages.id", ids);
				db.queryList(in.toSql("select messages.id, messages.subject, messages.content, messages.created_on, messages.parent_id,"
						+ " messages.board_id, boards.name board_name, projects.id project_id, projects.identifier, projects.name project_name"
						+ " from messages join boards on boards.id = messages.board_id join projects on projects.id = boards.project_id where"),
						r -> {
							Long parent = r.getNullableLong("parent_id");
							Map<String, Object> data = new LinkedHashMap<>();
							data.put("board", nz(r.getString("board_name")));
							data.put("subject", nz(r.getString("subject")));
							data.put("boardId", r.getLong("board_id"));
							data.put("topicId", parent == null ? r.getLong("id") : parent);
							return new Hit(type, r.getLong("id"), parent == null ? "message" : "reply", r.getInstant("created_on"),
									r.getLong("project_id"), r.getString("identifier"), r.getString("project_name"), data, r.getString("content"));
						}).forEach(h -> out.put(h.id(), h));
			}
			default -> {
				in = SqlFragment.in("projects.id", ids);
				db.queryList(in.toSql("select projects.id, projects.name, projects.identifier, projects.description, projects.created_on from projects where"),
						r -> {
							Map<String, Object> data = new LinkedHashMap<>();
							data.put("name", nz(r.getString("name")));
							return new Hit(type, r.getLong("id"), "project", r.getInstant("created_on"), r.getLong("id"), r.getString("identifier"),
									r.getString("name"), data, r.getString("description"));
						}).forEach(h -> out.put(h.id(), h));
			}
		}
		return out;
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}
}
