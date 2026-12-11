/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.imports;

import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.tamacat.dao.BindValue;
import org.tamacat.dao.PreparedSql;
import org.tamacat.sql.Database;
import org.tamacat.tickets.common.ConflictException;
import org.tamacat.tickets.issue.edit.IssueEditService.Option;
import org.tamacat.tickets.issue.query.CsvLocale;
import org.tamacat.tickets.permission.SqlFragment;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.user.UserAccount;

/**
 * What Redmine 7.0.3's imports share ({@code Import}, {@code ImportsController}): the settings
 * guessed from the file, the projects of the mapping, the automatic mapping, the {@code imports}
 * row and its runs ({@code Import#run}), the values of a row ({@code row_value}, {@code row_date}),
 * {@code Principal.detect_by_keyword} and {@code CustomField#value_from_keyword}.
 * <p>
 * The file stays in the browser (T-502): each step and each run sends it, and nothing is stored on
 * the server but the {@code imports} row and its {@code import_items}.
 */
public final class ImportSupport {

	/** The largest file (the browser sends it with each request). */
	public static final int MAX_FILE_SIZE = 5 * 1024 * 1024;

	/** {@code ImportsController#run}: {@code max_time => 10.seconds}. */
	public static final Duration MAX_TIME = Duration.ofSeconds(10);

	private final Database db;
	private final SettingsRepository settings;
	private final Clock clock;
	private final SecureRandom random = new SecureRandom();

	public ImportSupport(Database db, SettingsRepository settings, Clock clock) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	Clock clock() {
		return clock;
	}

	// =========================================================================================
	// languages, settings and the file
	// =========================================================================================

	/** {@code l()}: the request's language, "ja" or "en". */
	static String ui(String language) {
		return language != null && language.startsWith("ja") ? "ja" : "en";
	}

	/** {@code lu(user, ...)}: the user's language, else {@code default_language}. */
	String language(UserAccount user) {
		String l = user.language();
		if (l == null || l.isBlank()) {
			l = settings.raw("default_language").orElse("en");
		}
		return l.startsWith("ja") ? "ja" : "en";
	}

	/**
	 * {@code Import#set_default_settings}: the separator, wrapper, line end and encoding guessed
	 * from the head of the file, the date format of the user's language, no notifications, and
	 * the project when given.
	 */
	ImportSettings defaults(UserAccount user, byte[] file, Long projectId) {
		CsvLocale loc = CsvLocale.of(language(user));
		ImportSettings s = new ImportSettings();
		s.encoding = loc.encoding();
		if (file != null && file.length > 0) {
			byte[] head = head(file);
			String text = new String(head, java.nio.charset.StandardCharsets.ISO_8859_1);
			s.separator = count(text, ';') > count(text, ',') ? ";" : ",";
			s.newline = text.contains("\r\n") ? "\r\n" : "";
			s.wrapper = count(text, '\'') > count(text, '"') ? "'" : "\"";
			s.encoding = guessEncoding(head).orElse(loc.encoding());
		}
		s.dateFormat = language(user).equals("ja") ? "%Y/%m/%d" : "%m/%d/%Y";
		s.notifications = "0";
		if (projectId != null && db.queryOne(PreparedSql.of("select id from projects where id = ?", projectId), r -> r.getLong(1)).isPresent()) {
			s.mapping.put("project_id", String.valueOf(projectId));
		}
		return s;
	}

	/** {@code read_file_head}: 4 KiB, cut after the last line feed. */
	private static byte[] head(byte[] file) {
		if (file.length <= 4096) {
			return file;
		}
		int end = 4096;
		for (int i = 4095; i >= 0; i--) {
			if (file[i] == '\n') {
				end = i + 1;
				break;
			}
		}
		return java.util.Arrays.copyOf(file, end);
	}

	private static int count(String s, char c) {
		int n = 0;
		for (int i = 0; i < s.length(); i++) {
			if (s.charAt(i) == c) {
				n++;
			}
		}
		return n;
	}

