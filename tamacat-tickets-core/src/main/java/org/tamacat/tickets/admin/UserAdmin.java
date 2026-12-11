/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.admin;

import java.security.SecureRandom;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.sql.SqlOperations;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.mail.MailEvents;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.master.MasterRepository;
import org.tamacat.tickets.project.Memberships;
import org.tamacat.tickets.security.RedminePassword;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.AccountService;

/**
 * Users (T-301, Redmine's {@code UsersController} and {@code User}): login (required, unique
 * ignoring case, 60, letters, digits and {@code _-@.}), names, e-mail, language, notifications,
 * administrator, status, password (set, generated, to be changed), the groups of an existing
 * user and the preferences. A user is locked, unlocked or deleted; deleting gives the user's
 * issues, journals, time entries and so on to the Anonymous user.
 */
public final class UserAdmin {

	public static final int STATUS_ACTIVE = 1;
	public static final int STATUS_REGISTERED = 2;
	public static final int STATUS_LOCKED = 3;
	private static final Pattern LOGIN = Pattern.compile("\\A[a-zA-Z0-9_\\-@.]*\\z");
	private static final Map<String, Pattern> CHAR_CLASSES = Map.of("uppercase", Pattern.compile("[A-Z]"), "lowercase",
			Pattern.compile("[a-z]"), "digits", Pattern.compile("[0-9]"), "special_chars",
			Pattern.compile("[\\x21-\\x2F\\x3A-\\x40\\x5B-\\x60\\x7B-\\x7E]"));
	private static final SecureRandom RANDOM = new SecureRandom();

	/** A user for the administration screens. */
	public record User(long id, String login, String firstname, String lastname, String mail, boolean admin, int status, String language,
			String mailNotification, boolean mustChangePasswd, Long authSourceId, Instant createdOn, Instant lastLoginOn, boolean twofaActive,
			List<Long> groupIds) {
	}

	private final Database db;
	private final SettingsRepository settings;
	private final AccountService accounts;
	private final Clock clock;

	public UserAdmin(Database db, SettingsRepository settings, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.accounts = new AccountService(db, settings, clock);
	}

	private Instant now() {
		return clock.instant().truncatedTo(ChronoUnit.SECONDS);
	}

