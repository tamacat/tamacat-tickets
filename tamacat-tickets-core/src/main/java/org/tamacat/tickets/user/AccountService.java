/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.user;

import java.net.IDN;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.yaml.RubySymbol;
import org.tamacat.tickets.yaml.RubyYaml;
import org.tamacat.tickets.yaml.UnsupportedYamlException;

/**
 * My account (T-111), as Redmine's {@code MyController#account}, {@code #show_api_key} and
 * {@code #reset_api_key}: the user's names, mail address, language and e-mail notifications, the
 * preferences ({@code hide_mail}, {@code time_zone} and the {@code others} values the form has),
 * and the API key. {@code user_preferences.others} is read and written back whole: keys this
 * form does not know stay as they are. Changing the mail address deletes the login tokens
 * (recovery, autologin, session) as Redmine does.
 */
public final class AccountService {

	private static final Logger LOG = LoggerFactory.getLogger(AccountService.class);

	/** URI::MailTo::EMAIL_REGEXP. */
	private static final Pattern MAIL = Pattern.compile("\\A[a-zA-Z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?"
			+ "(?:\\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)*\\z");

	public static final List<String> MAIL_NOTIFICATIONS = List.of("all", "selected", "only_my_events", "only_assigned", "only_owner",
			"none");
	public static final List<String> AUTO_WATCH_ON = List.of("issue_created", "issue_contributed_to", "issue_assigned_to_me");

	/** What the account page shows. */
	public record Account(long id, String login, String firstname, String lastname, String mail, String language, String mailNotification,
			boolean hideMail, String timeZone, String commentsSorting, boolean noSelfNotified, List<String> autoWatchOn, boolean hasApiKey,
			Instant createdOn, Instant lastLoginOn) {
	}

	private final Database db;
	private final SettingsRepository settings;
	private final Clock clock;

