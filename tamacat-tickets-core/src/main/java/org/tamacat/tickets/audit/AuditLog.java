/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.audit;

import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.tickets.common.LogText;
import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;

/**
 * The audit log (T-307, DESIGN.md 6): administration changes and authentication events, in the
 * extension table {@code ttkt_audit_log} (migration V003), or in memory when the extension tables
 * cannot be written (pure compatibility or read-only mode: the events since the start only).
 * Every event is also written to the "Audit" logger. Details must not hold secrets.
 */
public interface AuditLog {

	Logger LOG = LoggerFactory.getLogger("Audit");

	/** Kinds of events. */
	String AUTH = "auth";
	String ADMIN = "admin";

	enum Result {
		SUCCESS, FAILURE, DENIED
	}

	/** Who did it: the user (null before signing in), the login given, the client address. */
	record Actor(Long userId, String login, String remoteIp) {
	}

	/** One event to record. */
	record Event(String category, String action, String targetType, String targetId, Map<String, ?> detail) {
		public Event {
			Objects.requireNonNull(category, "category");
			Objects.requireNonNull(action, "action");
			detail = detail == null ? Map.of() : Map.copyOf(detail);
		}
	}

	/** A recorded event; {@code detail} is the JSON text (or null). */
	record Entry(long id, Instant occurredAt, Long userId, String login, String remoteIp, String category, String action,
			String targetType, String targetId, String result, String detail) {
	}

	/** Search conditions (null: any), ignoring case: {@code login} matches the start, {@code action} any part. */
	record Query(String login, String category, String action, String result, Instant from, Instant to, int offset, int limit) {
		public Query {
			offset = Math.max(0, offset);
			limit = Math.clamp(limit, 1, 500);
		}
	}

	record Page(long total, List<Entry> entries) {
	}

	/** Events are kept this long by default ({@code audit.retention-days}). */
	Duration DEFAULT_RETENTION = Duration.ofDays(365);

	void record(Actor actor, Event event, Result result);

	/** Newest first. */
	Page search(Query query);

	/** False when the events are kept in memory only. */
	boolean persistent();

	/** The detail as a JSON object: strings, numbers, booleans and lists of them. */
	static String json(Map<String, ?> detail) {
		if (detail == null || detail.isEmpty()) {
			return null;
		}
		StringBuilder sb = new StringBuilder("{");
		new java.util.TreeMap<>(detail).forEach((k, v) -> {
			if (sb.length() > 1) {
				sb.append(',');
			}
			quote(sb, k);
			sb.append(':');
			value(sb, v);
		});
		String s = sb.append('}').toString();
		return s.length() <= 2000 ? s : s.substring(0, 1997) + "...";
	}

	private static void value(StringBuilder sb, Object v) {
		if (v == null) {
			sb.append("null");
		} else if (v instanceof Number || v instanceof Boolean) {
			sb.append(v);
		} else if (v instanceof Iterable<?> list) {
			sb.append('[');
			boolean first = true;
			for (Object o : list) {
				if (!first) {
					sb.append(',');
				}
				value(sb, o);
				first = false;
			}
			sb.append(']');
		} else {
			quote(sb, v.toString());
		}
	}

	private static void quote(StringBuilder sb, String s) {
		sb.append('"');
		for (char c : s.toCharArray()) {
			switch (c) {
			case '"' -> sb.append("\\\"");
			case '\\' -> sb.append("\\\\");
			case '\n' -> sb.append("\\n");
			case '\r' -> sb.append("\\r");
			case '\t' -> sb.append("\\t");
			default -> {
				if (c < 0x20 || c == '<' || c == '>' || c == '&') {
					sb.append(String.format("\\u%04x", (int) c));
				} else {
					sb.append(c);
				}
			}
			}
		}
		sb.append('"');
	}

	private static String cut(String s, int max) {
		return s == null || s.length() <= max ? s : s.substring(0, max);
	}

	private static void log(Actor a, Event e, Result r) {
		LOG.info("{} {} {} {}:{} by {} (user {}, {}) {}", LogText.of(e.category()), LogText.of(e.action()), r, LogText.of(e.targetType()),
				LogText.of(e.targetId()), LogText.of(a.login()), a.userId(), LogText.of(a.remoteIp()), LogText.of(e.detail()));
	}

	/** In the extension table (migration V003); events older than the retention are removed once a day. */
	final class Db implements AuditLog {
		private final Database db;
		private final Clock clock;
		private final Duration retention;
		private volatile Instant purged = Instant.EPOCH;

		public Db(Database db, Clock clock, Duration retention) {
			this.db = Objects.requireNonNull(db, "db");
			this.clock = Objects.requireNonNull(clock, "clock");
			this.retention = Objects.requireNonNull(retention, "retention");
		}