	/** {@code Redmine::CodesetUtil.guess_encoding} over {@code repositories_encodings}, as one of {@code Setting::ENCODINGS}. */
	private Optional<String> guessEncoding(byte[] head) {
		List<String> encodings = new ArrayList<>();
		for (String e : settings.raw("repositories_encodings").orElse("").split(",")) {
			if (!e.isBlank()) {
				encodings.add(e.strip());
			}
		}
		if (encodings.isEmpty()) {
			encodings.add("UTF-8");
		}
		for (String e : encodings) {
			Charset cs = CsvFile.charset(e);
			if (cs == null) {
				try {
					cs = Charset.forName(e);
				} catch (IllegalArgumentException ex) {
					continue;
				}
			}
			if (CsvFile.valid(head, cs)) {
				Charset found = cs;
				return CsvFile.ENCODINGS.stream().filter(x -> x.equalsIgnoreCase(e)).findFirst()
						.or(() -> CsvFile.ENCODINGS.stream().filter(x -> found.equals(CsvFile.charset(x))).findFirst());
			}
		}
		return Optional.empty();
	}

	/** The rows of the file with the settings, the header first; at least one row after it. */
	public static List<List<String>> rows(byte[] file, ImportSettings s) {
		List<List<String>> rows = CsvFile.parse(CsvFile.decode(file, s.encoding), s.separator, s.wrapper, s.newline);
		if (rows.size() < 2) {
			throw ImportFileException.noData();
		}
		return rows;
	}

	// =========================================================================================
	// the mapping
	// =========================================================================================

	/** A project for the mapping's list: indented by its level among the listed ones. */
	public record ProjectOption(long id, String name, int level) {
	}

	/** The allowed projects in tree order, with their level among them. */
	List<ProjectOption> projects(Set<Long> allowed) {
		record P(long id, String name, long lft, long rgt) {
		}
		List<P> list = db.queryList(PreparedSql.of("select id, name, lft, rgt from projects order by lft"),
				r -> new P(r.getLong(1), r.getString(2), r.getLong(3), r.getLong(4))).stream().filter(p -> allowed.contains(p.id())).toList();
		List<ProjectOption> out = new ArrayList<>();
		List<P> ancestors = new ArrayList<>();
		for (P p : list) {
			while (!ancestors.isEmpty() && ancestors.get(ancestors.size() - 1).rgt() < p.rgt()) {
				ancestors.remove(ancestors.size() - 1);
			}
			out.add(new ProjectOption(p.id(), p.name(), ancestors.size()));
			ancestors.add(p);
		}
		return out;
	}

	/** {@code Import#project}: the mapped project if allowed, else the first allowed one. */
	static Long project(List<ProjectOption> projects, String mapped) {
		if (mapped != null && mapped.matches("\\d{1,18}")) {
			long id = Long.parseLong(mapped);
			if (projects.stream().anyMatch(p -> p.id() == id)) {
				return id;
			}
		}
		return projects.isEmpty() ? null : projects.get(0).id();
	}

	/** {@code "value:{id}"} of the mapping, when it is one of the options. */
	static Long fixedValue(String mapped, List<Option> options) {
		Matcher m = mapped == null ? null : Pattern.compile("\\Avalue:(\\d{1,18})\\z").matcher(mapped);
		if (m != null && m.matches()) {
			String id = m.group(1);
			if (options.stream().anyMatch(t -> t.id().equals(id))) {
				return Long.parseLong(id);
			}
		}
		return null;
	}

	/**
	 * {@code auto_map_fields}: a field not in the mapping yet takes the column with its name or
	 * label in the language (case ignored); then the custom fields by "cf_{id}" or their name.
	 */
	static void autoMap(ImportSettings s, List<String> header, Map<String, String[]> autoMappable, List<Option> fields, String language) {
		if (CsvFile.blank(s.encoding)) {
			return;
		}
		List<String> headers = header.stream().map(h -> h == null ? null : h.toLowerCase(Locale.ROOT)).toList();
		int lang = ui(language).equals("ja") ? 1 : 0;
		autoMappable.forEach((field, labels) -> {
			if (s.mapping.containsKey(field)) {
				return;
			}
			int i = headers.indexOf(field);
			if (i < 0) {
				i = headers.indexOf(labels[lang].toLowerCase(Locale.ROOT));
			}
			if (i >= 0) {
				s.mapping.put(field, String.valueOf(i));
			}
		});
		for (Option f : fields) {
			String key = "cf_" + f.id();
			if (s.mapping.containsKey(key)) {
				continue;
			}
			int i = headers.indexOf(key);
			if (i < 0) {
				i = headers.indexOf(f.name().toLowerCase(Locale.ROOT));
			}
			if (i >= 0) {
				s.mapping.put(key, String.valueOf(i));
			}
		}
	}

