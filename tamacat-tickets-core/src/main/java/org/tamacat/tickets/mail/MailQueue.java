/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.mail;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;

/**
 * The mails waiting to be sent: the extension table {@code ttkt_mail_queue} (migration V002), or
 * memory when the extension tables cannot be used (pure compatibility or read-only mode; per
 * process, lost at restart, as Redmine's own in-process queue).
 */
public interface MailQueue {

	/** A queued mail; {@code attempts} counts the failed sends so far. */
	record Entry(long id, MailMessage message, int attempts) {
	}

	/** Counts by status ({@code queued}, {@code sent}, {@code failed}). */
	record Stats(long queued, long sent, long failed) {
	}

	String QUEUED = "queued";
	String SENT = "sent";
	String FAILED = "failed";

	/** Sends are tried this many times; then the mail is marked failed. */
	int MAX_ATTEMPTS = 5;

	/** Sent mails are kept this long, failed ones {@link #FAILED_RETENTION}. */
	Duration SENT_RETENTION = Duration.ofDays(7);
	Duration FAILED_RETENTION = Duration.ofDays(30);

	void enqueue(List<MailMessage> messages, Instant now);

	/** Mails due at {@code now}, oldest first. */
	List<Entry> due(Instant now, int max);

	void sent(long id, Instant now);

	/** A failed send: tried again after a delay, or marked failed after {@link #MAX_ATTEMPTS}. */
	void failed(long id, String error, Instant now);

	/** Removes old sent and failed mails. */
	void purge(Instant now);

	Stats stats();

	/** The delay before the next attempt after {@code attempts} failures. */
	static Duration retryDelay(int attempts) {
		return switch (attempts) {
		case 1 -> Duration.ofMinutes(1);
		case 2 -> Duration.ofMinutes(5);
		case 3 -> Duration.ofMinutes(30);
		default -> Duration.ofHours(2);
		};
	}

	static String truncate(String s, int max) {
		if (s == null) {
			return null;
		}
		return s.length() <= max ? s : s.substring(0, max);
	}

	/** In the extension table (migration V002). */
	final class Db implements MailQueue {
		private final Database db;

		public Db(Database db) {
			this.db = Objects.requireNonNull(db, "db");
		}

		@Override
		public void enqueue(List<MailMessage> messages, Instant now) {
			for (MailMessage m : messages) {
				StringBuilder headers = new StringBuilder();
				m.headers().forEach((k, v) -> headers.append(k).append(": ").append(v.replaceAll("[\r\n]+", " ")).append('\n'));
				db.insertAndGetKey(PreparedSql.of("insert into ttkt_mail_queue (event, user_id, recipients, sender, subject, headers,"
						+ " body_text, body_html, status, attempts, next_attempt_at, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
						m.event(), m.userId() == null ? BindValue.ofNull(java.sql.Types.INTEGER) : m.userId(), String.join("\n", m.to()),
						truncate(m.from(), 500), truncate(m.subject(), 1000), headers.toString(), m.text(),
						m.html() == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : m.html(), QUEUED, 0, now, now));
			}
		}

		@Override
		public List<Entry> due(Instant now, int max) {
			return db.queryList(PreparedSql.of("select id, event, user_id, recipients, sender, subject, headers, body_text, body_html, attempts"
					+ " from ttkt_mail_queue where status = ? and next_attempt_at <= ? order by next_attempt_at, id limit " + Math.max(1, max),
					QUEUED, now), r -> {
						Map<String, String> headers = new LinkedHashMap<>();
						for (String line : r.getString("headers").split("\n")) {
							int i = line.indexOf(": ");
							if (i > 0) {
								headers.put(line.substring(0, i), line.substring(i + 2));
							}
						}
						Long userId = r.getNullableLong("user_id");
						List<String> to = Arrays.stream(r.getString("recipients").split("\n")).filter(s -> !s.isBlank()).toList();
						return new Entry(r.getLong("id"), new MailMessage(r.getString("event"), userId, to, r.getString("sender"),
								r.getString("subject"), headers, r.getString("body_text"), r.getString("body_html")), r.getInt("attempts"));
					});
		}

