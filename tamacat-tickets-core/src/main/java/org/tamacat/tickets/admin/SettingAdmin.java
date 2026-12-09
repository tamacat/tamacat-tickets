/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.admin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.yaml.RubySymbol;
import org.tamacat.tickets.yaml.RubyYaml;
import org.tamacat.tickets.yaml.UnsupportedYamlException;

/**
 * Settings (T-301, Redmine's {@code SettingsController#edit} and {@code Setting}): the
 * application settings of Redmine 7.0.3 ({@code redmine-7.0.3-settings.yml}), their current
 * values, and saving a form of them ({@code Setting.set_all_from_params}): validated first (the
 * regular expressions of the mail handler, the sender address, the due date offset), then one
 * row per setting, a serialized one in YAML; an integer setting with a value that is not an
 * integer is not saved.
 */
public final class SettingAdmin {

	/** A setting of Redmine's {@code config/settings.yml}. */
	public record Definition(String name, Object defaultValue, boolean serialized, String format, boolean securityNotifications) {
	}

	private static final Map<String, Definition> CATALOG = load();
	private static final Pattern INTEGER = Pattern.compile("\\A[+-]?\\d+\\z");
	private static final Pattern MAIL = Pattern.compile("\\A[a-zA-Z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?"
			+ "(?:\\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)*\\z");
	private static final Pattern ANGLE = Pattern.compile("<([^<>]*)>\\s*\\z");

	private final Database db;
	private final Clock clock;

