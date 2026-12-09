/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.sql;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

import javax.sql.DataSource;

import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.dao.exception.DaoException;
import org.tamacat.sql.dialect.SqlDialect;

/**
 * A database: a {@link DataSource} with its {@link SqlDialect}.
 * <p>
 * Replaces the name-keyed static registries (DBAccessManager / ConnectionManager / db.xml) of
 * tamacat-dao 2.0. Instances are created explicitly, so databases can be added and removed
 * at runtime (e.g. in tests).
 *
 * <pre>
 * List&lt;Host&gt; hosts = db.queryList(sql, row -&gt; new Host(row.getLong("hostid"), row.getString("host")));
 * db.inTransaction(tx -&gt; { tx.update(a); tx.update(b); return null; });
 * </pre>
 */
public final class Database implements SqlOperations {

	private final String name;
	private final DataSource dataSource;
	private final SqlDialect dialect;
	private final JdbcExecutor executor;
	/**
	 * The transaction of this thread: while it runs, this database's other calls on the thread use
	 * its connection (as Rails does, one connection per thread). A request that reads through the
	 * database inside its transaction then needs one connection, not two: with all the pool's
	 * connections held by transactions, a second one would wait until the pool times out (T-309).
	 */
	private final ThreadLocal<Session> current = new ThreadLocal<>();

	public Database(String name, DataSource dataSource, SqlDialect dialect) {
		this(name, dataSource, dialect, Duration.ofSeconds(30), SqlListener.logging(Duration.ofSeconds(1)));
	}

	/**
	 * @param queryTimeout statement timeout; zero for none
	 * @param listener     receives every executed statement (SQL text only, never values)
	 */
	public Database(String name, DataSource dataSource, SqlDialect dialect, Duration queryTimeout, SqlListener listener) {
		this.name = Objects.requireNonNull(name, "name");
		this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
		this.dialect = Objects.requireNonNull(dialect, "dialect");
		this.executor = new JdbcExecutor(name, (int) Math.min(Integer.MAX_VALUE, queryTimeout.toSeconds()),
				Objects.requireNonNull(listener, "listener"));
	}

	public String name() {
		return name;
	}

	public DataSource dataSource() {
		return dataSource;
	}

	@Override
	public SqlDialect dialect() {
		return dialect;
	}

	/**
	 * Runs {@code work} with one connection in auto-commit mode; inside a transaction of this
	 * thread, with the transaction's connection.
	 */
	public <R> R withSession(Function<Session, R> work) {
		Session tx = current.get();
		if (tx != null) {
			return work.apply(tx);
		}
		Connection c;
		try {
			c = dataSource.getConnection();
		} catch (SQLException e) {
			throw new DaoException("[" + name + "] Cannot obtain a connection", e);
		}
		Session session = new Session(c, executor, dialect);
		try {
			return work.apply(session);
		} finally {
			session.close();
			try {
				c.close();
			} catch (SQLException ignore) {
				// returned to the pool / closed; nothing more to do
			}
		}
	}

	public <R> R inTransaction(Function<Session, R> work) {
		return inTransaction(TxOptions.DEFAULT, work);
	}

	/**
	 * Runs {@code work} in a transaction. Inside a transaction of this thread, {@code work} joins it
	 * (as a nested {@code transaction} block of Rails): it commits or rolls back with the outer one.
	 */
	public <R> R inTransaction(TxOptions options, Function<Session, R> work) {
		Session tx = current.get();
		if (tx != null) {
			return work.apply(tx);
		}
		return withSession(s -> {
			current.set(s);
			try {
				return s.inTransaction(options, work);
			} finally {
				current.remove();
			}
		});
	}

	@Override
	public <T> List<T> queryList(PreparedSql sql, RowMapper<T> mapper) {
		return withSession(s -> s.queryList(sql, mapper));
	}

	@Override
	public <T> Optional<T> queryOne(PreparedSql sql, RowMapper<T> mapper) {
		return withSession(s -> s.queryOne(sql, mapper));
	}

	@Override
	public <R> R queryWith(PreparedSql sql, ResultSetHandler<R> handler) {
		return withSession(s -> s.queryWith(sql, handler));
	}

	@Override
	public int update(PreparedSql sql) {
		return withSession(s -> s.update(sql));
	}

	@Override
	public long insertAndGetKey(PreparedSql sql) {
		return withSession(s -> s.insertAndGetKey(sql));
	}

	@Override
	public int[] batch(String sql, List<List<BindValue>> rows) {
		return withSession(s -> s.batch(sql, rows));
	}

	@Override
	public String toString() {
		return "Database[" + name + ", " + dialect.name() + "]";
	}
}
