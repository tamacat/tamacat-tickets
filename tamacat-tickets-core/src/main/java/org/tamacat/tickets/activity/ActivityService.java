/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.activity;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.issue.query.QueryContext;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.project.Project;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.AccountService;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;
import org.tamacat.tickets.yaml.RubySymbol;

/**
 * Redmine 7.0.3's activity ({@code ActivitiesController#index}, {@code Redmine::Activity::Fetcher},
 * {@code acts_as_activity_provider}) for the event types tamacat-tickets has (DESIGN.md 5.14):
 * issues (new issues, and journals with notes or a status change), files (attachments of versions
 * and projects), wiki edits, spent time and news (T-601), messages (T-602), documents (T-603) and
 * changesets (T-607).
 * <p>
 * Events are those of the days {@code [from, to]}: as Redmine, the bounds are compared with the
 * stored UTC times at midnight, and the events are grouped by the day in the user's time zone.
 */
public final class ActivityService {

	/** Redmine's {@code available_event_types} that tamacat-tickets has, in Redmine's order. */
	public static final List<String> EVENT_TYPES = List.of("issues", "changesets", "news", "documents", "files", "wiki_edits", "messages",
			"time_entries");
	/** Redmine's {@code default_event_types} among them. */
	public static final List<String> DEFAULT_TYPES = List.of("issues", "changesets", "news", "documents", "files");

	private static final Map<String, String> PERMISSIONS = Map.of("issues", "view_issues", "changesets", "view_changesets", "news", "view_news", "files", "view_files", "messages", "view_messages", "documents", "view_documents",
			"wiki_edits", "view_wiki_edits", "time_entries", "view_time_entries");

	/** The request parameters ({@code from}, {@code with_subprojects}, {@code user_id}, the checked {@code show_*}, {@code submit}). */
	public record Params(String from, String withSubprojects, String userId, Collection<String> show, boolean submit) {
	}

	public record Author(long id, String name) {
	}

	/**
	 * An event. {@code provider}: issue, journal, wiki_edit, time_entry or attachment;
	 * {@code eventType}: Redmine's CSS type (issue, issue-closed, issue-edit, issue-note, wiki-page,
	 * time-entry, attachment); {@code group}: Redmine's {@code event_group} (an issue and its journals
	 * and spent time, the versions of a wiki page).
	 */
	public record Event(String provider, long id, Instant datetime, String eventType, Long authorId, String authorName, long projectId,
			String projectIdentifier, String projectName, String group, Map<String, Object> data, String description) {
	}

	/** An event in a day's list; {@code grouped}: shown under the previous event of its group. */
	public record Entry(Event event, boolean grouped) {
	}

	public record Day(LocalDate date, List<Entry> entries) {
	}

	/**
	 * The activity page: the event types offered and shown, the days ({@code from} .. {@code to}),
	 * {@code withSubprojects}, the author filter and the events by day (newest first).
	 */
	public record Result(List<String> eventTypes, List<String> scope, LocalDate from, LocalDate to, int days, boolean withSubprojects,
			Author author, List<Day> eventDays, List<Event> events) {
	}

	private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{1,2}-\\d{1,2}");

	private final Database db;
	private final SettingsRepository settings;
	private final Clock clock;

	public ActivityService(Database db, SettingsRepository settings, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = clock == null ? Clock.systemUTC() : clock;
	}

	// ---- the page -----------------------------------------------------------------------------

