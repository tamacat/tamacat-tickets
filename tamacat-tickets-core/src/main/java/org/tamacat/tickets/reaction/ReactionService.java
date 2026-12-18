/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.reaction;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;
import org.tamacat.tickets.user.UserNames;

/**
 * Reactions (T-501): Redmine 7.0.3's {@code reactions} ("thumbs up", one per user and object) on
 * issues and their journals, news and their comments (T-601) ({@code Redmine::Reaction}, {@code ReactionsController}).
 * <ul>
 * <li>shown when {@code reactions_enabled} and the object is visible; counted and named for the
 * users the viewer may see ({@code Principal.visible}: active users, and for a role without
 * {@code users_visibility = all} only the members of visible projects);</li>
 * <li>added and removed by a signed-in user when the object is visible and its project active.</li>
 * </ul>
 * A journal is visible as it is shown: private notes only with {@code view_private_notes} or to
 * their author (Redmine checks only the issue).
 */
public final class ReactionService {

	private static final Logger LOG = LoggerFactory.getLogger(ReactionService.class);

	public static final String ISSUE = "Issue";
	public static final String JOURNAL = "Journal";
	public static final String NEWS = "News";
	public static final String COMMENT = "Comment";
	public static final String MESSAGE = "Message";

	/** {@code DISPLAY_REACTION_USERS_LIMIT}: names in the tooltip. */
	public static final int NAMES_LIMIT = 10;

	/** The reactions of one object for the viewer: count, the first names (newest first), the viewer's own. */
	public record Detail(int count, List<String> names, Long ownReactionId) {
		public static final Detail EMPTY = new Detail(0, List.of(), null);
	}

	private final Database db;
	private final SettingsRepository settings;
	private final Clock clock;

