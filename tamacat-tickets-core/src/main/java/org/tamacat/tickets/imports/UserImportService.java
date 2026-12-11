/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.imports;

import static org.tamacat.tickets.imports.ImportSupport.date;
import static org.tamacat.tickets.imports.ImportSupport.value;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.admin.UserAdmin;
import org.tamacat.tickets.common.ForbiddenException;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.imports.ImportSupport.Failed;
import org.tamacat.tickets.imports.ImportSupport.Imp;
import org.tamacat.tickets.imports.ImportSupport.Progress;
import org.tamacat.tickets.issue.edit.IssueEditService.Option;
import org.tamacat.tickets.master.Masters.CustomField;
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;

/**
 * Redmine 7.0.3's user import ({@code UserImport}, T-504), for administrators, with the file
 * kept in the browser as the issue import (T-502, {@link ImportSupport}).
 * <p>
 * Each row is built as {@code UserImport#build_object} builds it: login, names, mail, language (a
 * language of Redmine, case ignored, else {@code default_language}), administrator and "must
 * change password" ({@code general_text_yes} of the importing user's language, or "1"),
 * authentication mode (by name; only when LDAP is on, T-404), password, status ("active",
 * "registered", "locked") and custom fields; then saved as the administration's new user form
 * saves it ({@link UserAdmin#create}).
 * <p>
 * Unlike Redmine, no mail is sent: Redmine's account information mail carries the password in
 * clear text, and the mail queue keeps the bodies.
 */
public final class UserImportService {

	public static final String TYPE = "UserImport";

	/** {@code UserImport::AUTO_MAPPABLE_FIELDS} and their labels (en, ja). */
	private static final Map<String, String[]> AUTO_MAPPABLE = autoMappable();

	private static Map<String, String[]> autoMappable() {
		Map<String, String[]> m = new LinkedHashMap<>();
		m.put("login", new String[] { "Login", "ログインID" });
		m.put("firstname", new String[] { "First name", "名" });
		m.put("lastname", new String[] { "Last name", "姓" });
		m.put("mail", new String[] { "Email", "メールアドレス" });
		m.put("language", new String[] { "Language", "言語" });
		m.put("admin", new String[] { "Administrator", "システム管理者" });
		m.put("auth_source", new String[] { "Authentication mode", "認証方式" });
		m.put("password", new String[] { "Password", "パスワード" });
		m.put("must_change_passwd", new String[] { "Must change password at next logon", "次回ログイン時にパスワード変更を強制" });
		m.put("status", new String[] { "Status", "ステータス" });
		return m;
	}

	/** {@code ::I18n.available_locales} of Redmine 7.0.3 (its {@code config/locales}). */
	static final List<String> LANGUAGES = List.of("ar", "az", "bg", "bs", "ca", "cs", "da", "de", "el", "en-GB", "en", "es-PA", "es", "et", "eu",
			"fa", "fi", "fr", "gl", "he", "hr", "hu", "id", "it", "ja", "ko", "lt", "lv", "mk", "mn", "nl", "no", "pl", "pt-BR", "pt", "ro", "ru",
			"sk", "sl", "sq", "sr-YU", "sr", "sv", "ta-IN", "th", "tr", "uk", "vi", "zh-TW", "zh");

	/** {@code User::LABEL_BY_STATUS}. */
	private static final Map<String, Integer> STATUS_BY_LABEL = Map.of("anon", 0, "active", 1, "registered", 2, "locked", 3);

	/** The mapping keys a request may set. */
	private static final Pattern MAPPING_KEY = Pattern
			.compile("login|firstname|lastname|mail|language|admin|auth_source|password|must_change_passwd|status|cf_\\d{1,9}");

	private final Database db;
	private final SettingsRepository settings;
	private final UserAdmin users;
	private final ImportSupport support;
	private final boolean ldap;