	// =========================================================================================
	// the import and its runs
	// =========================================================================================

	/** The state of an import after a run. */
	public record Progress(String id, int current, int total, boolean finished) {
	}

	/** An {@code imports} row. */
	record Imp(long id, String type, String filename, long userId, ImportSettings settings, Integer totalItems, boolean finished) {
	}

	/** An import of the user (any type, also one made with Redmine). */
	Optional<Imp> find(UserAccount user, String filename) {
		if (filename == null || !filename.matches("[0-9a-f]{1,64}")) {
			return Optional.empty();
		}
		return db.queryOne(PreparedSql.of("select id, type, filename, user_id, settings, total_items, finished from imports"
				+ " where user_id = ? and filename = ?", user.id(), filename),
				r -> new Imp(r.getLong(1), r.getString(2), r.getString(3), r.getLong(4), ImportSettings.fromYaml(r.getString(5)),
						r.getNullableInt(6), r.getBoolean(7)));
	}

	/** The type of an import of the user ({@code IssueImport}, {@code TimeEntryImport} ...). */
	public Optional<String> type(UserAccount user, String filename) {
		return find(user, filename).map(Imp::type);
	}

	static String digest(byte[] file) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Creates the {@code imports} row of a new import (a random file name, as Redmine's; no file is written). */
	Imp create(UserAccount user, String type, byte[] file, ImportSettings s, int total) {
		s.digest = digest(file);
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		byte[] name = new byte[16];
		random.nextBytes(name);
		String filename = HexFormat.of().formatHex(name);
		long id = db.inTransaction(tx -> tx.insertAndGetKey(PreparedSql.of("insert into imports (type, user_id, filename, settings, total_items,"
				+ " finished, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)", type, user.id(), filename, s.toYaml(), total, false, now,
				now)));
		return new Imp(id, type, filename, user.id(), s, total, false);
	}

	/** The progress of a finished import. */
	static Progress done(Imp imp) {
		int total = imp.totalItems() == null ? 0 : imp.totalItems();
		return new Progress(imp.filename(), total, total, true);
	}

	/** Refuses another file than the one the import started with. */
	static void sameFile(Imp imp, byte[] file) {
		if (imp.settings().digest != null && !imp.settings().digest.equals(digest(file))) {
			throw new ConflictException("error.import.otherFile");
		}
	}

	/** Imports one row of a run. */
	interface RowImporter {
		void importRow(List<String> row, int position);

		/** Whether the settings (callbacks) changed and must be saved. */
		default boolean settingsChanged() {
			return false;
		}
	}

	/** {@code Import#run}: the rows after the last imported one, until the time is up. */
	Progress run(Imp imp, List<List<String>> rows, RowImporter importer) {
		int resumeAfter = db.queryOne(PreparedSql.of("select max(position) from import_items where import_id = ?", imp.id()),
				r -> r.getNullableInt(1) == null ? 0 : r.getNullableInt(1)).orElse(0);
		Instant started = clock.instant();
		int imported = 0;
		int current = 0;
		boolean interrupted = false;
		for (int position = 1; position < rows.size(); position++) {
			if (Duration.between(started, clock.instant()).compareTo(MAX_TIME) >= 0) {
				interrupted = true;
				break;
			}
			if (position > resumeAfter) {
				importer.importRow(rows.get(position), position);
				imported++;
			}
			current = position;
		}
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		boolean finished = imported == 0 || !interrupted;
		int cur = current;
		db.inTransaction(tx -> {
			if (importer.settingsChanged()) {
				tx.update(PreparedSql.of("update imports set settings = ?, updated_at = ? where id = ?", imp.settings().toYaml(), now, imp.id()));
			}
			if (finished) {
				if (imp.totalItems() == null) {
					tx.update(PreparedSql.of("update imports set total_items = ? where id = ?", cur, imp.id()));
				}
				tx.update(PreparedSql.of("update imports set finished = ?, updated_at = ? where id = ?", true, now, imp.id()));
			}
			return null;
		});
		int total = imp.totalItems() == null ? cur : imp.totalItems();
		return new Progress(imp.filename(), current, total, finished);
	}

	/** An {@code import_items} row: the saved object or the messages. */
	void item(long importId, int position, Long objId, String message, String uniqueId) {
		db.update(PreparedSql.of("insert into import_items (import_id, position, obj_id, message, unique_id) values (?, ?, ?, ?, ?)", importId,
				position, objId == null ? BindValue.ofNull(java.sql.Types.INTEGER) : (Object) objId.longValue(),
				message == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : message,
				uniqueId == null ? BindValue.ofNull(java.sql.Types.VARCHAR) : uniqueId));
	}

	/** An unsaved row ({@code unsaved_items}): its position and the messages. */
	public record Failed(int position, String message) {
	}

	List<Failed> failed(long importId) {
		return db.queryList(PreparedSql.of("select position, message from import_items where import_id = ? and obj_id is null order by id", importId),
				r -> new Failed(r.getInt(1), r.getString(2)));
	}

	// =========================================================================================
	// the values of a row
	// =========================================================================================

	/** {@code row_value}: the mapped column's value, null when blank. */
	static String value(ImportSettings s, List<String> row, String key) {
		String index = s.mapping.get(key);
		if (CsvFile.blank(index)) {
			return null;
		}
		long i = rubyToI(index);
		if (i < 0) {
			i += row.size();
		}
		if (i < 0 || i >= row.size()) {
			return null;
		}
		return CsvFile.presence(row.get((int) i));
	}

	/** Ruby's {@code String#to_i}. */
	static long rubyToI(String s) {
		Matcher m = Pattern.compile("\\A\\s*([+-]?\\d{1,9})").matcher(s);
		return m.find() ? Long.parseLong(m.group(1)) : 0;
	}

	/** {@code row_date}: the date in the date format ("YYYY-MM-DD"), or the value as it is. */
	static String date(ImportSettings s, List<String> row, String key) {
		String v = value(s, row, key);
		if (v == null) {
			return null;
		}
		String format = ImportSettings.DATE_FORMATS.contains(s.dateFormat) ? s.dateFormat : ImportSettings.DATE_FORMATS.get(0);
		LocalDate d = strptime(v, format);
		return d == null ? v : d.toString();
	}

	/** {@code Date.strptime} for the formats of {@code DATE_FORMATS}. */
	static LocalDate strptime(String v, String format) {
		StringBuilder re = new StringBuilder("\\A");
		List<Character> order = new ArrayList<>();
		for (int i = 0; i < format.length(); i++) {
			char c = format.charAt(i);
			if (c == '%' && i + 1 < format.length()) {
				char d = format.charAt(++i);
				re.append(d == 'Y' ? "([+-]?\\d+)" : "(\\d{1,2})");
				order.add(d);
			} else {
				re.append(Pattern.quote(String.valueOf(c)));
			}
		}
		Matcher m = Pattern.compile(re.append("\\z").toString()).matcher(v);
		if (!m.matches()) {
			return null;
		}
		try {
			int y = 0;
			int mo = 0;
			int d = 0;
			for (int i = 0; i < order.size(); i++) {
				int n = Integer.parseInt(m.group(i + 1));
				switch (order.get(i)) {
				case 'Y' -> y = n;
				case 'm' -> mo = n;
				default -> d = n;
				}
			}
			return LocalDate.of(y, mo, d);
		} catch (RuntimeException e) {
			return null;
		}
	}

	/** Ruby's {@code casecmp == 0}: equal with ASCII letters' case ignored. */
	static boolean casecmp(String a, String b) {
		if (a == null || b == null || a.length() != b.length()) {
			return false;
		}
		for (int i = 0; i < a.length(); i++) {
			char x = a.charAt(i);
			char y = b.charAt(i);
			if (x != y && !(x < 128 && y < 128 && Character.toLowerCase(x) == Character.toLowerCase(y))) {
				return false;
			}
		}
		return true;
	}

	private record Principal(long id, String type, String login, String mail, String firstname, String lastname, String name) {
	}

	/** {@code Principal.detect_by_keyword}: login, mail, "first last", then the name, among the given principals (in their order). */
	Optional<Long> detectByKeyword(List<Option> principals, String keyword) {
		if (CsvFile.blank(keyword) || principals.isEmpty()) {
			return Optional.empty();
		}
		List<Long> ids = principals.stream().map(o -> Long.parseLong(o.id())).toList();
		Map<Long, Principal> byId = new HashMap<>();
		Map<Long, String> mails = new HashMap<>();
		db.queryList(SqlFragment.of("is_default = ?", true).and(SqlFragment.in("user_id", new ArrayList<>(ids)))
				.toSql("select user_id, address from email_addresses where").append("order by id"), r -> new Object[] { r.getLong(1), r.getString(2) })
				.forEach(x -> mails.putIfAbsent((Long) x[0], (String) x[1]));
		db.queryList(SqlFragment.in("id", new ArrayList<>(ids)).toSql("select id, type, login, firstname, lastname from users where"),
				r -> new Principal(r.getLong("id"), r.getString("type"), r.getString("login"), mails.get(r.getLong("id")), r.getString("firstname"),
						r.getString("lastname"), null))
				.forEach(p -> byId.put(p.id(), p));
		List<Principal> list = new ArrayList<>();
		for (Option o : principals) {
			Principal p = byId.get(Long.parseLong(o.id()));
			if (p != null) {
				list.add(new Principal(p.id(), p.type(), p.login(), p.mail(), p.firstname(), p.lastname(), o.name()));
			}
		}
		Optional<Principal> found = list.stream().filter(p -> casecmp(keyword, p.login() == null ? "" : p.login())).findFirst();
		if (found.isEmpty()) {
			found = list.stream().filter(p -> casecmp(keyword, p.mail() == null ? "" : p.mail())).findFirst();
		}
		if (found.isEmpty() && keyword.contains(" ")) {
			String[] parts = keyword.strip().split("\\s+");
			if (parts.length >= 2) {
				found = list.stream().filter(p -> "User".equals(p.type()) && casecmp(parts[0], p.firstname() == null ? "" : p.firstname())
						&& casecmp(parts[1], p.lastname() == null ? "" : p.lastname())).findFirst();
			}
		}
		if (found.isEmpty()) {
			found = list.stream().filter(p -> casecmp(keyword, p.name())).findFirst();
		}
		return found.map(Principal::id);
	}

	/** A custom field to read a value for: its format, whether it takes several values, and its choices (lists, users, versions). */
	record Field(long id, String format, boolean multiple, List<Option> options) {
	}

	/**
	 * {@code CustomField#value_from_keyword}: a list's value, a key/value list's id (by name), a
	 * user ({@code detect_by_keyword}), a version (by name), a boolean ("Yes" / "No" of the
	 * request's language); other formats take the text. A multiple field splits on commas (a value
	 * may contain commas). A value that matches nothing is blank.
	 */
	Object valueFromKeyword(Field f, String keyword, String uiLanguage) {
		String format = f.format() == null ? "string" : f.format();
		Function<String, String> lookup = switch (format) {
		case "enumeration" -> k -> db.queryOne(PreparedSql.of("select id from custom_field_enumerations where custom_field_id = ?"
				+ " and LOWER(name) LIKE LOWER(?) order by id", f.id(), k), r -> String.valueOf(r.getLong(1))).orElse(null);
		case "user" -> k -> detectByKeyword(f.options(), k).map(String::valueOf).orElse(null);
		case "bool" -> {
			CsvLocale loc = CsvLocale.of(ui(uiLanguage));
			yield k -> casecmp(k, loc.yes()) ? "1" : casecmp(k, loc.no()) ? "0" : null;
		}
		case "list", "version" -> {
			if (f.options().isEmpty()) {
				yield null;
			}
			yield k -> f.options().stream().filter(o -> casecmp(k, o.name())).map(Option::id).findFirst().orElse(null);
		}
		default -> null;
		};
		if (lookup == null) {
			return keyword;
		}
		if (!f.multiple()) {
			String v = lookup.apply(keyword.strip());
			return v == null ? "" : v;
		}
		// parse_keyword: the longest prefix (cut at commas) that matches, then the rest
		List<String> values = new ArrayList<>();
		String rest = keyword;
		while (!rest.isEmpty()) {
			String k = rest;
			while (true) {
				String v = lookup.apply(k.strip());
				if (v != null) {
					values.add(v);
					break;
				}
				int comma = k.lastIndexOf(',');
				if (comma < 0) {
					break;
				}
				k = k.substring(0, comma);
			}
			// keyword.slice!(/\A#{k},?/)
			if (rest.startsWith(k)) {
				rest = rest.substring(k.length());
				if (rest.startsWith(",")) {
					rest = rest.substring(1);
				}
			} else {
				break;
			}
		}
		return values;
	}
}
