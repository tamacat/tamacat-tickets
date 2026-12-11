/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.imports;

import java.io.Serial;

/**
 * A file that cannot be imported with its settings ({@code ImportsController#settings}): not valid
 * in the encoding ({@code error_invalid_file_encoding}), not a CSV file for the settings
 * ({@code error_invalid_csv_file_or_settings} with Ruby's message) or without data
 * ({@code error_no_data_in_file}). {@link #key()} is the message key, {@link #value()} its argument.
 */
public final class ImportFileException extends RuntimeException {

	@Serial
	private static final long serialVersionUID = 1L;

	private final String key;
	private final String value;

	private ImportFileException(String key, String value) {
		super(key + ": " + value);
		this.key = key;
		this.value = value;
	}

	public static ImportFileException encoding(String encoding) {
		return new ImportFileException("error.import.invalidEncoding", encoding);
	}

	public static ImportFileException csv(String message) {
		return new ImportFileException("error.import.invalidCsv", message);
	}

	public static ImportFileException noData() {
		return new ImportFileException("error.import.noData", null);
	}

	public String key() {
		return key;
	}

	public String value() {
		return value;
	}
}