	/** {@code ldap}: whether LDAP is on ({@code TTKT_LDAP_ENABLED}); else the authentication mode is not read. */
	public UserImportService(Database db, SettingsRepository settings, Clock clock, boolean ldap) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.users = new UserAdmin(db, settings, clock);
		this.support = new ImportSupport(db, settings, clock);
		this.ldap = ldap;
	}

	/** {@code UserImport.authorized?}: administrators. */
	public static boolean authorized(UserAccount user) {
		return user != null && user.admin();
	}

	private static void authorize(UserAccount user) {
		if (!authorized(user)) {
			throw new ForbiddenException();
		}
	}

	/** {@code Import#set_default_settings} (no project). */
	public ImportSettings defaults(UserAccount user, byte[] file) {
		authorize(user);
		return support.defaults(user, file, null);
	}

	/** What the mapping page shows. */
	public record Mapping(ImportSettings settings, int total, List<List<String>> preview, List<String> headers, boolean authSources,
			List<Option> customFields) {
	}

	/** The mapping page for the file: the headers and the first rows, the user custom fields, the automatic mapping. */
	public Mapping mapping(UserAccount user, byte[] file, ImportSettings s, String uiLanguage) {
		authorize(user);
		List<List<String>> rows = ImportSupport.rows(file, s);
		List<Option> fields = customFields().stream().map(f -> new Option(String.valueOf(f.id()), f.name())).toList();
		Map<String, String[]> auto = new LinkedHashMap<>(AUTO_MAPPABLE);
		if (!ldap) {
			auto.remove("auth_source");
		}
		ImportSupport.autoMap(s, rows.get(0), auto, fields, uiLanguage); // l(): the language of the request
		List<String> headers = rows.get(0).stream().map(h -> h == null ? "" : h).toList();
		return new Mapping(s, rows.size() - 1, rows.subList(0, Math.min(4, rows.size())), headers, ldap, fields);
	}

	/** {@code mappable_custom_fields}: all the user custom fields. */
	private List<CustomField> customFields() {
		return users.userFields();
	}

	/** The mapping of a request: the known keys only, short values. */
	public static Map<String, String> cleanMapping(Map<String, String> mapping) {
		Map<String, String> m = new LinkedHashMap<>();
		mapping.forEach((k, v) -> {
			if (k != null && MAPPING_KEY.matcher(k).matches() && v != null && v.length() <= 30) {
				m.put(k, v);
			}
		});
		return m;
	}

	// =========================================================================================
	// the import and its runs
	// =========================================================================================

	private Optional<Imp> find(UserAccount user, String filename) {
		return support.find(user, filename).filter(i -> TYPE.equals(i.type()));
	}

	/** Starts an import of the file with the settings and the mapping and runs it for at most {@link ImportSupport#MAX_TIME}. */
	public Progress start(UserAccount user, byte[] file, ImportSettings s, String uiLanguage, Function<Map<String, String>, String> errorText) {
		authorize(user);
		s.notifications = "0"; // no account information mail (see the class)
		s.validate();
		List<List<String>> rows = ImportSupport.rows(file, s);
		Imp imp = support.create(user, TYPE, file, s, rows.size() - 1);
		return run(user, imp, rows, uiLanguage, errorText);
	}

	/** Runs an unfinished import of the user again with the same file, from where it stopped. */
	public Progress resume(UserAccount user, String filename, byte[] file, String uiLanguage, Function<Map<String, String>, String> errorText) {
		authorize(user);
		Imp imp = find(user, filename).orElseThrow(() -> new NotFoundException("import " + filename));
		if (imp.finished()) {
			return ImportSupport.done(imp);
		}
		ImportSupport.sameFile(imp, file);
		return run(user, imp, ImportSupport.rows(file, imp.settings()), uiLanguage, errorText);
	}

	private Progress run(UserAccount user, Imp imp, List<List<String>> rows, String uiLanguage, Function<Map<String, String>, String> errorText) {
		String yes = support.language(user).equals("ja") ? "はい" : "yes"; // lu(user, :general_text_yes)
		String ui = ImportSupport.ui(uiLanguage);
		List<CustomField> fields = customFields();
		String defaultLanguage = settings.raw("default_language").orElse("en");
		return support.run(imp, rows, (row, position) -> {
			Long id = null;
			String message = null;
			try {
				id = users.create(build(imp.settings(), row, yes, ui, fields, defaultLanguage), Map.of());
			} catch (ValidationException e) {
				message = errorText.apply(e.fieldErrors());
			} catch (ForbiddenException | NotFoundException e) {
				message = errorText.apply(Map.of("base", "error.forbidden"));
			}
			support.item(imp.id(), position, id, message, null);
		});
	}

	/** {@code UserImport#build_object}: the attributes of a row. */
	private Map<String, Object> build(ImportSettings s, List<String> row, String yes, String ui, List<CustomField> fields, String defaultLanguage) {
		Map<String, Object> a = new LinkedHashMap<>();
		a.put("login", value(s, row, "login"));
		a.put("firstname", value(s, row, "firstname"));
		a.put("lastname", value(s, row, "lastname"));
		a.put("mail", value(s, row, "mail"));
		String language = value(s, row, "language");
		String lang = language == null ? null
				: LANGUAGES.stream().filter(l -> l.toLowerCase(Locale.ROOT).equals(language.toLowerCase(Locale.ROOT))).findFirst().orElse(null);
		a.put("language", lang == null ? defaultLanguage : lang);
		String admin = value(s, row, "admin");
		if (admin != null && (admin.equals(yes) || admin.equals("1"))) {
			a.put("admin", "1");
		}
		String authSource = ldap ? value(s, row, "auth_source") : null;
		if (authSource != null) {
			// AuthSource.find_by(:name => ...): the database's comparison (case ignored in MySQL)
			db.queryOne(PreparedSql.of("select id from auth_sources where LOWER(name) = LOWER(?) order by id", authSource), r -> r.getLong(1))
					.ifPresent(id -> a.put("auth_source_id", String.valueOf(id)));
		}
		String password = value(s, row, "password");
		if (password != null) {
			a.put("password", password);
			a.put("password_confirmation", password);
		}
		String mustChange = value(s, row, "must_change_passwd");
		if (mustChange != null && (mustChange.equals(yes) || mustChange.equals("1"))) {
			a.put("must_change_passwd", "1");
		}
		String status = value(s, row, "status");
		if (status != null && STATUS_BY_LABEL.containsKey(status)) {
			a.put("status", String.valueOf(STATUS_BY_LABEL.get(status)));
		}
		Map<String, Object> cfs = new LinkedHashMap<>();
		for (CustomField f : fields) {
			String key = "cf_" + f.id();
			String v = "date".equals(f.fieldFormat()) ? date(s, row, key) : value(s, row, key);
			if (v != null) {
				List<Option> options = "list".equals(f.fieldFormat()) ? f.possibleValues().stream().map(x -> new Option(x, x)).toList() : List.of();
				cfs.put(String.valueOf(f.id()), support.valueFromKeyword(new ImportSupport.Field(f.id(), f.fieldFormat(), f.multiple(), options), v, ui));
			}
		}
		if (!cfs.isEmpty()) {
			a.put("custom_field_values", cfs);
		}
		return a;
	}

	// =========================================================================================
	// the result
	// =========================================================================================

	/** A saved user of the import ({@code saved_objects}). */
	public record SavedUser(long id, String login, String firstname, String lastname, String mail, boolean admin, int status) {
	}

	public record Result(String id, int total, boolean finished, List<SavedUser> saved, List<Failed> failed) {
	}

	/** {@code ImportsController#show}: an import of the user (also one made with Redmine). */
	public Result result(UserAccount user, String filename) {
		authorize(user);
		Imp imp = find(user, filename).orElseThrow(() -> new NotFoundException("import " + filename));
		List<SavedUser> saved = new ArrayList<>(db.queryList(PreparedSql.of("select u.id, u.login, u.firstname, u.lastname,"
				+ " (select e.address from email_addresses e where e.user_id = u.id and e.is_default = ? order by e.id limit 1), u.admin, u.status"
				+ " from import_items ii join users u on u.id = ii.obj_id where ii.import_id = ? order by u.id", true, imp.id()),
				r -> new SavedUser(r.getLong(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5), r.getBoolean(6), r.getInt(7))));
		return new Result(imp.filename(), imp.totalItems() == null ? 0 : imp.totalItems(), imp.finished(), saved, support.failed(imp.id()));
	}
}