	public SettingAdmin(Database db, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	private static Map<String, Definition> load() {
		String name = "/org/tamacat/tickets/setting/redmine-7.0.3-settings.yml";
		try (InputStream in = SettingAdmin.class.getResourceAsStream(name)) {
			if (in == null) {
				throw new IllegalStateException("Missing resource " + name);
			}
			Map<String, Definition> out = new LinkedHashMap<>();
			if (RubyYaml.load(new String(in.readAllBytes(), StandardCharsets.UTF_8)) instanceof Map<?, ?> m) {
				m.forEach((k, v) -> {
					Map<?, ?> o = v instanceof Map<?, ?> x ? x : Map.of();
					out.put(String.valueOf(k), new Definition(String.valueOf(k), o.get("default"), Boolean.TRUE.equals(o.get("serialized")),
							o.get("format") == null ? null : String.valueOf(o.get("format")), Boolean.TRUE.equals(o.get("security_notifications"))));
				});
			}
			return Collections.unmodifiableMap(out);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	/** {@code Setting.<name>}: the stored value, else Redmine's default ("" when none). */
	public static String value(SettingsRepository settings, String name) {
		return settings.raw(name).orElseGet(() -> {
			Definition d = catalog().get(name);
			return d == null || d.defaultValue() == null ? "" : String.valueOf(d.defaultValue());
		});
	}

	public static Map<String, Definition> catalog() {
		return CATALOG;
	}

	/**
	 * The value of each setting as Setting[name] gives it: a serialized one read from YAML, else
	 * the text (the default when there is no row, as text).
	 */
	public Map<String, Object> values() {
		Map<String, String> rows = new LinkedHashMap<>();
		db.queryList(PreparedSql.of("select name, `value` from settings order by id"), r -> rows.put(r.getString(1), r.getString(2)));
		Map<String, Object> out = new LinkedHashMap<>();
		CATALOG.forEach((name, d) -> out.put(name, value(d, rows.containsKey(name) ? rows.get(name) : null, !rows.containsKey(name))));
		return out;
	}

	private static Object value(Definition d, String raw, boolean missing) {
		if (missing) {
			return d.serialized() ? d.defaultValue() : d.defaultValue() == null ? "" : String.valueOf(d.defaultValue());
		}
		if (d.serialized() && raw != null) {
			try {
				return RubyYaml.load(raw);
			} catch (UnsupportedYamlException e) {
				return raw;
			}
		}
		return raw == null ? "" : raw;
	}

	/**
	 * {@code POST /settings/edit}: the settings of the form. Errors are given per setting (as
	 * Redmine shows them) and nothing is saved then.
	 */
	public void save(Map<String, Object> params) {
		save(params, null, null);
	}

	/**
	 * As {@link #save(Map)}, by an administrator: turning two-factor authentication off sends each
	 * user who had it the security notification from {@code senderId} (T-305).
	 */
	public void save(Map<String, Object> params, Long senderId, String remoteIp) {
		this.senderId = senderId;
		this.remoteIp = remoteIp;
		Map<String, Object> settings = new LinkedHashMap<>(params);
		if ("0".equals(String.valueOf(settings.get("default_issue_due_date_offset_enabled")))) {
			settings.put("default_issue_due_date_offset", "");
		}
		ValidationException.Collector errors = new ValidationException.Collector();
		validate(settings, errors);
		errors.throwIfAny();
		List<String> changes = new ArrayList<>();
		for (var e : settings.entrySet()) {
			Definition d = CATALOG.get(e.getKey());
			if (d == null) {
				continue;
			}
			if (set(d, fromParams(d.name(), e.getValue())) && d.securityNotifications()) {
				changes.add(d.name());
			}
		}
		if (!changes.isEmpty()) {
			// Mailer.deliver_settings_updated: each active administrator (T-305)
			org.tamacat.tickets.mail.MailEvents.add(new org.tamacat.tickets.mail.MailEvents.SettingsUpdated(senderId, List.copyOf(changes), remoteIp));
		}
	}

	private void validate(Map<String, Object> s, ValidationException.Collector errors) {
		String[][] regexFields = { { "mail_handler_enable_regex_delimiters", "mail_handler_body_delimiters", "[\\r\\n]+" },
				{ "mail_handler_enable_regex_excluded_filenames", "mail_handler_excluded_filenames", "\\s*,\\s*" } };
		for (String[] f : regexFields) {
			if (s.containsKey(f[1]) || s.containsKey(f[0])) {
				boolean regexp = s.containsKey(f[0]) ? !"0".equals(str(s.get(f[0]))) : current(f[0]).map(v -> !v.equals("0") && !v.isEmpty())
						.orElse(false);
				if (regexp) {
					for (String v : str(s.get(f[1])).split(f[2])) {
						if (!v.isEmpty() && CustomFieldAdmin.rubyRegexp(v) == null) {
							errors.add(f[1], "error.notARegexp");
						}
					}
				}
			}
		}
		if (s.containsKey("mail_from")) {
			String from = str(s.get("mail_from")).strip();
			Matcher m = ANGLE.matcher(from);
			String address = m.find() ? m.group(1).strip() : from;
			if (!MAIL.matcher(address).matches()) {
				errors.add("mail_from", "error.invalid");
			}
		}
		if (s.containsKey("default_issue_due_date_offset")) {
			String v = CustomFieldAdmin.rubyStrip(str(s.get("default_issue_due_date_offset")));
			if (!v.isBlank()) {
				if (!v.matches("[+-]?\\d+(_\\d+)*")) {
					errors.add("default_issue_due_date_offset", "error.notANumber");
				} else if (v.startsWith("-") && !v.matches("-0+(_0+)*")) {
					errors.add("default_issue_due_date_offset", "error.greaterThanOrEqualTo0");
				}
			}
		}
	}

	private Optional<String> current(String name) {
		Optional<String> v = db.queryOne(PreparedSql.of("select `value` from settings where name = ? order by id desc", name), r -> r.getString(1));
		if (v.isPresent()) {
			return v;
		}
		Definition d = CATALOG.get(name);
		return Optional.ofNullable(d == null || d.defaultValue() == null ? null : String.valueOf(d.defaultValue()));
	}

	private static String str(Object v) {
		return v == null ? "" : String.valueOf(v);
	}

	/** Setting.set_from_params: blank items of a list dropped, a hash with symbol keys; the setting's own conversion. */
	private static Object fromParams(String name, Object v) {
		Object value = v;
		if (v instanceof List<?> l) {
			List<Object> kept = new ArrayList<>();
			l.forEach(x -> {
				if (x != null && !String.valueOf(x).isBlank()) {
					kept.add(x);
				}
			});
			value = kept;
		} else if (v instanceof Map<?, ?> m) {
			Map<Object, Object> sym = new LinkedHashMap<>();
			m.forEach((k, x) -> sym.put(RubySymbol.of(String.valueOf(k)), x));
			value = sym;
		}
		return switch (name) {
			case "commit_update_keywords" -> commitUpdateKeywords(v);
			case "default_issue_due_date_offset" -> CustomFieldAdmin.rubyStrip(str(value));
			default -> value;
		};
	}

	/** commit_update_keywords_from_params: one hash per non-blank keywords, with the other non-blank values at its index. */
	private static List<Object> commitUpdateKeywords(Object params) {
		List<Object> out = new ArrayList<>();
		if (params instanceof Map<?, ?> m && m.containsKey("keywords") && m.values().stream().allMatch(x -> x instanceof List<?>)) {
			List<?> keywords = (List<?>) m.get("keywords");
			for (int i = 0; i < keywords.size(); i++) {
				Object k = keywords.get(i);
				if (k == null || String.valueOf(k).isBlank()) {
					continue;
				}
				Map<Object, Object> h = new LinkedHashMap<>();
				for (var e : m.entrySet()) {
					if (String.valueOf(e.getKey()).equals("keywords")) {
						continue;
					}
					List<?> l = (List<?>) e.getValue();
					String value = i < l.size() && l.get(i) != null ? String.valueOf(l.get(i)) : "";
					if (!value.isBlank()) {
						h.put(String.valueOf(e.getKey()), value);
					}
				}
				h.put("keywords", k);
				out.add(h);
			}
		}
		return out;
	}

	/**
	 * Setting[name] = value: the row is written when the value changes (an integer setting only
	 * with an integer). True when the value is not the one before ({@code Setting[name] != previous_value}).
	 */
	private boolean set(Definition d, Object value) {
		return db.inTransaction(tx -> {
			if (d.name().equals("twofa") && "0".equals(str(value)) && twofaEnabled(tx)) {
				unpairAll(tx);
			}
			String text;
			if (value == null) {
				text = d.serialized() ? RubyYaml.dump("") : "";
			} else if (d.serialized()) {
				text = RubyYaml.dump(value instanceof List<?> l ? new ArrayList<Object>(l) : value);
			} else {
				text = value instanceof List<?> l ? rubyInspect(l) : String.valueOf(value);
			}
			if ("int".equals(d.format()) && !INTEGER.matcher(text).matches()) {
				return false; // validates_numericality_of: save returns false
			}
			Optional<Object[]> row = tx.queryOne(PreparedSql.of("select id, `value` from settings where name = ? order by id desc", d.name()),
					r -> new Object[] { r.getLong(1), r.getString(2) });
			Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
			if (row.isEmpty()) {
				tx.insertAndGetKey(PreparedSql.of("insert into settings (name, `value`, updated_on) values (?, ?, ?)", d.name(), text, now));
				return !Objects.equals(defaultText(d), text);
			} else if (!Objects.equals(row.get()[1], text)) {
				tx.update(PreparedSql.of("update settings set `value` = ?, updated_on = ? where id = ?", text, now, row.get()[0]));
				return true;
			}
			return false;
		});
	}

	/** The default value as the text it would be stored as. */
	private static String defaultText(Definition d) {
		Object v = d.defaultValue();
		if (v == null) {
			return d.serialized() ? RubyYaml.dump("") : "";
		}
		return d.serialized() ? RubyYaml.dump(v instanceof List<?> l ? new ArrayList<Object>(l) : v) : String.valueOf(v);
	}

	private static String rubyInspect(List<?> l) {
		List<String> parts = new ArrayList<>();
		l.forEach(x -> parts.add(x == null ? "nil" : "\"" + String.valueOf(x).replace("\\", "\\\\").replace("\"", "\\\"") + "\""));
		return "[" + String.join(", ", parts) + "]";
	}

	private boolean twofaEnabled(SqlOperations tx) {
		String v = tx.queryOne(PreparedSql.of("select `value` from settings where name = 'twofa' order by id desc"), r -> r.getString(1))
				.orElse(String.valueOf(CATALOG.get("twofa").defaultValue()));
		return !"0".equals(v);
	}

	/**
	 * Redmine::Twofa.unpair_all!: the users' second factor (TOTP key and last use) and backup codes
	 * go, each user with the security notification.
	 */
	private void unpairAll(SqlOperations tx) {
		for (long id : tx.queryList(PreparedSql.of("select id from users where twofa_scheme is not null order by id"), r -> r.getLong(1))) {
			new org.tamacat.tickets.user.TwofaService(db, new SettingsRepository(db), clock, null).destroyPairing(tx, id, senderId, remoteIp);
		}
	}

	private Long senderId;
	private String remoteIp;
}