	/**
	 * {@code ActivitiesController#index} (HTML).
	 *
	 * @param project the project of /projects/{id}/activity, or null
	 * @throws NotFoundException {@code user_id} is not a visible active user
	 */
	public Result index(Project project, Params params, UserAccount user, AccessControl access) {
		int days = settings.getInt("activity_days_default", 10);
		LocalDate to = null;
		if (params.from() != null) {
			to = parseDate(params.from());
			to = to == null ? null : to.plusDays(1);
		}
		boolean withSubprojects = params.withSubprojects() == null ? settings.getInt("display_subprojects_issues", 1) == 1
				: params.withSubprojects().equals("1");
		Author author = null;
		if (params.userId() != null && !params.userId().isBlank()) {
			author = visibleActiveUser(params.userId(), user, access).orElseThrow(() -> new NotFoundException("user " + params.userId()));
		}
		Map<Object, Object> others = Map.of();
		if (user != null) {
			// User#pref: saves a row with the defaults when the user has none
			AccountService accounts = new AccountService(db, settings, clock);
			accounts.ensurePreferences(user.id());
			others = accounts.preferenceOthers(user.id());
		}
		QueryContext ctx = QueryContext.of(db, settings, user, null, clock);
		if (to == null) {
			to = ctx.today().plusDays(1);
		}
		LocalDate from = to.minusDays(days);

		List<String> eventTypes = eventTypes(project, access);
		Collection<String> show = params.show() == null ? List.of() : params.show();
		List<String> scope = eventTypes.stream().filter(show::contains).toList();
		if (!scope.isEmpty()) {
			if (params.submit() && user != null) {
				new AccountService(db, settings, clock).savePreference(user.id(), "activity_scope", new ArrayList<>(scope));
			}
		} else if (author == null) {
			List<String> saved = new ArrayList<>();
			if (others.get(RubySymbol.of("activity_scope")) instanceof Collection<?> c) {
				c.forEach(x -> saved.add(String.valueOf(x)));
			} else if (others.get(RubySymbol.of("activity_scope")) instanceof String s) {
				saved.add(s);
			}
			List<String> kept = saved.stream().filter(eventTypes::contains).distinct().toList();
			scope = kept.isEmpty() ? DEFAULT_TYPES : kept;
		} else {
			scope = eventTypes;
		}
		List<Event> events = events(scope, from, to, project, withSubprojects, author == null ? null : author.id(), user, access);
		return new Result(eventTypes, scope, from, to.minusDays(1), days, withSubprojects, author, byDay(events, ctx.zone()), events);
	}