	/** Users (not groups nor Anonymous), with a status (null: all) and a name filter. */
	public List<User> list(Integer status, String name, Long groupId) {
		StringBuilder sql = new StringBuilder("select u.*, (select address from email_addresses e where e.user_id = u.id and e.is_default = 1"
				+ " order by e.id limit 1) as mail from users u where u.type = 'User'");
		List<Object> binds = new ArrayList<>();
		if (status != null) {
			sql.append(" and u.status = ?");
			binds.add(status);
		}
		if (name != null && !name.isBlank()) {
			String like = "%" + name.strip().toLowerCase(java.util.Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
					+ "%";
			sql.append(" and (lower(u.login) like ? or lower(u.firstname) like ? or lower(u.lastname) like ? or exists (select 1 from"
					+ " email_addresses e where e.user_id = u.id and lower(e.address) like ?))");
			binds.addAll(List.of(like, like, like, like));
		}
		if (groupId != null) {
			sql.append(" and u.id in (select user_id from groups_users where group_id = ?)");
			binds.add(groupId);
		}
		sql.append(" order by u.login, u.id");
		return db.queryList(PreparedSql.of(sql.toString(), binds.toArray()), r -> map(db, r, false));
	}

	public User find(long id) {
		return find(db, id).orElseThrow(() -> new NotFoundException("user " + id));
	}

	private static Optional<User> find(SqlOperations q, long id) {
		return q.queryOne(PreparedSql.of("select u.*, (select address from email_addresses e where e.user_id = u.id and e.is_default = 1"
				+ " order by e.id limit 1) as mail from users u where u.id = ? and u.type = 'User'", id), r -> map(q, r, true));
	}

	private static User map(SqlOperations q, org.tamacat.sql.Row r, boolean groups) throws java.sql.SQLException {
		long id = r.getLong("id");
		return new User(id, r.getString("login"), r.getString("firstname"), r.getString("lastname"), r.getString("mail"), r.getBoolean("admin"),
				r.getInt("status"), r.getString("language"), r.getString("mail_notification"), r.getBoolean("must_change_passwd"),
				r.getNullableLong("auth_source_id"), r.getInstant("created_on"), r.getInstant("last_login_on"),
				r.getString("twofa_scheme") != null && !r.getString("twofa_scheme").isEmpty(),
				groups ? q.queryList(PreparedSql.of("select group_id from groups_users where user_id = ? order by group_id", id), x -> x.getLong(1))
						: List.of());
	}

	// ---- create / update ---------------------------------------------------------------------

	private static final class State {
		String login;
		String firstname;
		String lastname;
		String mail;
		boolean mailChanged;
		String mailNotification;
		String language;
		Integer status;
		boolean statusChanged;
		Long authSourceId;
		Boolean generatePassword;
		Boolean mustChangePasswd;
		Boolean admin;
		String password;
		String passwordConfirmation;
		List<Long> notifiedProjectIds;
		/** The user custom fields' values (a new user): the defaults, then the parameters. */
		Map<Long, String> custom;
	}

	/**
	 * {@code POST /users}: {@code user} has the attributes (and password, password_confirmation),
	 * {@code pref} the preferences. The new user's id.
	 */
	public long create(Map<String, ?> user, Map<String, Object> pref) {
		return insert(user, pref, STATUS_ACTIVE, null, settings.raw("default_language").orElse("en"));
	}

	/** The attributes a user registering himself may set ({@code User} safe attributes for a new user). */
	private static final java.util.Set<String> SELF_ATTRIBUTES = java.util.Set.of("login", "firstname", "lastname", "mail", "mail_notification",
			"language", "custom_field_values");

	/**
	 * {@code AccountController#register}: a new user from the registration form, not an
	 * administrator; registered (to be activated) or, with automatic activation, active and
	 * signed in now. The password only when one of the two fields is filled. The new user's id.
	 */
	public long register(Map<String, ?> user, Map<String, Object> pref, boolean active) {
		Map<String, Object> safe = new java.util.LinkedHashMap<>();
		user.forEach((k, v) -> {
			if (SELF_ATTRIBUTES.contains(k)) {
				safe.put(k, v);
			}
		});
		Object pw = user.get("password");
		Object confirmation = user.get("password_confirmation");
		if (!(blank(pw) && blank(confirmation))) {
			safe.put("password", pw);
			safe.put("password_confirmation", confirmation);
		}
		return insert(safe, pref, active ? STATUS_ACTIVE : STATUS_REGISTERED, active ? now() : null, "");
	}

	/**
	 * A user of an LDAP source (T-404), active: {@code User.try_to_login!} (on-the-fly
	 * registration: the source's attributes, the default language, signed in now) or
	 * {@code AccountController#register} with {@code auth_source_registration} (the form's
	 * attributes; login and source from the sign-in, no password). ValidationException when not valid.
	 */
	public long createFromAuthSource(String login, long authSourceId, Map<String, ?> user, Map<String, Object> pref, String language) {
		Map<String, Object> safe = new java.util.LinkedHashMap<>();
		user.forEach((k, v) -> {
			if (SELF_ATTRIBUTES.contains(k) && !k.equals("login")) {
				safe.put(k, v);
			}
		});
		safe.put("login", login);
		safe.put("auth_source_id", authSourceId);
		return insert(safe, pref, STATUS_ACTIVE, now(), language == null ? settings.raw("default_language").orElse("en") : language);
	}

	private static boolean blank(Object v) {
		return v == null || String.valueOf(v).isBlank();
	}

	private long insert(Map<String, ?> user, Map<String, Object> pref, int status, Instant lastLoginOn, String language) {
		Attrs p = new Attrs(user);
		return db.inTransaction(tx -> {
			State s = new State();
			s.language = language;
			s.mailNotification = settings.raw("default_notification_option").orElse("only_assigned");
			s.admin = false;
			s.status = status;
			s.mustChangePasswd = false;
			s.custom = new java.util.LinkedHashMap<>();
			for (CustomField cf : userFields()) {
				s.custom.put(cf.id(), cf.defaultValue());
			}
			assign(tx, s, p, true, null);
			if (s.authSourceId == null) {
				s.password = p.has("password") ? p.string("password") : null;
				s.passwordConfirmation = p.has("password_confirmation") ? p.string("password_confirmation") : null;
			}
			validate(tx, s, null);
			Instant now = now();
			if (Boolean.TRUE.equals(s.generatePassword) && s.authSourceId == null) {
				s.password = randomPassword(Math.max(settings.passwordMinLength() + 2, 10));
			}
			RedminePassword.Stored hashed = s.password != null && s.authSourceId == null ? RedminePassword.create(s.password) : null;
			if (s.mailNotification == null || s.mailNotification.isBlank()) {
				s.mailNotification = settings.raw("default_notification_option").orElse("only_assigned");
			}
			long id = tx.insertAndGetKey(PreparedSql.of("insert into users (login, hashed_password, firstname, lastname, admin, status, language,"
					+ " auth_source_id, created_on, updated_on, type, mail_notification, salt, must_change_passwd, passwd_changed_on, last_login_on)"
					+ " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'User', ?, ?, ?, ?, ?)", s.login == null ? "" : s.login,
					hashed == null ? "" : hashed.hashedPassword(), s.firstname == null ? "" : s.firstname, s.lastname == null ? "" : s.lastname,
					Boolean.TRUE.equals(s.admin), s.status, nullable(s.language), nullableLong(s.authSourceId), now, now, s.mailNotification,
					hashed == null ? BindValue.ofNull(Types.VARCHAR) : hashed.salt(), Boolean.TRUE.equals(s.mustChangePasswd),
					hashed == null ? BindValue.ofNull(Types.TIMESTAMP) : now, lastLoginOn == null ? BindValue.ofNull(Types.TIMESTAMP) : lastLoginOn));
			tx.insertAndGetKey(PreparedSql.of("insert into email_addresses (user_id, address, is_default, notify, created_on, updated_on)"
					+ " values (?, ?, 1, 1, ?, ?)", id, s.mail, now, now));
			accounts.createPreferences(tx, id, pref);
			// after_save :save_custom_field_values
			for (Map.Entry<Long, String> e : s.custom.entrySet()) {
				tx.insertAndGetKey(PreparedSql.of("insert into custom_values (customized_type, customized_id, custom_field_id, `value`)"
						+ " values (?, ?, ?, ?)", "Principal", id, e.getKey(), nullable(e.getValue())));
			}
			return id;
		});
	}

	/**
	 * {@code PUT /users/{id}}: the groups are changed at once (with the memberships they give),
	 * even when the rest is invalid; the password only when one is given.
	 */
	public void update(long id, Map<String, ?> user, Map<String, Object> pref) {
		User old = find(id);
		Attrs p = new Attrs(user);
		// user.pref: a user without preferences gets the row with the defaults at once (has_one assignment)
		accounts.ensurePreferences(id);
		if (p.has("group_ids")) {
			db.inTransaction(tx -> {
				setGroups(tx, id, TrackerAdmin.existing(tx, "users", p.ids("group_ids")).stream()
						.filter(g -> isGroup(tx, g)).toList());
				return null;
			});
		}
		db.inTransaction(tx -> {
			State s = new State();
			s.login = old.login();
			s.firstname = old.firstname();
			s.lastname = old.lastname();
			s.mail = old.mail();
			s.mailNotification = old.mailNotification();
			s.language = old.language();
			s.status = old.status();
			s.authSourceId = old.authSourceId();
			s.mustChangePasswd = old.mustChangePasswd();
			s.admin = old.admin();
			String password = p.string("password");
			boolean updatingPassword = password != null && !password.isBlank()
					&& (old.authSourceId() == null || !p.has("auth_source_id") || p.string("auth_source_id") == null
							|| p.string("auth_source_id").isBlank());
			if (updatingPassword) {
				s.password = password;
				s.passwordConfirmation = p.string("password_confirmation");
			}
			assign(tx, s, p, false, old);
			validate(tx, s, old);
			Instant now = now();
			if (Boolean.TRUE.equals(s.generatePassword) && s.authSourceId == null) {
				s.password = randomPassword(Math.max(settings.passwordMinLength() + 2, 10));
			}
			RedminePassword.Stored hashed = s.password != null && s.authSourceId == null ? RedminePassword.create(s.password) : null;
			boolean changed = hashed != null || !Objects.equals(s.login, old.login()) || !Objects.equals(s.firstname, old.firstname())
					|| !Objects.equals(s.lastname, old.lastname()) || !Objects.equals(s.mailNotification, old.mailNotification())
					|| !Objects.equals(s.language, old.language()) || s.status.intValue() != old.status()
					|| !Objects.equals(s.authSourceId, old.authSourceId()) || s.mustChangePasswd.booleanValue() != old.mustChangePasswd()
					|| s.admin.booleanValue() != old.admin();
			if (changed) {
				if (hashed != null) {
					tx.update(PreparedSql.of("update users set hashed_password = ?, salt = ?, passwd_changed_on = ? where id = ?",
							hashed.hashedPassword(), hashed.salt(), now, id));
				}
				tx.update(PreparedSql.of("update users set login = ?, firstname = ?, lastname = ?, mail_notification = ?, language = ?,"
						+ " status = ?, auth_source_id = ?, must_change_passwd = ?, admin = ?, updated_on = ? where id = ?", s.login, s.firstname,
						s.lastname, s.mailNotification, nullable(s.language), s.status, nullableLong(s.authSourceId), s.mustChangePasswd, s.admin,
						now, id));
			}
			if (s.mailChanged) {
				Optional<Long> emailId = tx.queryOne(PreparedSql.of("select id from email_addresses where user_id = ? and is_default = 1 order by id",
						id), r -> r.getLong(1));
				if (emailId.isPresent()) {
					tx.update(PreparedSql.of("update email_addresses set address = ?, updated_on = ? where id = ?", s.mail, now, emailId.get()));
				} else {
					tx.insertAndGetKey(PreparedSql.of("insert into email_addresses (user_id, address, is_default, notify, created_on, updated_on)"
							+ " values (?, ?, 1, 1, ?, ?)", id, s.mail, now, now));
				}
				deleteLoginTokens(tx, id);
			}
			// after_save
			if (s.notifiedProjectIds != null) {
				List<Long> ids = "selected".equals(s.mailNotification) ? s.notifiedProjectIds : List.of();
				tx.update(PreparedSql.of("update members set mail_notification = 0 where user_id = ?", id));
				if (!ids.isEmpty()) {
					tx.update(PreparedSql.of("update members set mail_notification = 1 where user_id = ? and project_id in (" + WorkflowAdmin.in(ids)
							+ ")", id));
				}
			}
			if (hashed != null || s.status.intValue() != old.status() && s.status != STATUS_ACTIVE) {
				deleteLoginTokens(tx, id);
			}
			if (old.status() == STATUS_REGISTERED && s.status == STATUS_ACTIVE) {
				MailEvents.add(new MailEvents.AccountActivated(id)); // UsersController#update: was_activated
			}
			if (pref != null) {
				accounts.savePrefs(tx, id, pref);
			}
			return null;
		});
	}

	/** safe_attributes= (by an administrator): the parameters in their order. */
	private void assign(SqlOperations tx, State s, Attrs p, boolean isNew, User old) {
		for (String key : p.keys()) {
			Object v = p.raw(key);
			switch (key) {
				case "login" -> s.login = p.string(key);
				case "firstname" -> s.firstname = p.string(key);
				case "lastname" -> s.lastname = p.string(key);
				case "mail" -> {
					String m = AccountService.normalizeMail(p.string(key));
					s.mailChanged = old == null || !Objects.equals(m, old.mail());
					s.mail = m;
				}
				case "mail_notification" -> s.mailNotification = p.string(key);
				case "language" -> s.language = p.string(key);
				case "status" -> {
					Integer st = p.integer(key);
					s.statusChanged = !Objects.equals(st, isNew ? STATUS_ACTIVE : old.status());
					s.status = st;
				}
				case "auth_source_id" -> s.authSourceId = p.integer(key) == null ? null : p.integer(key).longValue();
				case "generate_password" -> s.generatePassword = Attrs.asBool(v);
				case "must_change_passwd" -> s.mustChangePasswd = Attrs.asBool(v);
				case "admin" -> s.admin = Attrs.asBool(v);
				case "notified_project_ids" -> {
					List<Long> ids = new ArrayList<>();
					for (String x : p.list(key)) {
						long n = CustomFieldAdmin.rubyToI(x == null ? "" : x);
						if (n > 0 && !ids.contains(n)) {
							ids.add(n);
						}
					}
					s.notifiedProjectIds = ids;
				}
				case "custom_field_values" -> {
					if (s.custom != null && v instanceof Map<?, ?> m) {
						for (Long cf : s.custom.keySet()) {
							if (m.containsKey(String.valueOf(cf))) {
								Object x = m.get(String.valueOf(cf));
								s.custom.put(cf, x == null ? "" : x instanceof List<?> lst ? (lst.isEmpty() ? "" : String.valueOf(lst.get(0)))
										: String.valueOf(x));
							}
						}
					}
				}
				default -> {
					// not an attribute of the form (group_ids are written before)
				}
			}
		}
		if (isNew && s.mail == null) {
			s.mailChanged = true; // the address is built for a new user
		}
	}

	private void validate(SqlOperations tx, State s, User old) {
		Checks c = new Checks();
		// Principal's first: the email address (has_one :email_address, autosave), then validate_status; then User's
		if (s.mailChanged) {
			Long exceptId = old == null ? null : tx.queryOne(PreparedSql.of("select id from email_addresses where user_id = ? and is_default = 1"
					+ " order by id", old.id()), r -> r.getLong(1)).orElse(null);
			String err = accounts.mailError(tx, s.mail, true, exceptId);
			if (err != null) {
				c.add("email_address.address", err);
			}
		}
		if (s.statusChanged && (s.status == null || s.status < STATUS_ACTIVE || s.status > STATUS_LOCKED)) {
			c.add("status", "error.invalid");
		}
		c.presence("login", s.login).presence("firstname", s.firstname).presence("lastname", s.lastname);
		boolean loginChanged = old == null ? s.login != null && !s.login.isEmpty() : !Objects.equals(s.login, old.login());
		if (loginChanged && s.login != null && !s.login.isBlank() && tx.queryOne(PreparedSql.of("select count(*) from users where"
				+ " type in ('User', 'AnonymousUser') and lower(login) = lower(?)" + (old == null ? "" : " and id <> " + old.id()), s.login),
				r -> r.getLong(1)).orElse(0L) > 0) {
			c.add("login", "error.taken");
		}
		if (s.login != null && !LOGIN.matcher(s.login).matches()) {
			c.add("login", "error.invalid");
		}
		c.maxLength("login", s.login, 60).maxLength("firstname", s.firstname, 30).maxLength("lastname", s.lastname, 255);
		if (s.mailNotification != null && !s.mailNotification.isBlank() && !AccountService.MAIL_NOTIFICATIONS.contains(s.mailNotification)) {
			c.add("mail_notification", "error.inclusion");
		}
		String pw = s.password;
		if (pw != null && !pw.isEmpty()) {
			for (String k : settings.passwordRequiredCharClasses()) {
				Pattern cls = CHAR_CLASSES.get(k);
				if (cls != null && !cls.matcher(pw).find()) {
					c.add("password", "error.password.mustContain." + k);
				}
			}
		}
		boolean skip = (pw == null || pw.isBlank()) && Boolean.TRUE.equals(s.generatePassword);
		if (!skip && pw != null) {
			if (pw.codePointCount(0, pw.length()) < settings.passwordMinLength()) {
				c.add("password", "error.password.tooShort");
			}
			List<String> bad = new ArrayList<>();
			bad.add(s.login);
			bad.add(s.firstname);
			bad.add(s.lastname);
			bad.add(s.mail);
			if (old != null) {
				bad.addAll(tx.queryList(PreparedSql.of("select address from email_addresses where user_id = ?", old.id()), r -> r.getString(1)));
			}
			if (bad.stream().anyMatch(b -> b != null && pw.equalsIgnoreCase(b))) {
				c.add("password", "error.password.tooSimple");
			}
		}
		if (s.passwordConfirmation != null && !Objects.equals(pw, s.passwordConfirmation)) {
			c.add("password", "error.password.confirmation");
		}
		if (s.custom != null) {
			for (CustomField cf : userFields()) {
				String v = s.custom.get(cf.id());
				boolean empty = v == null || v.isBlank();
				if (empty && cf.isRequired()) {
					c.add("custom_field_values." + cf.id(), "error.blank");
				} else if (!empty && "list".equals(cf.fieldFormat()) && !cf.possibleValues().contains(v)) {
					c.add("custom_field_values." + cf.id(), "error.inclusion");
				}
			}
		}
		c.throwIfAny();
	}

	/** The user custom fields, in their order. */
	public List<CustomField> userFields() {
		return new MasterRepository(db).customFields("UserCustomField");
	}

	/** User#random_password: one of each class, then from all; without look-alike characters. */
	String randomPassword(int length) {
		List<List<Character>> lists = new ArrayList<>();
		lists.add(chars('A', 'Z'));
		lists.add(chars('a', 'z'));
		lists.add(chars('0', '9'));
		if (settings.passwordRequiredCharClasses().contains("special_chars")) {
			List<Character> special = new ArrayList<>();
			for (char ch = 0x20; ch <= 0x7e; ch++) {
				if (CHAR_CLASSES.get("special_chars").matcher(String.valueOf(ch)).matches()) {
					special.add(ch);
				}
			}
			lists.add(special);
		}
		lists.forEach(l -> l.removeIf(ch -> "0O1l|'\"`*".indexOf(ch) >= 0));
		List<Character> out = new ArrayList<>();
		List<Character> all = new ArrayList<>();
		for (List<Character> l : lists) {
			out.add(l.get(RANDOM.nextInt(l.size())));
			all.addAll(l);
		}
		for (int i = lists.size(); i < length; i++) {
			out.add(all.get(RANDOM.nextInt(all.size())));
		}
		java.util.Collections.shuffle(out, RANDOM);
		StringBuilder sb = new StringBuilder();
		out.forEach(sb::append);
		return sb.toString();
	}

	private static List<Character> chars(char from, char to) {
		List<Character> l = new ArrayList<>();
		for (char ch = from; ch <= to; ch++) {
			l.add(ch);
		}
		return l;
	}

	private static void deleteLoginTokens(SqlOperations tx, long userId) {
		tx.update(PreparedSql.of("delete from tokens where user_id = ? and action in ('recovery', 'autologin', 'session')", userId));
	}

	private static Object nullable(String s) {
		return s == null ? BindValue.ofNull(Types.VARCHAR) : s;
	}

	private static Object nullableLong(Long l) {
		return l == null ? BindValue.ofNull(Types.INTEGER) : l;
	}

	// ---- groups ------------------------------------------------------------------------------

	static boolean isGroup(SqlOperations tx, long id) {
		return tx.queryOne(PreparedSql.of("select type from users where id = ?", id), r -> r.getString(1)).map("Group"::equals).orElse(false);
	}

	/** user.group_ids = ids: the groups added give their memberships, the ones removed take theirs back. */
	private void setGroups(SqlOperations tx, long userId, List<Long> groupIds) {
		List<Long> current = tx.queryList(PreparedSql.of("select group_id from groups_users where user_id = ?", userId), r -> r.getLong(1));
		for (Long g : current) {
			if (!groupIds.contains(g)) {
				tx.update(PreparedSql.of("delete from groups_users where group_id = ? and user_id = ?", g, userId));
				GroupAdmin.userRemoved(tx, g, userId);
			}
		}
		for (Long g : groupIds) {
			if (!current.contains(g)) {
				tx.update(PreparedSql.of("insert into groups_users (group_id, user_id) values (?, ?)", g, userId));
				GroupAdmin.userAdded(tx, g, userId, now());
			}
		}
	}

	// ---- lock / delete -----------------------------------------------------------------------

	/** update_attribute(:status, ...): no validation; the login tokens go when the user is no longer active. */
	public void setStatus(long id, int status) {
		User u = find(id);
		if (u.status() == status) {
			return;
		}
		db.inTransaction(tx -> {
			tx.update(PreparedSql.of("update users set status = ?, updated_on = ? where id = ?", status, now(), id));
			if (status != STATUS_ACTIVE) {
				deleteLoginTokens(tx, id);
			}
			if (u.status() == STATUS_REGISTERED && status == STATUS_ACTIVE) {
				MailEvents.add(new MailEvents.AccountActivated(id)); // the "Activate" link: an update of the status
			}
			return null;
		});
	}

	/** {@code DELETE /users/{id}}: the references go to the Anonymous user, then the user and what is theirs. */
	public void delete(long id) {
		find(id);
		db.inTransaction(tx -> {
			long anonymous = tx.queryOne(PreparedSql.of("select id from users where type = 'AnonymousUser' order by id"), r -> r.getLong(1))
					.orElseGet(() -> tx.insertAndGetKey(PreparedSql.of("insert into users (login, hashed_password, firstname, lastname, admin,"
							+ " status, type, mail_notification, created_on, updated_on) values ('', '', '', 'Anonymous', 0, 0, 'AnonymousUser', '',"
							+ " ?, ?)", now(), now())));
			String sid = String.valueOf(id);
			String sub = String.valueOf(anonymous);
			// remove_references_before_destroy
			tx.update(PreparedSql.of("update attachments set author_id = ? where author_id = ?", anonymous, id));
			tx.update(PreparedSql.of("update comments set author_id = ? where author_id = ?", anonymous, id));
			tx.update(PreparedSql.of("update issues set author_id = ? where author_id = ?", anonymous, id));
			tx.update(PreparedSql.of("update issues set assigned_to_id = NULL where assigned_to_id = ?", id));
			tx.update(PreparedSql.of("update journals set user_id = ? where user_id = ?", anonymous, id));
			tx.update(PreparedSql.of("update journals set updated_by_id = ? where updated_by_id = ?", anonymous, id));
			tx.update(PreparedSql.of("update journal_details set old_value = ? where property = 'attr' and prop_key = 'assigned_to_id'"
					+ " and old_value = ?", sub, sid));
			tx.update(PreparedSql.of("update journal_details set value = ? where property = 'attr' and prop_key = 'assigned_to_id'"
					+ " and value = ?", sub, sid));
			tx.update(PreparedSql.of("update messages set author_id = ? where author_id = ?", anonymous, id));
			tx.update(PreparedSql.of("update news set author_id = ? where author_id = ?", anonymous, id));
			tx.update(PreparedSql.of("delete from queries_roles where query_id in (select id from (select id from queries where user_id = ?"
					+ " and visibility = 0) q)", id));
			tx.update(PreparedSql.of("delete from queries where user_id = ? and visibility = 0", id));
			tx.update(PreparedSql.of("update queries set user_id = ? where user_id = ?", anonymous, id));
			tx.update(PreparedSql.of("update time_entries set user_id = ? where user_id = ?", anonymous, id));
			tx.update(PreparedSql.of("delete from tokens where user_id = ?", id));
			tx.update(PreparedSql.of("delete from watchers where user_id = ?", id));
			tx.update(PreparedSql.of("update wiki_contents set author_id = ? where author_id = ?", anonymous, id));
			tx.update(PreparedSql.of("update wiki_content_versions set author_id = ? where author_id = ?", anonymous, id));
			tx.update(PreparedSql.of("delete from custom_values where custom_field_id in (select id from custom_fields where field_format = 'user')"
					+ " and value = ?", sid));
			// Principal#nullify_projects_default_assigned_to
			tx.update(PreparedSql.of("update projects set default_assigned_to_id = NULL where default_assigned_to_id = ?", id));
			destroyPrincipal(tx, id);
			tx.update(PreparedSql.of("update changesets set user_id = NULL where user_id = ?", id));
			tx.update(PreparedSql.of("delete from user_preferences where user_id = ?", id));
			tx.update(PreparedSql.of("delete from email_addresses where user_id = ?", id));
			tx.update(PreparedSql.of("delete from reactions where user_id = ?", id));
			tx.update(PreparedSql.of("delete from projects_webhooks where webhook_id in (select id from (select id from webhooks where user_id = ?)"
					+ " w)", id));
			tx.update(PreparedSql.of("delete from webhooks where user_id = ?", id));
			tx.update(PreparedSql.of("delete from oauth_access_grants where resource_owner_id = ?", id));
			tx.update(PreparedSql.of("delete from oauth_access_tokens where resource_owner_id = ?", id));
			tx.update(PreparedSql.of("delete from groups_users where user_id = ?", id));
			tx.update(PreparedSql.of("delete from users where id = ?", id));
			return null;
		});
	}

	/** Principal's dependents: members (with their callbacks), issue categories, custom values. */
	static void destroyPrincipal(SqlOperations tx, long id) {
		for (long m : tx.queryList(PreparedSql.of("select id from members where user_id = ? order by id", id), r -> r.getLong(1))) {
			Memberships.destroyMember(tx, m);
		}
		tx.update(PreparedSql.of("update issue_categories set assigned_to_id = NULL where assigned_to_id = ?", id));
		tx.update(PreparedSql.of("delete from custom_values where customized_type = 'Principal' and customized_id = ?", id));
	}
}
