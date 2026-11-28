/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.sql;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * Typed, null-aware access to the current row of a {@link ResultSet}.
 */
public final class Row {

	private final ResultSet rs;

	Row(ResultSet rs) {
		this.rs = rs;
	}

	public String getString(String column) throws SQLException {
		return rs.getString(column);
	}

	/** 0 for SQL NULL (JDBC semantics). */
	public long getLong(String column) throws SQLException {
		return rs.getLong(column);
	}

	public Long getNullableLong(String column) throws SQLException {
		long v = rs.getLong(column);
		return rs.wasNull() ? null : v;
	}

	/** 0 for SQL NULL (JDBC semantics). */
	public int getInt(String column) throws SQLException {
		return rs.getInt(column);
	}

	public Integer getNullableInt(String column) throws SQLException {
		int v = rs.getInt(column);
		return rs.wasNull() ? null : v;
	}

	/** By 1-based column index (for unnamed expressions such as {@code count(*)}). */
	public String getString(int index) throws SQLException {
		return rs.getString(index);
	}

	public long getLong(int index) throws SQLException {
		return rs.getLong(index);
	}

	public int getInt(int index) throws SQLException {
		return rs.getInt(index);
	}

	public Long getNullableLong(int index) throws SQLException {
		long v = rs.getLong(index);
		return rs.wasNull() ? null : v;
	}

	public byte[] getBytes(int index) throws SQLException {
		return rs.getBytes(index);
	}

	public boolean getBoolean(String column) throws SQLException {
		return rs.getBoolean(column);
	}

	public boolean getBoolean(int index) throws SQLException {
		return rs.getBoolean(index);
	}

	/** A number column as double (0 for NULL, as JDBC). */
	public double getDouble(String column) throws SQLException {
		return rs.getDouble(column);
	}

	public double getDouble(int index) throws SQLException {
		return rs.getDouble(index);
	}

	public BigDecimal getBigDecimal(String column) throws SQLException {
		return rs.getBigDecimal(column);
	}

	/** A date-time column read as a UTC wall-clock value (the inverse of {@code BindValue.of(Instant)}). */
	public Instant getInstant(String column) throws SQLException {
		LocalDateTime t = rs.getObject(column, LocalDateTime.class);
		return t == null ? null : t.toInstant(ZoneOffset.UTC);
	}

	/** A date column, without a time zone (java.sql.Date would shift it by the JVM's zone). */
	public java.time.LocalDate getLocalDate(String column) throws SQLException {
		return rs.getObject(column, java.time.LocalDate.class);
	}

	public java.time.LocalDate getLocalDate(int index) throws SQLException {
		return rs.getObject(index, java.time.LocalDate.class);
	}

	public Integer getNullableInt(int index) throws SQLException {
		int v = rs.getInt(index);
		return rs.wasNull() ? null : v;
	}

	/** For integer columns holding seconds since the epoch. */
	public Instant getEpochSecond(String column) throws SQLException {
		long v = rs.getLong(column);
		return rs.wasNull() ? null : Instant.ofEpochSecond(v);
	}

	public byte[] getBytes(String column) throws SQLException {
		return rs.getBytes(column);
	}

	/** The underlying result set, for column types not covered here. Do not advance it. */
	public ResultSet resultSet() {
		return rs;
	}
}
