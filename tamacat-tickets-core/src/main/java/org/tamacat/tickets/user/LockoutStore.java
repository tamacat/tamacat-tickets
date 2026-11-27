/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;

/**
 * Where sign-in failures are counted: the extension tables ({@code ttkt_login_failures},
 * {@code ttkt_login_attempts}), or memory when they cannot be used (pure compatibility or
 * read-only mode; per process, lost at restart).
 */
public interface LockoutStore {

	/** Until when the account is locked, or null. */
	Instant lockedUntil(long userId);

	/** Failed sign-ins from the address since {@code since}. */
	int failuresFromAddress(String clientIp, Instant since);

	/** Counts a wrong password; locks the account when the policy says so. */
	void recordFailure(Long userId, String login, String clientIp, Instant now, LoginPolicy policy);

	/** A successful sign-in clears the account's count. */
	void recordSuccess(long userId, String login, String clientIp, Instant now);

	/** How long sign-in attempts are kept. */
	Duration RETENTION = Duration.ofDays(7);

	/** In the extension tables (migration V001). */
	final class Db implements LockoutStore {
		private final Database db;

		public Db(Database db) {
			this.db = Objects.requireNonNull(db, "db");
		}

		@Override
		public Instant lockedUntil(long userId) {
			return db.queryOne(PreparedSql.of("select locked_until from ttkt_login_failures where user_id = ?", userId),
					r -> r.getInstant("locked_until")).orElse(null);
		}

		@Override
		public int failuresFromAddress(String clientIp, Instant since) {
			if (clientIp == null) {
				return 0;
			}
			return db.queryOne(PreparedSql.of("select count(*) from ttkt_login_attempts where client_ip = ? and success = ?"
					+ " and attempted_at >= ?", clientIp, false, since), r -> r.getInt(1)).orElse(0);
		}

		@Override
		public void recordFailure(Long userId, String login, String clientIp, Instant now, LoginPolicy policy) {
			db.inTransaction(tx -> {
				insertAttempt(tx, login, clientIp, false, now);
				if (userId != null) {
					int failures = tx.queryOne(PreparedSql.of("select failure_count from ttkt_login_failures where user_id = ?"
							+ " for update", userId), r -> r.getInt(1)).orElse(0) + 1;
					Instant lock = policy.maxFailures() > 0 && failures >= policy.maxFailures()
							? now.plus(policy.lockDuration()).truncatedTo(ChronoUnit.SECONDS) : null;
					int count = lock == null ? failures : 0;
					int updated = tx.update(PreparedSql.of("update ttkt_login_failures set failure_count = ?, locked_until = ?,"
							+ " updated_at = ? where user_id = ?", count, lockValue(lock), now, userId));
					if (updated == 0) {
						tx.update(PreparedSql.of("insert into ttkt_login_failures (user_id, failure_count, locked_until, updated_at)"
								+ " values (?, ?, ?, ?)", userId, count, lockValue(lock), now));
					}
				}
				return null;
			});
		}

		@Override
		public void recordSuccess(long userId, String login, String clientIp, Instant now) {
			db.inTransaction(tx -> {
				insertAttempt(tx, login, clientIp, true, now);
				tx.update(PreparedSql.of("delete from ttkt_login_failures where user_id = ?", userId));
				return null;
			});
		}

		private static Object lockValue(Instant lock) {
			return lock == null ? org.tamacat.dao.BindValue.ofNull(java.sql.Types.TIMESTAMP) : lock;
		}

		private static void insertAttempt(org.tamacat.sql.SqlOperations tx, String login, String clientIp, boolean success,
				Instant now) {
			String l = login.length() > 255 ? login.substring(0, 255) : login;
			tx.update(PreparedSql.of("insert into ttkt_login_attempts (login, client_ip, success, attempted_at)"
					+ " values (?, ?, ?, ?)", l, clientIp == null ? org.tamacat.dao.BindValue.ofNull(java.sql.Types.VARCHAR)
							: clientIp, success, now));
			tx.update(PreparedSql.of("delete from ttkt_login_attempts where attempted_at < ?", now.minus(RETENTION)));
		}
	}

	/** In memory (per process). */
	final class Memory implements LockoutStore {
		private record Account(int failures, Instant lockedUntil) {
		}

		private final Map<Long, Account> accounts = new HashMap<>();
		private final Map<String, Deque<Instant>> addresses = new HashMap<>();

		@Override
		public synchronized Instant lockedUntil(long userId) {
			Account a = accounts.get(userId);
			return a == null ? null : a.lockedUntil();
		}

		@Override
		public synchronized int failuresFromAddress(String clientIp, Instant since) {
			Deque<Instant> d = clientIp == null ? null : addresses.get(clientIp);
			if (d == null) {
				return 0;
			}
			d.removeIf(t -> t.isBefore(since));
			return d.size();
		}

		@Override
		public synchronized void recordFailure(Long userId, String login, String clientIp, Instant now, LoginPolicy policy) {
			if (clientIp != null) {
				Deque<Instant> d = addresses.computeIfAbsent(clientIp, k -> new ArrayDeque<>());
				d.addLast(now);
				while (d.size() > 1000) {
					d.removeFirst();
				}
			}
			if (userId != null) {
				Account a = accounts.getOrDefault(userId, new Account(0, null));
				int failures = a.failures() + 1;
				boolean lock = policy.maxFailures() > 0 && failures >= policy.maxFailures();
				accounts.put(userId, lock ? new Account(0, now.plus(policy.lockDuration())) : new Account(failures, a.lockedUntil()));
			}
		}

		@Override
		public synchronized void recordSuccess(long userId, String login, String clientIp, Instant now) {
			accounts.remove(userId);
		}
	}
}
