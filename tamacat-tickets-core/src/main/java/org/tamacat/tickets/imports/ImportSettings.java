/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.imports;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.yaml.RubyYaml;

/**
 * The settings of an import ({@code imports.settings}, a YAML Hash): separator, newline,
 * wrapper, encoding, date format, notifications ("0" / "1"), the mapping of fields to columns and
 * the callbacks waiting for a row ({@code Import#add_callback}). The YAML is the same as
 * Redmine's, plus {@code ttkt_digest} (the SHA-256 of the file: the browser sends the file with
 * each request, T-502).
 */
public final class ImportSettings {

	/** {@code Import::DATE_FORMATS}. */
	public static final List<String> DATE_FORMATS = List.of("%Y-%m-%d", "%d/%m/%Y", "%m/%d/%Y", "%Y/%m/%d", "%d.%m.%Y", "%d-%m-%Y");

	public String separator = ",";
	public String newline = "";
	public String wrapper = "\"";
	public String encoding = "UTF-8";
	public String dateFormat = DATE_FORMATS.get(0);
	public String notifications = "0";
	public Map<String, String> mapping = new LinkedHashMap<>();
	/** callbacks by position (Long) or unique id (String): [name, [args]] */
	public Map<Object, List<List<Object>>> callbacks;
	public String digest;

	/** Whether the mapping has a unique id column ({@code use_unique_id?}). */
	public boolean useUniqueId() {
		return !CsvFile.blank(mapping.get("unique_id"));
	}

	public boolean notifies() {
		return "1".equals(notifications) || "true".equals(notifications);
	}

	/**
	 * Checks the values a user may choose on the settings page: the separators and wrappers of the
	 * page, an encoding of {@link CsvFile#ENCODINGS}, a date format of {@link #DATE_FORMATS}.
	 */
	public ImportSettings validate() {
		ValidationException.Collector c = new ValidationException.Collector();
		c.check(List.of(",", ";").contains(separator), "separator", "error.inclusion");
		c.check(List.of("\"", "'").contains(wrapper), "wrapper", "error.inclusion");
		c.check(List.of("", "\r\n").contains(newline), "newline", "error.inclusion");
		c.check(CsvFile.charset(encoding) != null, "encoding", "error.inclusion");
		c.check(DATE_FORMATS.contains(dateFormat), "date_format", "error.inclusion");
		c.check(List.of("0", "1").contains(notifications), "notifications", "error.inclusion");
		c.throwIfAny();
		return this;
	}

	public String toYaml() {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("separator", separator);
		m.put("newline", newline);
		m.put("wrapper", wrapper);
		m.put("encoding", encoding);
		m.put("date_format", dateFormat);
		m.put("notifications", notifications);
		m.put("mapping", new LinkedHashMap<>(mapping));
		if (callbacks != null) {
			m.put("callbacks", callbacks);
		}
		if (digest != null) {
			m.put("ttkt_digest", digest);
		}
		return RubyYaml.dump(m);
	}

	@SuppressWarnings("unchecked")
	public static ImportSettings fromYaml(String yaml) {
		ImportSettings s = new ImportSettings();
		Object o = yaml == null || yaml.isBlank() ? null : RubyYaml.load(yaml);
		if (!(o instanceof Map<?, ?> m)) {
			return s;
		}
		s.separator = str(m.get("separator"), s.separator);
		s.newline = str(m.get("newline"), s.newline);
		s.wrapper = str(m.get("wrapper"), s.wrapper);
		s.encoding = str(m.get("encoding"), s.encoding);
		s.dateFormat = str(m.get("date_format"), s.dateFormat);
		s.notifications = str(m.get("notifications"), s.notifications);
		s.digest = str(m.get("ttkt_digest"), null);
		if (m.get("mapping") instanceof Map<?, ?> mapping) {
			mapping.forEach((k, v) -> s.mapping.put(String.valueOf(k), v == null ? "" : String.valueOf(v)));
		}
		if (m.get("callbacks") instanceof Map<?, ?> cbs) {
			s.callbacks = new LinkedHashMap<>();
			cbs.forEach((k, v) -> {
				List<List<Object>> list = new ArrayList<>();
				if (v instanceof List<?> l) {
					for (Object x : l) {
						if (x instanceof List<?> pair) {
							list.add(new ArrayList<>((List<Object>) pair));
						}
					}
				}
				s.callbacks.put(k instanceof Number n ? (Object) n.longValue() : String.valueOf(k), list);
			});
		}
		return s;
	}

	private static String str(Object v, String def) {
		return v == null ? def : String.valueOf(v);
	}
}