	public AccountService(Database db, SettingsRepository settings, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	public Account load(long userId) {
		record U(String login, String first, String last, String language, String mn, Instant created, Instant lastLogin) {
		}
		U u = db.queryOne(PreparedSql.of("select login, firstname, lastname, language, mail_notification, created_on, last_login_on"
				+ " from users where id = ? and type = 'User'", userId), r -> new U(r.getString(1), r.getString(2), r.getString(3),
						r.getString(4), r.getString(5), r.getInstant("created_on"), r.getInstant("last_login_on")))
				.orElseThrow(() -> new NotFoundException("user " + userId));
		String mail = db.queryOne(PreparedSql.of("select address from email_addresses where user_id = ? and is_default = ? order by id", userId,
				true), r -> r.getString(1)).orElse(null);
		Prefs p = prefs(db, userId);
		Map<Object, Object> o = p.others;
		boolean hasApiKey = db.queryOne(PreparedSql.of("select count(*) from tokens where user_id = ? and action = 'api'", userId),
				r -> r.getLong(1)).orElse(0L) > 0;
		Object nsn = o.get(RubySymbol.of("no_self_notified"));
		List<String> watch = new ArrayList<>();
		if (o.get(RubySymbol.of("auto_watch_on")) instanceof Collection<?> c) {
			c.forEach(x -> watch.add(String.valueOf(x)));
		}
		Object cs = o.get(RubySymbol.of("comments_sorting"));
		return new Account(userId, u.login(), u.first(), u.last(), mail, u.language() == null ? "" : u.language(),
				u.mn() == null ? "" : u.mn(), p.hideMail, p.timeZone == null ? "" : p.timeZone, cs == null ? "asc" : String.valueOf(cs),
				Boolean.TRUE.equals(nsn) || "1".equals(String.valueOf(nsn)), watch, hasApiKey, u.created(), u.lastLogin());
	}

	// ---- update --------------------------------------------------------------------------------

	/**
	 * {@code PUT /my/account}: {@code user} has firstname, lastname, mail, language,
	 * mail_notification; {@code pref} has hide_mail, time_zone, comments_sorting,
	 * no_self_notified, auto_watch_on (a list). Values left out stay.
	 */
	public void update(long userId, Map<String, Object> user, Map<String, Object> pref) {
		record U(String first, String last, String language, String mn) {
		}
		U before = db.queryOne(PreparedSql.of("select firstname, lastname, language, mail_notification from users where id = ? and type = 'User'",
				userId), r -> new U(r.getString(1), r.getString(2), r.getString(3), r.getString(4)))
				.orElseThrow(() -> new NotFoundException("user " + userId));
		String first = user.containsKey("firstname") ? str(user.get("firstname")) : before.first();
		String last = user.containsKey("lastname") ? str(user.get("lastname")) : before.last();
		String language = user.containsKey("language") ? str(user.get("language")) : before.language();
		String mn = user.containsKey("mail_notification") ? str(user.get("mail_notification")) : before.mn();
		Optional<Object[]> email = db.queryOne(PreparedSql.of("select id, address from email_addresses where user_id = ? and is_default = ?"
				+ " order by id", userId, true), r -> new Object[] { r.getLong(1), r.getString(2) });
		String mailBefore = email.map(x -> (String) x[1]).orElse(null);
		String mail = user.containsKey("mail") ? normalizeMail(str(user.get("mail"))) : mailBefore;

		ValidationException.Collector errors = new ValidationException.Collector();
		if (first == null || first.isBlank()) {
			errors.add("firstname", "error.blank");
		} else if (first.length() > 30) {
			errors.add("firstname", "error.tooLong");
		}
		if (last == null || last.isBlank()) {
			errors.add("lastname", "error.blank");
		} else if (last.length() > 255) {
			errors.add("lastname", "error.tooLong");
		}
		if (mn != null && !mn.isEmpty() && !MAIL_NOTIFICATIONS.contains(mn)) {
			errors.add("mail_notification", "error.inclusion");
		}
		boolean mailChanged = !Objects.equals(mail, mailBefore);
		if (mail == null || mail.isEmpty()) {
			errors.add("mail", "error.blank");
		} else {
			if (!MAIL.matcher(mail).matches()) {
				errors.add("mail", "error.invalid");
			} else if (mail.length() > 254) {
				errors.add("mail", "error.tooLong");
			} else if (!validDomain(mail)) {
				errors.add("mail", "error.mail.domain");
			}
			if (mailChanged && db.queryOne(PreparedSql.of("select count(*) from email_addresses where lower(address) = lower(?)", mail),
					r -> r.getLong(1)).orElse(0L) > 0) {
				errors.add("mail", "error.taken");
			}
		}
		errors.throwIfAny();

		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		db.inTransaction(tx -> {
			if (!Objects.equals(first, before.first()) || !Objects.equals(last, before.last()) || !Objects.equals(language, before.language())
					|| !Objects.equals(mn, before.mn())) {
				tx.update(PreparedSql.of("update users set firstname = ?, lastname = ?, language = ?, mail_notification = ?, updated_on = ?"
						+ " where id = ?", first, last, nullable(language), nullable(mn), now, userId));
			}
			if (mailChanged) {
				if (email.isPresent()) {
					tx.update(PreparedSql.of("update email_addresses set address = ?, updated_on = ? where id = ?", mail, now, email.get()[0]));
					// EmailAddress#destroy_tokens
					tx.update(PreparedSql.of("delete from tokens where user_id = ? and action in ('recovery', 'autologin', 'session')", userId));
				} else {
					tx.insertAndGetKey(PreparedSql.of("insert into email_addresses (user_id, address, is_default, notify, created_on, updated_on)"
							+ " values (?, ?, ?, ?, ?, ?)", userId, mail, true, true, now, now));
				}
			}
			savePrefs(tx, userId, pref);
			return null;
		});
	}

	/**
	 * User#pref: Redmine saves a row with the defaults the first time a user's preferences are read
	 * (e.g. {@code User#today} for the time zone).
	 */
	public void ensurePreferences(long userId) {
		if (prefs(db, userId).id != null) {
			return; // the usual case, without a transaction
		}
		db.inTransaction(tx -> {
			// the user's row first: concurrent requests wait here, and the read below (the
			// transaction's first plain read) sees the row a request before has committed (T-309)
			lockForPreferences(tx, userId);
			if (prefs(tx, userId).id == null) {
				createPreferences(tx, userId);
			}
			return null;
		});
	}

	/**
	 * The same within a transaction: Redmine creates the row of a user who gets a security
	 * notification (T-305).
	 */
	public void ensurePreferences(SqlOperations tx, long userId) {
		if (prefs(tx, userId).id == null) {
			createPreferences(tx, userId);
		}
	}

	/** {@code user_preferences.others} of a user (empty when the user has no preferences row). */
	public Map<Object, Object> preferenceOthers(long userId) {
		return prefs(db, userId).others;
	}

	/**
	 * {@code pref[key] = value; pref.save} for one {@code others} value (e.g. {@code activity_scope}):
	 * the row is created when missing; nothing is written when the YAML does not change.
	 */
	public void savePreference(long userId, String key, Object value) {
		db.inTransaction(tx -> {
			Prefs p = prefs(tx, userId);
			if (p.id == null) {
				p = createPreferences(tx, userId);
			}
			Map<Object, Object> others = new LinkedHashMap<>(p.others);
			others.put(RubySymbol.of(key), value);
			clearUnusedBlockSettings(others);
			String yaml = RubyYaml.dump(others);
			if (!Objects.equals(yaml, p.raw)) {
				tx.update(PreparedSql.of("update user_preferences set others = ? where id = ?", yaml, p.id));
			}
			return null;
		});
	}

	/**
	 * A new user's preferences (UsersController#create): the defaults, then the form's values,
	 * saved with the user.
	 */
	public void createPreferences(SqlOperations tx, long userId, Map<String, Object> pref) {
		Map<Object, Object> others = new LinkedHashMap<>();
		others.put(RubySymbol.of("no_self_notified"), settings.raw("default_users_no_self_notified").orElse("1"));
		others.put(RubySymbol.of("auto_watch_on"),
				new ArrayList<>(settings.getStringList("default_users_auto_watch_on", AUTO_WATCH_ON.subList(0, 2))));
		Object[] hz = { settings.raw("default_users_hide_mail").map(v -> v.strip().equals("1") || v.strip().equals("true")).orElse(true),
				settings.raw("default_users_time_zone").orElse("") };
		applyPrefs(others, hz, pref == null ? Map.of() : pref);
		clearUnusedBlockSettings(others);
		tx.insertAndGetKey(PreparedSql.of("insert into user_preferences (user_id, others, hide_mail, time_zone) values (?, ?, ?, ?)", userId,
				RubyYaml.dump(others), hz[0], nullable((String) hz[1])));
	}

	/** UserPreference safe attributes, then save (with the my page layout set when missing). */
	public void savePrefs(SqlOperations tx, long userId, Map<String, Object> pref) {
		Prefs p = prefs(tx, userId);
		if (p.id == null) {
			p = createPreferences(tx, userId);
		}
		Map<Object, Object> others = new LinkedHashMap<>(p.others);
		Object[] hz = { p.hideMail, p.timeZone };
		applyPrefs(others, hz, pref);
		boolean hideMail = (Boolean) hz[0];
		String timeZone = (String) hz[1];
		clearUnusedBlockSettings(others);
		String yaml = RubyYaml.dump(others);
		if (!Objects.equals(yaml, p.raw) || hideMail != p.hideMail || !Objects.equals(timeZone, p.timeZone)) {
			tx.update(PreparedSql.of("update user_preferences set others = ?, hide_mail = ?, time_zone = ? where id = ?", yaml, hideMail,
					nullable(timeZone), p.id));
		}
	}

	/** The form's preferences into {@code others}; {@code hz} is {hide_mail, time_zone}. */
	private static void applyPrefs(Map<Object, Object> others, Object[] hz, Map<String, Object> pref) {
		for (var e : pref.entrySet()) {
			switch (e.getKey()) {
			case "hide_mail" -> hz[0] = bool(e.getValue());
			case "time_zone" -> hz[1] = str(e.getValue());
			case "comments_sorting", "no_self_notified", "warn_on_leaving_unsaved", "notify_about_high_priority_issues", "textarea_font",
					"history_default_tab", "default_issue_query", "default_project_query" -> others.put(RubySymbol.of(e.getKey()),
							str(e.getValue()));
			case "recently_used_projects" -> others.put(RubySymbol.of(e.getKey()), toI(str(e.getValue())));
			case "auto_watch_on" -> {
				List<String> list = new ArrayList<>();
				if (e.getValue() instanceof Collection<?> c) {
					c.forEach(x -> list.add(x == null ? "" : String.valueOf(x)));
				}
				others.put(RubySymbol.of(e.getKey()), list);
			}
			default -> {
				// not a preference of the form
			}
			}
		}
	}

	/** before_save :clear_unused_block_settings: the default layout when missing, settings of blocks on the page only. */
	@SuppressWarnings("unchecked")
	static void clearUnusedBlockSettings(Map<Object, Object> others) {
		RubySymbol layoutKey = RubySymbol.of("my_page_layout");
		if (others.get(layoutKey) == null) {
			Map<Object, Object> layout = new LinkedHashMap<>();
			layout.put("left", new ArrayList<>(List.of("issuesassignedtome")));
			layout.put("right", new ArrayList<>(List.of("issuesreportedbyme")));
			others.put(layoutKey, layout);
		}
		RubySymbol settingsKey = RubySymbol.of("my_page_settings");
		if (others.get(settingsKey) == null) {
			others.put(settingsKey, new LinkedHashMap<>());
		}
		List<String> blocks = new ArrayList<>();
		if (others.get(layoutKey) instanceof Map<?, ?> layout) {
			layout.values().forEach(v -> {
				if (v instanceof Collection<?> c) {
					c.forEach(x -> blocks.add(String.valueOf(x)));
				}
			});
		}
		if (others.get(settingsKey) instanceof Map<?, ?> s) {
			((Map<Object, Object>) s).keySet().removeIf(k -> !blocks.contains(String.valueOf(k)));
		}
	}

	private record Prefs(Long id, String raw, Map<Object, Object> others, boolean hideMail, String timeZone) {
	}

	/**
	 * Locks the user's row before the preferences row is created: {@code user_preferences.user_id}
	 * is not unique (Redmine's schema), so concurrent requests would each add one (T-309). It must
	 * come first in its transaction: a locking read of the missing row would take a gap lock, and
	 * two transactions adding rows of different users would deadlock.
	 */
	static void lockForPreferences(SqlOperations tx, long userId) {
		tx.queryOne(PreparedSql.of("select id from users where id = ? for update", userId), r -> r.getLong(1));
	}

	private static Prefs prefs(SqlOperations q, long userId) {
		return q.queryOne(PreparedSql.of("select id, others, hide_mail, time_zone from user_preferences where user_id = ? order by id limit 1", userId),
				r -> {
					String raw = r.getString("others");
					Map<Object, Object> others = new LinkedHashMap<>();
					if (raw != null && !raw.isBlank()) {
						try {
							if (RubyYaml.load(raw) instanceof Map<?, ?> m) {
								m.forEach(others::put);
							}
						} catch (UnsupportedYamlException e) {
							LOG.warn("user_preferences.others of user {} is not readable: {}", userId, e.getMessage());
						}
					}
					return new Prefs(r.getLong("id"), raw, others, r.getBoolean("hide_mail"), r.getString("time_zone"));
				}).orElse(new Prefs(null, null, new LinkedHashMap<>(), true, null));
	}

	/** User#pref for a user without preferences: a row with the defaults (as IssueEditService does). */
	private Prefs createPreferences(SqlOperations tx, long userId) {
		// the settings with the transaction's connection (see IssueEditService#createPreferences)
		SettingsRepository settings = new SettingsRepository(tx);
		Map<Object, Object> others = new LinkedHashMap<>();
		others.put(RubySymbol.of("no_self_notified"), settings.raw("default_users_no_self_notified").orElse("1"));
		others.put(RubySymbol.of("auto_watch_on"),
				new ArrayList<>(settings.getStringList("default_users_auto_watch_on", AUTO_WATCH_ON.subList(0, 2))));
		boolean hideMail = settings.raw("default_users_hide_mail").map(v -> v.strip().equals("1") || v.strip().equals("true")).orElse(true);
		String timeZone = settings.raw("default_users_time_zone").orElse("");
		// the row is saved when it is created (has_one assignment), with the page layout of before_save
		clearUnusedBlockSettings(others);
		String yaml = RubyYaml.dump(others);
		long id = tx.insertAndGetKey(PreparedSql.of("insert into user_preferences (user_id, others, hide_mail, time_zone) values (?, ?, ?, ?)",
				userId, yaml, hideMail, timeZone));
		return new Prefs(id, yaml, others, hideMail, timeZone);
	}

	// ---- API key -------------------------------------------------------------------------------

	/** User#api_key: the key, created when the user has none. */
	public String apiKey(long userId) {
		Optional<String> key = db.queryOne(PreparedSql.of("select `value` from tokens where user_id = ? and action = 'api' order by id",
				userId), r -> r.getString(1));
		return key.orElseGet(() -> db.inTransaction(tx -> createApiToken(tx, userId)));
	}

	/** {@code POST /my/api_key}: a new key; the old one stops working. */
	public String resetApiKey(long userId) {
		return db.inTransaction(tx -> {
			tx.update(PreparedSql.of("delete from tokens where user_id = ? and action = 'api'", userId));
			return createApiToken(tx, userId);
		});
	}

	private String createApiToken(SqlOperations tx, long userId) {
		// Token#delete_previous_tokens (max one api token), then a random 40-hex value
		tx.update(PreparedSql.of("delete from tokens where user_id = ? and action = 'api'", userId));
		byte[] b = new byte[20];
		new SecureRandom().nextBytes(b);
		String value = HexFormat.of().formatHex(b);
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		tx.insertAndGetKey(PreparedSql.of("insert into tokens (user_id, action, `value`, created_on, updated_on) values (?, ?, ?, ?, ?)", userId,
				"api", value, now, now));
		return value;
	}

	// ---- helpers ------------------------------------------------------------------------------

	/** EmailAddress normalizes: stripped, the domain in Punycode. */
	public static String normalizeMail(String address) {
		if (address == null) {
			return null;
		}
		String a = address.strip();
		int at = a.indexOf('@');
		if (at >= 0 && at < a.length() - 1) {
			try {
				a = a.substring(0, at) + "@" + IDN.toASCII(a.substring(at + 1), IDN.ALLOW_UNASSIGNED);
			} catch (IllegalArgumentException e) {
				// left as it is; the format check refuses it
			}
		}
		return a;
	}

	/**
	 * EmailAddress validations of a (normalized) address: a message key or null. {@code checkTaken}
	 * when the address changed; {@code exceptId} is the address row itself.
	 */
	public String mailError(SqlOperations q, String mail, boolean checkTaken, Long exceptId) {
		if (mail == null || mail.isEmpty()) {
			return "error.blank";
		}
		if (!MAIL.matcher(mail).matches()) {
			return "error.invalid";
		}
		if (mail.length() > 254) {
			return "error.tooLong";
		}
		if (checkTaken && q.queryOne(PreparedSql.of("select count(*) from email_addresses where lower(address) = lower(?)"
				+ (exceptId == null ? "" : " and id <> " + exceptId.longValue()), mail), r -> r.getLong(1)).orElse(0L) > 0) {
			return "error.taken";
		}
		if (!validDomain(mail)) {
			return "error.mail.domain";
		}
		return null;
	}

	/** EmailAddress.valid_domain?: not denied, and allowed when a list is set. */
	private boolean validDomain(String mail) {
		String domain = mail.substring(mail.lastIndexOf('@') + 1).toLowerCase(Locale.ROOT);
		List<String> denied = domains("email_domains_denied");
		List<String> allowed = domains("email_domains_allowed");
		if (!denied.isEmpty() && in(domain, denied)) {
			return false;
		}
		return allowed.isEmpty() || in(domain, allowed);
	}

	private List<String> domains(String setting) {
		List<String> out = new ArrayList<>();
		for (String s : settings.raw(setting).orElse("").split("[\\s,]+")) {
			if (!s.isBlank()) {
				out.add(s.toLowerCase(Locale.ROOT));
			}
		}
		return out;
	}

	private static boolean in(String domain, List<String> domains) {
		return domains.stream().anyMatch(s -> s.startsWith(".") ? domain.endsWith(s) : domain.equals(s));
	}

	private static String str(Object v) {
		return v == null ? null : String.valueOf(v);
	}

	private static Object nullable(String v) {
		return v == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : v;
	}

	private static boolean bool(Object v) {
		if (v instanceof Boolean b) {
			return b;
		}
		String s = v == null ? "" : String.valueOf(v);
		return !(s.isEmpty() || List.of("0", "f", "false", "off").contains(s.toLowerCase(Locale.ROOT)));
	}

	private static long toI(String s) {
		java.util.regex.Matcher m = Pattern.compile("^\\s*([+-]?\\d+)").matcher(s == null ? "" : s);
		return m.find() ? Long.parseLong(m.group(1).replace("+", "")) : 0;
	}
}