		@Override
		public void record(Actor a, Event e, Result r) {
			log(a, e, r);
			Instant now = clock.instant();
			try {
				String json = json(e.detail());
				db.update(PreparedSql.of("insert into ttkt_audit_log (occurred_at, user_id, login, remote_ip, category, action,"
						+ " target_type, target_id, result, detail) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", now,
						a.userId() == null ? BindValue.ofNull(Types.INTEGER) : a.userId(), str(cut(a.login(), 255)), str(cut(a.remoteIp(), 45)),
						e.category(), cut(e.action(), 100), str(cut(e.targetType(), 40)), str(cut(e.targetId(), 255)), r.name(), str(json)));
				if (purged.plus(Duration.ofDays(1)).isBefore(now)) {
					purged = now;
					purge(now);
				}
			} catch (RuntimeException ex) {
				LOG.error("Could not write the audit log", ex);
			}
		}

		/** Removes the events older than the retention. */
		public int purge(Instant now) {
			return db.update(PreparedSql.of("delete from ttkt_audit_log where occurred_at < ?", now.minus(retention)));
		}

		private static Object str(String s) {
			return s == null ? BindValue.ofNull(Types.VARCHAR) : s;
		}

		@Override
		public Page search(Query q) {
			StringBuilder where = new StringBuilder(" where 1 = 1");
			List<Object> params = new ArrayList<>();
			if (q.login() != null && !q.login().isBlank()) {
				where.append(" and lower(login) like ? escape '!'");
				params.add(like(q.login()));
			}
			if (q.action() != null && !q.action().isBlank()) {
				where.append(" and lower(action) like ? escape '!'");
				params.add("%" + like(q.action()));
			}
			if (q.category() != null && !q.category().isBlank()) {
				where.append(" and category = ?");
				params.add(q.category());
			}
			if (q.result() != null && !q.result().isBlank()) {
				where.append(" and result = ?");
				params.add(q.result());
			}
			if (q.from() != null) {
				where.append(" and occurred_at >= ?");
				params.add(q.from());
			}
			if (q.to() != null) {
				where.append(" and occurred_at < ?");
				params.add(q.to());
			}
			long total = db.queryOne(PreparedSql.of("select count(*) from ttkt_audit_log" + where, params.toArray()), r -> r.getLong(1)).orElse(0L);
			List<Entry> entries = db.queryList(PreparedSql.of("select id, occurred_at, user_id, login, remote_ip, category, action,"
					+ " target_type, target_id, result, detail from ttkt_audit_log" + where + " order by occurred_at desc, id desc limit "
					+ q.limit() + " offset " + q.offset(), params.toArray()),
					r -> new Entry(r.getLong("id"), r.getInstant("occurred_at"), r.getNullableLong("user_id"), r.getString("login"),
							r.getString("remote_ip"), r.getString("category"), r.getString("action"), r.getString("target_type"),
							r.getString("target_id"), r.getString("result"), r.getString("detail")));
			return new Page(total, entries);
		}

		private static String like(String s) {
			return s.strip().toLowerCase(Locale.ROOT).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
		}

		@Override
		public boolean persistent() {
			return true;
		}
	}

	/** In memory: the newest {@code capacity} events since the start. */
	final class Memory implements AuditLog {
		private final Clock clock;
		private final int capacity;
		private final Deque<Entry> entries = new ArrayDeque<>();
		private long seq;

		public Memory(Clock clock, int capacity) {
			this.clock = Objects.requireNonNull(clock, "clock");
			this.capacity = capacity;
		}

		@Override
		public synchronized void record(Actor a, Event e, Result r) {
			log(a, e, r);
			entries.addFirst(new Entry(++seq, clock.instant(), a.userId(), cut(a.login(), 255), cut(a.remoteIp(), 45), e.category(),
					cut(e.action(), 100), cut(e.targetType(), 40), cut(e.targetId(), 255), r.name(), json(e.detail())));
			while (entries.size() > capacity) {
				entries.removeLast();
			}
		}

		@Override
		public synchronized Page search(Query q) {
			Predicate<Entry> p = x -> starts(x.login(), q.login())
					&& (blank(q.action()) || x.action().toLowerCase(Locale.ROOT).contains(q.action().strip().toLowerCase(Locale.ROOT)))
					&& (blank(q.category()) || q.category().equals(x.category())) && (blank(q.result()) || q.result().equals(x.result()))
					&& (q.from() == null || !x.occurredAt().isBefore(q.from())) && (q.to() == null || x.occurredAt().isBefore(q.to()));
			List<Entry> all = entries.stream().filter(p).toList();
			return new Page(all.size(), all.stream().skip(q.offset()).limit(q.limit()).toList());
		}

		private static boolean blank(String s) {
			return s == null || s.isBlank();
		}

		private static boolean starts(String value, String prefix) {
			return blank(prefix) || value != null && value.toLowerCase(Locale.ROOT).startsWith(prefix.strip().toLowerCase(Locale.ROOT));
		}

		@Override
		public boolean persistent() {
			return false;
		}
	}

	/** A detail map that keeps the given order (for the callers' convenience). */
	static Map<String, Object> detail(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i + 1 < kv.length; i += 2) {
			if (kv[i + 1] != null) {
				m.put(kv[i].toString(), kv[i + 1]);
			}
		}
		return m;
	}
}