	public ReactionService(Database db, SettingsRepository settings, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	/** {@code Setting.reactions_enabled?} (default on). */
	public boolean enabled() {
		return settings.raw("reactions_enabled").map(v -> v.equals("1") || v.equals("true")).orElse(true);
	}

	/** {@code Reaction.build_detail_map_for}: details by object id (objects without reactions are absent). */
	public Map<Long, Detail> details(AccessControl access, UserAccount viewer, String type, List<Long> ids) {
		if (!enabled() || ids.isEmpty()) {
			return Map.of();
		}
		record R(long id, long objectId, long userId, String name, int status) {
		}
		UserNames names = UserNames.of(db);
		List<R> rows = db.queryList(SqlFragment.of("r.reactable_type = ?", type).and(SqlFragment.in("r.reactable_id", ids))
				.toSql("select r.id, r.reactable_id, r.user_id, u.firstname, u.lastname, u.login, u.status from reactions r"
						+ " join users u on u.id = r.user_id where").append("order by r.id desc"),
				r -> new R(r.getLong("id"), r.getLong("reactable_id"), r.getLong("user_id"),
						names.name(r.getString("firstname"), r.getString("lastname"), r.getString("login")), r.getInt("status")));
		Set<Long> visible = visibleUsers(access, viewer, rows.stream().map(R::userId).distinct().toList(),
				rows.stream().filter(r -> r.status() == UserAccount.STATUS_ACTIVE).map(R::userId).collect(java.util.stream.Collectors.toSet()));
		Map<Long, List<R>> byObject = new LinkedHashMap<>();
		rows.stream().filter(r -> visible.contains(r.userId())).forEach(r -> byObject.computeIfAbsent(r.objectId(), k -> new ArrayList<>()).add(r));
		Map<Long, Detail> out = new HashMap<>();
		byObject.forEach((id, list) -> out.put(id, new Detail(list.size(), list.stream().limit(NAMES_LIMIT).map(R::name).toList(),
				viewer == null ? null : list.stream().filter(r -> r.userId() == viewer.id()).map(R::id).findFirst().orElse(null))));
		return out;
	}

	/** {@code Redmine::Reaction.editable?}: a signed-in user, the object visible, its project active. */
	public boolean editable(AccessControl access, UserAccount user, String type, long id) {
		return user != null && enabled() && target(access, user, type, id).map(t -> t.projectActive).orElse(false);
	}

	/** {@code find_or_create_by!}: the detail of the object afterwards. */
	public Detail react(AccessControl access, UserAccount user, String type, long id) {
		check(access, user, type, id);
		if (own(type, id, user.id()).isEmpty()) {
			Instant now = clock.instant();
			try {
				db.update(PreparedSql.of("insert into reactions (reactable_type, reactable_id, user_id, created_at, updated_at)"
						+ " values (?, ?, ?, ?, ?)", type, id, user.id(), now, now));
			} catch (RuntimeException e) {
				// the unique index: a reaction made at the same time (double click)
				if (own(type, id, user.id()).isEmpty()) {
					throw e;
				}
				LOG.debug("Reaction of {} to {} {} already made", user.id(), type, id);
			}
		}
		return detail(access, user, type, id);
	}

	/** {@code destroy}: the user's own reaction only; none is not an error. */
	public Detail unreact(AccessControl access, UserAccount user, String type, long id, long reactionId) {
		check(access, user, type, id);
		db.update(PreparedSql.of("delete from reactions where id = ? and reactable_type = ? and reactable_id = ? and user_id = ?",
				reactionId, type, id, user.id()));
		return detail(access, user, type, id);
	}

	public Detail detail(AccessControl access, UserAccount viewer, String type, long id) {
		return details(access, viewer, type, List.of(id)).getOrDefault(id, Detail.EMPTY);
	}

	// ---- parts ----

	private record Target(long projectId, boolean projectActive) {
	}

	private void check(AccessControl access, UserAccount user, String type, long id) {
		if (user == null || !enabled()) {
			throw new ForbiddenException();
		}
		Target t = target(access, user, type, id).orElseThrow(ForbiddenException::new);
		if (!t.projectActive()) {
			throw new ForbiddenException();
		}
	}

	private Optional<Long> own(String type, long id, long userId) {
		return db.queryOne(PreparedSql.of("select id from reactions where reactable_type = ? and reactable_id = ? and user_id = ?", type, id,
				userId), r -> r.getLong(1));
	}

	/** The object, when the user may see it ({@code REACTABLE_TYPES}: issues, journals, news and comments here). */
	private Optional<Target> target(AccessControl access, UserAccount user, String type, long id) {
		if (type.equals(MESSAGE)) {
			// Message#visible? (T-602): view_messages in the board's project
			Optional<Target> t = db.queryOne(PreparedSql.of("select p.id, p.status from messages m join boards b on b.id = m.board_id"
					+ " join projects p on p.id = b.project_id where m.id = ?", id), r -> new Target(r.getLong(1), r.getInt(2) == 1));
			if (t.isEmpty()) {
				throw new NotFoundException("message " + id);
			}
			return t.filter(x -> access.allowedTo("view_messages", x.projectId()));
		}
		if (type.equals(NEWS) || type.equals(COMMENT)) {
			// News#visible? (Comment delegates to its news): view_news in the project
			Long newsId = type.equals(NEWS) ? id : db.queryOne(PreparedSql.of("select commented_id from comments where id = ?"
					+ " and commented_type = 'News'", id), r -> r.getLong(1)).orElseThrow(() -> new NotFoundException("comment " + id));
			Optional<Target> t = db.queryOne(PreparedSql.of("select p.id, p.status from news n join projects p on p.id = n.project_id"
					+ " where n.id = ?", newsId), r -> new Target(r.getLong(1), r.getInt(2) == 1));
			if (t.isEmpty()) {
				throw new NotFoundException("news " + newsId);
			}
			return t.filter(x -> access.allowedTo("view_news", x.projectId()));
		}
		Long issueId;
		switch (type) {
			case ISSUE -> issueId = id;
			case JOURNAL -> {
				record J(long issueId, Long userId, boolean privateNotes) {
				}
				Optional<J> j = db.queryOne(PreparedSql.of("select journalized_id, user_id, private_notes from journals where id = ?"
						+ " and journalized_type = 'Issue'", id), r -> new J(r.getLong(1), r.getNullableLong(2), r.getBoolean(3)));
				if (j.isEmpty()) {
					throw new NotFoundException("journal " + id);
				}
				if (j.get().privateNotes() && (user == null || !Objects.equals(j.get().userId(), user.id()))) {
					Long pid = db.queryOne(PreparedSql.of("select project_id from issues where id = ?", j.get().issueId()), r -> r.getLong(1))
							.orElse(null);
					if (pid == null || !access.allowedTo("view_private_notes", pid)) {
						return Optional.empty();
					}
				}
				issueId = j.get().issueId();
			}
			default -> throw new NotFoundException(type);
		}
		if (db.queryOne(PreparedSql.of("select id from issues where id = ?", issueId), r -> r.getLong(1)).isEmpty()) {
			throw new NotFoundException("issue " + issueId);
		}
		SqlFragment visible = SqlFragment.join("AND", List.of(access.issueVisibleCondition(), SqlFragment.of("issues.id = ?", issueId)));
		return db.queryOne(visible.toSql("select projects.id, projects.status from issues join projects on projects.id = issues.project_id"
				+ " where"), r -> new Target(r.getLong(1), r.getInt(2) == 1));
	}

	/** {@code Principal.visible(viewer)} among the given users. */
	private Set<Long> visibleUsers(AccessControl access, UserAccount viewer, List<Long> userIds, Set<Long> active) {
		if (userIds.isEmpty()) {
			return Set.of();
		}
		if (access.admin()) {
			return new HashSet<>(userIds);
		}
		boolean all;
		if (viewer != null && !access.memberProjectIds().isEmpty()) {
			all = db.queryOne(PreparedSql.of("select count(*) from members m join projects p on p.id = m.project_id join member_roles mr"
					+ " on mr.member_id = m.id join roles r on r.id = mr.role_id where m.user_id = ? and p.status <> ?"
					+ " and r.users_visibility = 'all'", viewer.id(), AccessControl.PROJECT_ARCHIVED), r -> r.getLong(1)).orElse(0L) > 0;
		} else {
			all = db.queryOne(PreparedSql.of("select users_visibility from roles where builtin = ?", viewer == null ? 2 : 1),
					r -> r.getString(1)).map("all"::equals).orElse(false);
		}
		Set<Long> out = new HashSet<>();
		if (all) {
			out.addAll(active);
			return out;
		}
		if (viewer != null && active.contains(viewer.id())) {
			out.add(viewer.id());
		}
		List<Long> candidates = active.stream().filter(id -> !out.contains(id)).toList();
		if (!candidates.isEmpty()) {
			SqlFragment projects = access.projectCondition("view_project");
			db.queryList(SqlFragment.join("AND", List.of(projects, SqlFragment.in("m.user_id", candidates)))
					.toSql("select distinct m.user_id from members m join projects on projects.id = m.project_id where"),
					r -> r.getLong(1)).forEach(out::add);
		}
		return out;
	}
}