	/** Ruby's lenient {@code String#to_date} for the usual forms; null when it is not a date. */
	static LocalDate parseDate(String s) {
		String v = s.strip();
		if (!DATE.matcher(v).matches()) {
			return null;
		}
		String[] p = v.split("-");
		try {
			return LocalDate.of(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
		} catch (RuntimeException e) {
			return null;
		}
	}

	/** {@code Fetcher#event_types}: with a project, the types the user may view in it or one of its subprojects. */
	public List<String> eventTypes(Project project, AccessControl access) {
		if (project == null) {
			return EVENT_TYPES;
		}
		List<Long> projects = db.queryList(PreparedSql.of("select id from projects where lft >= ? and rgt <= ? order by lft", project.lft(),
				project.rgt()), r -> r.getLong(1));
		return EVENT_TYPES.stream().filter(t -> projects.stream().anyMatch(p -> access.allowedTo(PERMISSIONS.get(t), p))).toList();
	}

	// ---- events ------------------------------------------------------------------------------

	/** {@code Fetcher#events(from, to)}: the events of the types, newest first. */
	public List<Event> events(List<String> scope, LocalDate from, LocalDate to, Project project, boolean withSubprojects, Long authorId,
			UserAccount user, AccessControl access) {
		List<Event> events = new ArrayList<>();
		SqlFragment projectStatement = project == null ? null
				: withSubprojects ? SqlFragment.of("projects.lft >= ? AND projects.rgt <= ?", project.lft(), project.rgt())
						: SqlFragment.of("projects.id = ?", project.id());
		Range range = new Range(from == null ? null : from.atStartOfDay(), to == null ? null : to.atStartOfDay(), authorId, projectStatement,
				UserNames.of(db));
		for (String type : scope) {
			switch (type) {
				case "issues" -> {
					events.addAll(issues(range, access));
					events.addAll(journals(range, access));
				}
				case "changesets" -> events.addAll(changesets(range, access));
				case "news" -> events.addAll(news(range, access));
				case "files" -> events.addAll(files(range, access));
				case "wiki_edits" -> events.addAll(wikiEdits(range, access));
				case "messages" -> events.addAll(messages(range, access));
				case "documents" -> events.addAll(documents(range, access));
				case "time_entries" -> events.addAll(timeEntries(range, access));
				default -> {
					// not provided by tamacat-tickets
				}
			}
		}
		// Redmine sorts by the time only (an unstable sort); ties are kept in a fixed order here
		events.sort(Comparator.comparing(Event::datetime, Comparator.nullsLast(Comparator.reverseOrder())));
		return events;
	}

	/** The date range, the author and the project statement of a provider's query. */
	private record Range(LocalDateTime from, LocalDateTime to, Long authorId, SqlFragment projectStatement, UserNames names) {

		/** {@code timestamp >= from AND timestamp <= to AND author_key = ?}, the project statement and the visibility. */
		SqlFragment where(String timestamp, String authorKey, SqlFragment visibility) {
			List<SqlFragment> parts = new ArrayList<>();
			if (from != null) {
				parts.add(SqlFragment.of(timestamp + " >= ?", from));
			}
			if (to != null) {
				parts.add(SqlFragment.of(timestamp + " <= ?", to));
			}
			if (authorId != null) {
				parts.add(SqlFragment.of(authorKey + " = ?", authorId));
			}
			if (projectStatement != null) {
				parts.add(projectStatement);
			}
			parts.add(visibility);
			return SqlFragment.join("AND", parts);
		}
	}

	private static final String USER_COLUMNS = " u.firstname u_first, u.lastname u_last, u.login u_login, u.type u_type";

	private List<Event> issues(Range range, AccessControl access) {
		return db.queryList(range.where("issues.created_on", "issues.author_id", access.issueVisibleCondition()).toSql(
				"select issues.id, issues.created_on, issues.subject, issues.description, issues.author_id, projects.id project_id,"
						+ " projects.identifier, projects.name project_name, trackers.name tracker_name, issue_statuses.name status_name,"
						+ " issue_statuses.is_closed," + USER_COLUMNS + " from issues join projects on projects.id = issues.project_id"
						+ " left join trackers on trackers.id = issues.tracker_id left join issue_statuses on issue_statuses.id = issues.status_id"
						+ " left join users u on u.id = issues.author_id where"),
				r -> {
					Map<String, Object> data = new LinkedHashMap<>();
					data.put("issueId", r.getLong("id"));
					data.put("tracker", nz(r.getString("tracker_name")));
					data.put("status", nz(r.getString("status_name")));
					data.put("subject", nz(r.getString("subject")));
					return new Event("issue", r.getLong("id"), r.getInstant("created_on"), r.getBoolean("is_closed") ? "issue-closed" : "issue",
							r.getNullableLong("author_id"), userName(r, range.names()), r.getLong("project_id"), r.getString("identifier"), r.getString("project_name"),
							"issue:" + r.getLong("id"), data, description(r.getString("description")));
				});
	}

	private List<Event> journals(Range range, AccessControl access) {
		SqlFragment visible = access.issueVisibleCondition().and(notesVisible(access));
		List<Event> events = db.queryList(range.where("journals.created_on", "journals.user_id", SqlFragment.of(
				"journals.journalized_type = 'Issue' AND (journal_details.prop_key = 'status_id' OR journals.notes <> '')").and(visible)).toSql(
						"select distinct journals.id, journals.created_on, journals.notes, journals.user_id, issues.id issue_id, issues.subject,"
								+ " projects.id project_id, projects.identifier, projects.name project_name, trackers.name tracker_name,"
								+ USER_COLUMNS + " from journals inner join issues on issues.id = journals.journalized_id"
								+ " inner join projects on projects.id = issues.project_id"
								+ " left outer join journal_details on journal_details.journal_id = journals.id"
								+ " left join trackers on trackers.id = issues.tracker_id left join users u on u.id = journals.user_id where"),
				r -> {
					Map<String, Object> data = new LinkedHashMap<>();
					data.put("issueId", r.getLong("issue_id"));
					data.put("tracker", nz(r.getString("tracker_name")));
					data.put("subject", nz(r.getString("subject")));
					data.put("journalId", r.getLong("id"));
					return new Event("journal", r.getLong("id"), r.getInstant("created_on"), "issue-note", r.getNullableLong("user_id"), userName(r, range.names()),
							r.getLong("project_id"), r.getString("identifier"), r.getString("project_name"), "issue:" + r.getLong("issue_id"), data,
							description(r.getString("notes")));
				});
		if (events.isEmpty()) {
			return events;
		}
		// Journal#new_status: the status of the journal's status_id detail
		Map<Long, Object[]> status = new HashMap<>();
		for (List<Long> ids : chunks(events.stream().map(Event::id).toList())) {
			db.queryList(SqlFragment.in("d.journal_id", ids).toSql("select d.journal_id, s.name, s.is_closed from journal_details d"
					+ " join issue_statuses s on s.id = d.`value` where d.property = 'attr' and d.prop_key = 'status_id' and").append(
							"order by d.id"), r -> new Object[] { r.getLong(1), r.getString(2), r.getBoolean(3) })
					.forEach(row -> status.putIfAbsent((Long) row[0], row));
		}
		List<Event> out = new ArrayList<>();
		for (Event e : events) {
			Object[] s = status.get(e.id());
			if (s == null) {
				out.add(e);
				continue;
			}
			Map<String, Object> data = new LinkedHashMap<>(e.data());
			data.put("newStatus", s[1]);
			out.add(new Event(e.provider(), e.id(), e.datetime(), (Boolean) s[2] ? "issue-closed" : "issue-edit", e.authorId(), e.authorName(),
					e.projectId(), e.projectIdentifier(), e.projectName(), e.group(), data, e.description()));
		}
		return out;
	}

	/** {@code Journal.visible_notes_condition(user, skip_pre_condition: true)}. */
	private static SqlFragment notesVisible(AccessControl access) {
		SqlFragment perm = access.projectCondition("view_private_notes", true);
		Long uid = access.userIdForConditions();
		List<Object> args = new ArrayList<>();
		args.add(false);
		args.add(uid == null ? -1L : uid);
		args.addAll(perm.args());
		return new SqlFragment("(journals.private_notes = ? OR journals.user_id = ? OR (" + perm.sql() + "))", args);
	}

	/** News ({@code acts_as_event}: the title, the description; {@code event_group} itself). */
	private List<Event> news(Range range, AccessControl access) {
		return db.queryList(range.where("news.created_on", "news.author_id", access.projectCondition("view_news")).toSql(
				"select news.id, news.created_on, news.title, news.description, news.author_id, projects.id project_id, projects.identifier,"
						+ " projects.name project_name," + USER_COLUMNS + " from news left join projects on projects.id = news.project_id"
						+ " left join users u on u.id = news.author_id where"),
				r -> {
					Map<String, Object> data = new LinkedHashMap<>();
					data.put("title", nz(r.getString("title")));
					return new Event("news", r.getLong("id"), r.getInstant("created_on"), "news", r.getNullableLong("author_id"), userName(r, range.names()),
							r.getLong("project_id"), r.getString("identifier"), r.getString("project_name"), "news:" + r.getLong("id"), data,
							description(r.getString("description")));
				});
	}

	/**
	 * Changesets (T-607, {@code acts_as_event}: "Revision {format_identifier} ({repository}): {short
	 * comments}", the long comments; the author is the user, else the committer's name).
	 */
	private List<Event> changesets(Range range, AccessControl access) {
		return db.queryList(range.where("changesets.committed_on", "changesets.user_id", access.projectCondition("view_changesets")).toSql(
				"select changesets.id, changesets.repository_id, changesets.revision, changesets.scmid, changesets.committer,"
						+ " changesets.committed_on, changesets.comments, changesets.user_id, rp.identifier repo_identifier, rp.is_default, rp.type,"
						+ " projects.id project_id, projects.identifier, projects.name project_name," + USER_COLUMNS + " from changesets"
						+ " join repositories rp on rp.id = changesets.repository_id join projects on projects.id = rp.project_id"
						+ " left join users u on u.id = changesets.user_id where"),
				r -> {
					String user = userName(r, range.names());
					var c = new org.tamacat.tickets.repository.RepositoryService.Changeset(r.getLong("id"), r.getLong("repository_id"),
							r.getString("revision"), r.getString("scmid"), r.getString("committer"), r.getInstant("committed_on"),
							r.getString("comments"), r.getNullableLong("user_id"), user);
					var repo = new org.tamacat.tickets.repository.RepositoryService.Repo(r.getLong("repository_id"), r.getLong("project_id"),
							r.getString("repo_identifier"), r.getBoolean("is_default"), r.getString("type"));
					Map<String, Object> data = new LinkedHashMap<>();
					data.put("formatIdentifier", org.tamacat.tickets.repository.RepositoryService.formatIdentifier(repo, c));
					data.put("identifier", org.tamacat.tickets.repository.RepositoryService.identifier(repo, c));
					data.put("repository", nz(repo.identifier()));
					data.put("repositoryParam", repo.identifierParam());
					data.put("shortComments", c.shortComments());
					return new Event("changesets", c.id(), c.committedOn(), "changeset", c.userId(), c.author(), r.getLong("project_id"),
							r.getString("identifier"), r.getString("project_name"), "changeset:" + c.id(), data, description(c.longComments()));
				});
	}

	/**
	 * Forum messages (T-602, {@code acts_as_event}: "board: subject", the content; a topic is
	 * {@code message}, a reply {@code reply}, grouped with its topic).
	 */
	private List<Event> messages(Range range, AccessControl access) {
		return db.queryList(range.where("messages.created_on", "messages.author_id", access.projectCondition("view_messages")).toSql(
				"select messages.id, messages.created_on, messages.subject, messages.content, messages.author_id, messages.parent_id,"
						+ " messages.board_id, boards.name board_name, projects.id project_id, projects.identifier, projects.name project_name,"
						+ USER_COLUMNS + " from messages left join boards on boards.id = messages.board_id left join projects on projects.id ="
						+ " boards.project_id left join users u on u.id = messages.author_id where"),
				r -> {
					Long parent = r.getNullableLong("parent_id");
					Map<String, Object> data = new LinkedHashMap<>();
					data.put("board", nz(r.getString("board_name")));
					data.put("subject", nz(r.getString("subject")));
					data.put("boardId", r.getLong("board_id"));
					data.put("topicId", parent == null ? r.getLong("id") : parent);
					return new Event("messages", r.getLong("id"), r.getInstant("created_on"), parent == null ? "message" : "reply",
							r.getNullableLong("author_id"), userName(r, range.names()), r.getLong("project_id"), r.getString("identifier"),
							r.getString("project_name"), "message:" + (parent == null ? r.getLong("id") : parent), data,
							description(r.getString("content")));
				});
	}

	/**
	 * Documents (T-603): the documents ("Document: title", by their first file's author; none when
	 * the activity is of one user, as the provider has no author key) and the documents' files.
	 */
	private List<Event> documents(Range range, AccessControl access) {
		List<Event> out = new ArrayList<>();
		if (range.authorId() == null) {
			out.addAll(db.queryList(range.where("documents.created_on", null, access.projectCondition("view_documents")).toSql(
					"select documents.id, documents.created_on, documents.title, documents.description, fa.author_id,"
							+ " projects.id project_id, projects.identifier, projects.name project_name," + USER_COLUMNS + " from documents"
							+ " left join projects on projects.id = documents.project_id left join attachments fa on fa.id = (select a.id from"
							+ " attachments a where a.container_type = 'Document' and a.container_id = documents.id order by a.created_on, a.id limit 1)"
							+ " left join users u on u.id = fa.author_id where"),
					r -> {
						Map<String, Object> data = new LinkedHashMap<>();
						data.put("title", nz(r.getString("title")));
						return new Event("document", r.getLong("id"), r.getInstant("created_on"), "document", r.getNullableLong("author_id"),
								userName(r, range.names()), r.getLong("project_id"), r.getString("identifier"), r.getString("project_name"), "document:" + r.getLong("id"),
								data, description(r.getString("description")));
					}));
		}
		out.addAll(db.queryList(range.where("attachments.created_on", "attachments.author_id", access.projectCondition("view_documents")).toSql(
				"select attachments.id, attachments.created_on, attachments.filename, attachments.description, attachments.author_id,"
						+ " projects.id project_id, projects.identifier, projects.name project_name," + USER_COLUMNS + " from attachments"
						+ " join documents on attachments.container_type = 'Document' and documents.id = attachments.container_id"
						+ " left join projects on documents.project_id = projects.id left join users u on u.id = attachments.author_id where"),
				r -> {
					Map<String, Object> data = new LinkedHashMap<>();
					data.put("filename", nz(r.getString("filename")));
					data.put("version", null);
					return new Event("attachment", r.getLong("id"), r.getInstant("created_on"), "attachment", r.getNullableLong("author_id"),
							userName(r, range.names()), r.getLong("project_id"), r.getString("identifier"), r.getString("project_name"), "attachment:" + r.getLong("id"),
							data, description(r.getString("description")));
				}));
		return out;
	}

	private List<Event> files(Range range, AccessControl access) {
		return db.queryList(range.where("attachments.created_on", "attachments.author_id", SqlFragment.of(
				"attachments.container_type IN ('Version', 'Project')").and(access.projectCondition("view_files"))).toSql(
						"select attachments.id, attachments.created_on, attachments.filename, attachments.description, attachments.author_id,"
								+ " attachments.container_type, versions.name version_name, projects.id project_id, projects.identifier,"
								+ " projects.name project_name," + USER_COLUMNS + " from attachments"
								+ " left join versions on attachments.container_type = 'Version' and versions.id = attachments.container_id"
								+ " left join projects on versions.project_id = projects.id or (attachments.container_type = 'Project'"
								+ " and attachments.container_id = projects.id) left join users u on u.id = attachments.author_id where"),
				r -> {
					Map<String, Object> data = new LinkedHashMap<>();
					data.put("filename", nz(r.getString("filename")));
					data.put("version", r.getString("version_name"));
					return new Event("attachment", r.getLong("id"), r.getInstant("created_on"), "attachment", r.getNullableLong("author_id"),
							userName(r, range.names()), r.getLong("project_id"), r.getString("identifier"), r.getString("project_name"), "attachment:" + r.getLong("id"),
							data, description(r.getString("description")));
				});
	}

	private List<Event> wikiEdits(Range range, AccessControl access) {
		return db.queryList(range.where("wiki_content_versions.updated_on", "wiki_content_versions.author_id", access.projectCondition(
				"view_wiki_edits")).toSql("select wiki_content_versions.id, wiki_content_versions.updated_on, wiki_content_versions.comments,"
						+ " wiki_content_versions.version, wiki_content_versions.page_id, wiki_content_versions.author_id, wiki_pages.title,"
						+ " projects.id project_id, projects.identifier, projects.name project_name," + USER_COLUMNS + " from wiki_content_versions"
						+ " left join wiki_pages on wiki_pages.id = wiki_content_versions.page_id left join wikis on wikis.id = wiki_pages.wiki_id"
						+ " left join projects on projects.id = wikis.project_id left join users u on u.id = wiki_content_versions.author_id where"),
				r -> {
					Map<String, Object> data = new LinkedHashMap<>();
					data.put("title", nz(r.getString("title")));
					data.put("version", r.getInt("version"));
					return new Event("wiki_edit", r.getLong("id"), r.getInstant("updated_on"), "wiki-page", r.getNullableLong("author_id"), userName(r, range.names()),
							r.getLong("project_id"), r.getString("identifier"), r.getString("project_name"), "wiki:" + r.getLong("page_id"), data,
							description(r.getString("comments")));
				});
	}

	private List<Event> timeEntries(Range range, AccessControl access) {
		List<Object[]> rows = db.queryList(range.where("time_entries.created_on", "time_entries.user_id", access.timeEntryVisibleCondition())
				.toSql("select time_entries.id, time_entries.created_on, time_entries.hours, time_entries.comments, time_entries.user_id,"
						+ " time_entries.issue_id, projects.id project_id, projects.identifier, projects.name project_name," + USER_COLUMNS
						+ " from time_entries inner join projects on projects.id = time_entries.project_id left join users u on u.id = time_entries.user_id where"),
				r -> new Object[] { r.getLong("id"), r.getInstant("created_on"), r.getDouble("hours"), r.getString("comments"),
						r.getNullableLong("user_id"), userName(r, range.names()), r.getNullableLong("issue_id"), r.getLong("project_id"), r.getString("identifier"),
						r.getString("project_name") });
		// the title names the issue when the user may see it (o.issue.visible?), else the project
		Map<Long, Map<String, Object>> issues = new HashMap<>();
		List<Long> issueIds = rows.stream().map(x -> (Long) x[6]).filter(Objects::nonNull).distinct().toList();
		for (List<Long> ids : chunks(issueIds)) {
			db.queryList(access.issueVisibleCondition().and(SqlFragment.in("issues.id", ids)).toSql("select issues.id, issues.subject,"
					+ " trackers.name tracker_name, issue_statuses.name status_name from issues join projects on projects.id = issues.project_id"
					+ " left join trackers on trackers.id = issues.tracker_id left join issue_statuses on issue_statuses.id = issues.status_id where"),
					r -> {
						Map<String, Object> m = new LinkedHashMap<>();
						m.put("id", r.getLong("id"));
						m.put("tracker", nz(r.getString("tracker_name")));
						m.put("status", nz(r.getString("status_name")));
						m.put("subject", nz(r.getString("subject")));
						return m;
					}).forEach(m -> issues.put((Long) m.get("id"), m));
		}
		List<Event> out = new ArrayList<>();
		for (Object[] x : rows) {
			Long issueId = (Long) x[6];
			Map<String, Object> data = new LinkedHashMap<>();
			data.put("hours", x[2]);
			data.put("issue", issueId == null ? null : issues.get(issueId));
			out.add(new Event("time_entry", (Long) x[0], (Instant) x[1], "time-entry", (Long) x[4], (String) x[5], (Long) x[7], (String) x[8],
					(String) x[9], issueId == null ? "time_entry:" + x[0] : "issue:" + issueId, data, description((String) x[3])));
		}
		return out;
	}

	private static List<List<Long>> chunks(List<Long> ids) {
		List<List<Long>> out = new ArrayList<>();
		for (int i = 0; i < ids.size(); i += 500) {
			out.add(ids.subList(i, Math.min(ids.size(), i + 500)));
		}
		return out;
	}

	// ---- days ---------------------------------------------------------------------------------

	/**
	 * {@code events.group_by {|e| User.current.time_to_date(e.event_datetime)}}, newest day first,
	 * each day in the order of {@code ActivitiesHelper#sort_activity_events}: an event, then the
	 * other events of its group that day (newest first, marked as grouped).
	 */
	public static List<Day> byDay(List<Event> events, ZoneId zone) {
		TreeMap<LocalDate, List<Event>> days = new TreeMap<>(Comparator.reverseOrder());
		for (Event e : events) {
			LocalDate d = e.datetime() == null ? LocalDate.MIN : LocalDate.ofInstant(e.datetime(), zone);
			days.computeIfAbsent(d, k -> new ArrayList<>()).add(e);
		}
		List<Day> out = new ArrayList<>();
		days.forEach((date, list) -> {
			Map<String, List<Event>> groups = new LinkedHashMap<>();
			list.forEach(e -> groups.computeIfAbsent(e.group(), k -> new ArrayList<>()).add(e));
			List<Entry> entries = new ArrayList<>();
			Set<String> done = new LinkedHashSet<>();
			for (Event e : list) {
				if (done.add(e.group())) {
					List<Event> g = groups.get(e.group());
					for (int i = 0; i < g.size(); i++) {
						entries.add(new Entry(g.get(i), i > 0));
					}
				}
			}
			out.add(new Day(date, entries));
		});
		return out;
	}

	// ---- authors ------------------------------------------------------------------------------

	/** {@code User.visible.active.find(id)}. */
	java.util.Optional<Author> visibleActiveUser(String idParam, UserAccount user, AccessControl access) {
		UserNames names = UserNames.of(db);
		if (!idParam.strip().matches("\\d{1,18}")) {
			return java.util.Optional.empty();
		}
		long id = Long.parseLong(idParam.strip());
		java.util.Optional<Author> found = db.queryOne(PreparedSql.of("select id, firstname u_first, lastname u_last, login u_login, type u_type"
				+ " from users where id = ? and type = 'User' and status = 1", id), r -> new Author(r.getLong("id"), userName(r, names)));
		if (found.isEmpty() || access.admin() || (user != null && user.id() == id)) {
			return found;
		}
		boolean all;
		if (user != null && !access.memberProjectIds().isEmpty()) {
			all = db.queryOne(PreparedSql.of("select count(*) from members m join projects p on p.id = m.project_id join member_roles mr"
					+ " on mr.member_id = m.id join roles r on r.id = mr.role_id where m.user_id = ? and p.status <> ? and r.users_visibility = 'all'",
					user.id(), AccessControl.PROJECT_ARCHIVED), r -> r.getLong(1)).orElse(0L) > 0;
		} else {
			all = db.queryOne(PreparedSql.of("select users_visibility from roles where builtin = ?", user == null ? 2 : 1), r -> r.getString(1))
					.map("all"::equals).orElse(false);
		}
		if (all) {
			return found;
		}
		boolean member = db.queryOne(access.projectCondition("view_project").toSql(
				"select count(*) from members m join projects on projects.id = m.project_id where").append("and m.user_id = ?", id),
				r -> r.getLong(1)).orElse(0L) > 0;
		return member ? found : java.util.Optional.empty();
	}

	/**
	 * The authors offered by the filter ({@code activity_authors_options_for_select}): active
	 * users who are members of the project (and its visible subprojects), or of any project.
	 */
	public List<Author> authors(Project project, UserAccount user, AccessControl access) {
		UserNames names = UserNames.of(db);
		SqlFragment projects = access.projectCondition("view_project");
		if (project != null) {
			// the project itself, and its visible subprojects
			projects = SqlFragment.join("OR", List.of(SqlFragment.of("m.project_id = ?", project.id()),
					SqlFragment.of("projects.lft >= ? AND projects.rgt <= ?", project.lft(), project.rgt()).and(projects)));
		}
		List<Author> authors = new ArrayList<>(db.queryList(projects.toSql("select distinct u.id, u.firstname u_first, u.lastname u_last,"
				+ " u.login u_login, u.type u_type from members m join users u on u.id = m.user_id join projects on projects.id = m.project_id"
				+ " where u.type = 'User' and u.status = 1 and"), r -> new Author(r.getLong("id"), userName(r, names))));
		authors.removeIf(a -> visibleActiveUser(String.valueOf(a.id()), user, access).isEmpty());
		authors.sort(Comparator.comparing((Author a) -> a.name().toLowerCase(Locale.ROOT)).thenComparingLong(Author::id));
		return authors;
	}

	// ---- helpers ------------------------------------------------------------------------------

	private static String userName(org.tamacat.sql.Row r, UserNames names) throws java.sql.SQLException {
		String type = r.getString("u_type");
		return type == null ? null : names.principal(type, r.getString("u_first"), r.getString("u_last"), r.getString("u_login"));
	}

	/**
	 * {@code format_activity_description}: the first 120 characters ({@code truncate(120)}), cut at
	 * a {@code <pre>} or {@code <code>} tag.
	 */
	static String description(String text) {
		if (text == null) {
			return "";
		}
		String t = text;
		if (t.codePointCount(0, t.length()) > 120) {
			t = t.substring(0, t.offsetByCodePoints(0, 117)) + "...";
		}
		return Pattern.compile("[\\r\\n]*<(pre|code)>.*$", Pattern.DOTALL).matcher(t).replaceFirst("...");
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}
}