		@Override
		public void sent(long id, Instant now) {
			db.update(PreparedSql.of("update ttkt_mail_queue set status = ?, sent_at = ?, last_error = null where id = ?", SENT, now, id));
		}

		@Override
		public void failed(long id, String error, Instant now) {
			int attempts = db.queryOne(PreparedSql.of("select attempts from ttkt_mail_queue where id = ?", id), r -> r.getInt(1)).orElse(0) + 1;
			if (attempts >= MAX_ATTEMPTS) {
				db.update(PreparedSql.of("update ttkt_mail_queue set status = ?, attempts = ?, last_error = ? where id = ?", FAILED, attempts,
						truncate(error, 1000), id));
			} else {
				db.update(PreparedSql.of("update ttkt_mail_queue set attempts = ?, last_error = ?, next_attempt_at = ? where id = ?", attempts,
						truncate(error, 1000), now.plus(retryDelay(attempts)), id));
			}
		}

		@Override
		public void purge(Instant now) {
			db.update(PreparedSql.of("delete from ttkt_mail_queue where status = ? and sent_at < ?", SENT, now.minus(SENT_RETENTION)));
			db.update(PreparedSql.of("delete from ttkt_mail_queue where status = ? and created_at < ?", FAILED, now.minus(FAILED_RETENTION)));
		}

		@Override
		public Stats stats() {
			Map<String, Long> n = new LinkedHashMap<>();
			db.queryList(PreparedSql.of("select status, count(*) from ttkt_mail_queue group by status"), r -> {
				n.put(r.getString(1), r.getLong(2));
				return null;
			});
			return new Stats(n.getOrDefault(QUEUED, 0L), n.getOrDefault(SENT, 0L), n.getOrDefault(FAILED, 0L));
		}
	}

	/** In memory: when the extension tables cannot be used. */
	final class Memory implements MailQueue {
		private static final class Item {
			final long id;
			final MailMessage message;
			final Instant createdAt;
			String status = QUEUED;
			int attempts;
			Instant next;
			Instant sentAt;

			Item(long id, MailMessage message, Instant now) {
				this.id = id;
				this.message = message;
				this.createdAt = now;
				this.next = now;
			}
		}

		private final List<Item> items = new ArrayList<>();
		private long nextId = 1;

		@Override
		public synchronized void enqueue(List<MailMessage> messages, Instant now) {
			for (MailMessage m : messages) {
				items.add(new Item(nextId++, m, now));
			}
		}

		@Override
		public synchronized List<Entry> due(Instant now, int max) {
			return items.stream().filter(i -> i.status.equals(QUEUED) && !i.next.isAfter(now))
					.sorted(Comparator.comparing((Item i) -> i.next).thenComparingLong(i -> i.id)).limit(Math.max(1, max))
					.map(i -> new Entry(i.id, i.message, i.attempts)).toList();
		}

		private Item find(long id) {
			return items.stream().filter(i -> i.id == id).findFirst().orElse(null);
		}

		@Override
		public synchronized void sent(long id, Instant now) {
			Item i = find(id);
			if (i != null) {
				i.status = SENT;
				i.sentAt = now;
			}
		}

		@Override
		public synchronized void failed(long id, String error, Instant now) {
			Item i = find(id);
			if (i != null) {
				i.attempts++;
				if (i.attempts >= MAX_ATTEMPTS) {
					i.status = FAILED;
				} else {
					i.next = now.plus(retryDelay(i.attempts));
				}
			}
		}

		@Override
		public synchronized void purge(Instant now) {
			items.removeIf(i -> (i.status.equals(SENT) && i.sentAt.isBefore(now.minus(SENT_RETENTION)))
					|| (i.status.equals(FAILED) && i.createdAt.isBefore(now.minus(FAILED_RETENTION))));
		}

		@Override
		public synchronized Stats stats() {
			return new Stats(items.stream().filter(i -> i.status.equals(QUEUED)).count(), items.stream().filter(i -> i.status.equals(SENT)).count(),
					items.stream().filter(i -> i.status.equals(FAILED)).count());
		}
	}
}
