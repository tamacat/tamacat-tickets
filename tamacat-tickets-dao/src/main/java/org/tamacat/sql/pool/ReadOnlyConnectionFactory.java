/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.sql.pool;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

/**
 * Opens connections that stay read-only: each physical connection is set read-only once and
 * {@code setReadOnly} calls are ignored afterwards, so neither a read-only transaction ending
 * nor the pool's reset on return can make it writable again.
 * <p>
 * MySQL Connector/J sends {@code SET SESSION TRANSACTION READ ONLY}, so the server rejects
 * writes. H2 treats {@code setReadOnly} as a hint and does not enforce it.
 */
public final class ReadOnlyConnectionFactory implements ConnectionFactory {

	private final ConnectionFactory delegate;

	public ReadOnlyConnectionFactory(ConnectionFactory delegate) {
		this.delegate = Objects.requireNonNull(delegate, "delegate");
	}

	@Override
	public Connection create() throws SQLException {
		Connection physical = delegate.create();
		try {
			physical.setReadOnly(true);
		} catch (SQLException | RuntimeException e) {
			physical.close();
			throw e;
		}
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] { Connection.class },
				(proxy, method, args) -> switch (method.getName()) {
					case "setReadOnly" -> null;
					case "isReadOnly" -> true;
					case "equals" -> proxy == args[0];
					case "hashCode" -> System.identityHashCode(proxy);
					case "toString" -> "ReadOnly[" + physical + "]";
					default -> {
						try {
							yield method.invoke(physical, args);
						} catch (InvocationTargetException e) {
							throw e.getCause();
						}
					}
				});
	}

	@Override
	public String toString() {
		return "ReadOnly[" + delegate + "]";
	}
}
