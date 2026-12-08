/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.admin;

import java.net.URI;
import java.net.URISyntaxException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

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
 * Custom fields (T-301, Redmine's {@code CustomFieldsController}, {@code CustomField} and
 * {@code Redmine::FieldFormat}): the attributes of a field of any customized type, its format's
 * options ({@code format_store}), roles, trackers and projects, the validation of the field and
 * of its default value, and the values of key/value lists ({@code custom_field_enumerations}).
 */
public final class CustomFieldAdmin {

	public static final List<String> TYPES = List.of("IssueCustomField", "TimeEntryCustomField", "ProjectCustomField", "VersionCustomField",
			"DocumentCustomField", "UserCustomField", "GroupCustomField", "TimeEntryActivityCustomField", "IssuePriorityCustomField",
			"DocumentCategoryCustomField");
	/** Redmine::FieldFormat.available_formats. */
	public static final List<String> FORMATS = List.of("string", "text", "link", "int", "float", "date", "list", "bool", "enumeration", "user",
			"version", "attachment", "progressbar");
	/** The format_store accessors (all formats' field_attributes). */
	public static final List<String> STORE_KEYS = List.of("url_pattern", "full_width_layout", "text_formatting", "thousands_delimiter",
			"default_value_mode", "edit_tag_style", "user_role", "version_status", "extensions_allowed", "ratio_interval");
	private static final Set<String> SEARCHABLE = Set.of("string", "text", "list");
	private static final Set<String> MULTIPLE = Set.of("list", "enumeration", "user", "version");
	private static final Set<String> UNBOUNDED = Set.of("string", "text", "link", "int", "float", "date", "progressbar");
	/** Types whose copy takes the roles (and for issues, the trackers and projects). */
	private static final Set<String> COPY_ROLES = Set.of("IssueCustomField", "TimeEntryCustomField", "ProjectCustomField", "VersionCustomField");
	private static final Positioned POSITIONED = new Positioned("custom_fields", "type");
	private static final Pattern TOKENS = Pattern.compile("%(value|id|project_id|project_identifier|m\\d+)%");

	/** A row of {@code custom_fields} with its YAML columns read. */
	public record Field(long id, String type, String name, String fieldFormat, List<String> possibleValues, String rawPossibleValues,
			String regexp, Integer minLength, Integer maxLength, boolean isRequired, boolean isForAll, boolean isFilter, Integer position,
			Boolean searchable, String defaultValue, Boolean editable, boolean visible, Boolean multiple, Map<String, Object> formatStore,
			String rawFormatStore, String description, List<Long> roleIds, List<Long> trackerIds, List<Long> projectIds) {
	}

	/** A value of a key/value list. */
	public record Enumeration(long id, long customFieldId, String name, boolean active, int position) {
	}

	private final Database db;
	private final SettingsRepository settings;

	public CustomFieldAdmin(Database db, SettingsRepository settings) {
		this.db = Objects.requireNonNull(db, "db");
		this.settings = Objects.requireNonNull(settings, "settings");
	}

	public List<Field> list() {
		return db.queryList(PreparedSql.of("select * from custom_fields order by type, position, id"), r -> map(db, r));
	}

	public Field find(long id) {
		return find(db, id).orElseThrow(() -> new NotFoundException("custom field " + id));
	}

	private static Optional<Field> find(SqlOperations db, long id) {
		return db.queryOne(PreparedSql.of("select * from custom_fields where id = ?", id), r -> map(db, r));
	}

	private static Field map(SqlOperations db, org.tamacat.sql.Row r) throws java.sql.SQLException {
		long id = r.getLong("id");
		String pv = r.getString("possible_values");
		String fs = r.getString("format_store");
		String type = r.getString("type");
		return new Field(id, type, r.getString("name"), r.getString("field_format"), readList(pv), pv, r.getString("regexp"),
				r.getNullableInt("min_length"), r.getNullableInt("max_length"), r.getBoolean("is_required"), r.getBoolean("is_for_all"),
				r.getBoolean("is_filter"), r.getNullableInt("position"), nullableBool(r, "searchable"), r.getString("default_value"),
				nullableBool(r, "editable"), r.getBoolean("visible"), nullableBool(r, "multiple"), readStore(fs), fs, r.getString("description"),
				ids(db, "custom_fields_roles", "role_id", id),
				"IssueCustomField".equals(type) ? ids(db, "custom_fields_trackers", "tracker_id", id) : List.of(),
				"IssueCustomField".equals(type) ? ids(db, "custom_fields_projects", "project_id", id) : List.of());
	}

	private static Boolean nullableBool(org.tamacat.sql.Row r, String column) throws java.sql.SQLException {
		Integer i = r.getNullableInt(column);
		return i == null ? null : i != 0;
	}

	private static List<Long> ids(SqlOperations db, String table, String column, long id) {
		return db.queryList(PreparedSql.of("select " + column + " from " + table + " where custom_field_id = ? order by " + column, id),
				r -> r.getLong(1));
	}

	private static List<String> readList(String yaml) {
		List<String> out = new ArrayList<>();
		if (yaml != null && !yaml.isBlank()) {
			try {
				if (RubyYaml.load(yaml) instanceof List<?> l) {
					l.forEach(x -> out.add(x == null ? "" : String.valueOf(x)));
				}
			} catch (UnsupportedYamlException e) {
				// CustomField#possible_values: not an array is []
			}
		}
		return out;
	}

	private static Map<String, Object> readStore(String yaml) {
		Map<String, Object> out = new LinkedHashMap<>();
		if (yaml != null && !yaml.isBlank()) {
			try {
				if (RubyYaml.load(yaml) instanceof Map<?, ?> m) {
					m.forEach((k, v) -> out.put(k instanceof RubySymbol s ? s.name() : String.valueOf(k), v));
				}
			} catch (UnsupportedYamlException e) {
				// unreadable: empty
			}
		}
		return out;
	}

	// ---- create / update ---------------------------------------------------------------------

	/** The editable state of a field while its attributes are assigned. */
	private static final class State {
		String type;
		String name;
		String fieldFormat;
		List<String> possibleValues;
		boolean possibleValuesChanged;
		String regexp;
		Integer minLength;
		Integer maxLength;
		Boolean isRequired;
		Boolean isForAll;
		Boolean isFilter;
		Integer position;
		Boolean searchable;
		String defaultValue;
		Boolean editable;
		Boolean visible;
		Boolean multiple;
		Map<String, Object> store;
		boolean storeChanged;
		String description;
		List<Long> roleIds;
		List<Long> trackerIds;
		List<Long> projectIds;
		List<Enumeration> copiedEnumerations = List.of();
	}

	/**
	 * {@code POST /custom_fields}: {@code type} is one of {@link #TYPES} (else not found);
	 * {@code copyFrom} copies another field first (its values, roles, trackers, projects).
	 */
	public long create(String type, Map<String, ?> params, Long copyFrom) {
		if (!TYPES.contains(type)) {
			throw new NotFoundException("custom field type " + type);
		}
		return db.inTransaction(tx -> {
			State s = new State();
			s.type = type;
			s.name = "";
			s.fieldFormat = "";
			s.possibleValues = null;
			s.regexp = "";
			s.isRequired = false;
			s.isForAll = false;
			s.isFilter = false;
			s.searchable = false;
			s.editable = true;
			s.visible = true;
			s.multiple = false;
			s.store = null;
			s.roleIds = List.of();
			s.trackerIds = List.of();
			s.projectIds = List.of();
			if (copyFrom != null) {
				find(tx, copyFrom).ifPresent(src -> copy(tx, s, src));
			}
			assign(tx, s, new Attrs(params), true);
			return save(tx, null, s);
		});
	}

	private static void copy(SqlOperations tx, State s, Field src) {
		s.fieldFormat = src.fieldFormat();
		// attributes= goes through possible_values=: nil becomes []
		s.possibleValues = possibleValues(src.rawPossibleValues() == null ? "" : new ArrayList<Object>(src.possibleValues()));
		s.possibleValuesChanged = true;
		s.regexp = src.regexp();
		s.minLength = src.minLength();
		s.maxLength = src.maxLength();
		s.isRequired = src.isRequired();
		s.isForAll = src.isForAll();
		s.isFilter = src.isFilter();
		s.searchable = src.searchable();
		s.defaultValue = src.defaultValue();
		s.editable = src.editable();
		s.visible = src.visible();
		s.multiple = src.multiple();
		s.store = src.rawFormatStore() == null ? null : new LinkedHashMap<>(src.formatStore());
		s.storeChanged = src.rawFormatStore() != null;
		s.description = src.description();
		s.copiedEnumerations = enumerations(tx, src.id());
		if (!s.copiedEnumerations.isEmpty()) {
			s.defaultValue = null;
		}
		if (COPY_ROLES.contains(s.type)) {
			s.roleIds = src.roleIds();
		}
		if ("IssueCustomField".equals(s.type)) {
			s.trackerIds = src.trackerIds();
			s.projectIds = src.projectIds();
		}
	}

	/** {@code PUT /custom_fields/{id}}: roles, trackers and projects are written at once (even when the rest is invalid). */
	public void update(long id, Map<String, ?> params) {
		Field f = find(id);
		Attrs p = new Attrs(params);
		db.inTransaction(tx -> {
			writeIds(tx, id, f.type(), p);
			return null;
		});
		db.inTransaction(tx -> {
			Field old = find(tx, id).orElseThrow();
			State s = new State();
			s.type = old.type();
			s.name = old.name();
			s.fieldFormat = old.fieldFormat();
			s.possibleValues = old.rawPossibleValues() == null ? null : old.possibleValues();
			s.regexp = old.regexp();
			s.minLength = old.minLength();
			s.maxLength = old.maxLength();
			s.isRequired = old.isRequired();
			s.isForAll = old.isForAll();
			s.isFilter = old.isFilter();
			s.position = old.position();
			s.searchable = old.searchable();
			s.defaultValue = old.defaultValue();
			s.editable = old.editable();
			s.visible = old.visible();
			s.multiple = old.multiple();
			s.store = old.rawFormatStore() == null ? null : new LinkedHashMap<>(old.formatStore());
			s.description = old.description();
			s.roleIds = old.roleIds();
			s.trackerIds = old.trackerIds();
			s.projectIds = old.projectIds();
			assign(tx, s, p, false);
			return save(tx, old, s);
		});
	}

	private static void writeIds(SqlOperations tx, long id, String type, Attrs p) {
		if (p.has("role_ids")) {
			replace(tx, "custom_fields_roles", "role_id", id, TrackerAdmin.existing(tx, "roles", p.ids("role_ids")));
		}
		if ("IssueCustomField".equals(type)) {
			if (p.has("project_ids")) {
				replace(tx, "custom_fields_projects", "project_id", id, TrackerAdmin.existing(tx, "projects", p.ids("project_ids")));
			}
			if (p.has("tracker_ids")) {
				replace(tx, "custom_fields_trackers", "tracker_id", id, TrackerAdmin.existing(tx, "trackers", p.ids("tracker_ids")));
			}
		}
	}

	private static void replace(SqlOperations tx, String table, String column, long fieldId, List<Long> ids) {
		List<Long> current = tx.queryList(PreparedSql.of("select " + column + " from " + table + " where custom_field_id = ?", fieldId),
				r -> r.getLong(1));
		for (Long c : current) {
			if (!ids.contains(c)) {
				tx.update(PreparedSql.of("delete from " + table + " where custom_field_id = ? and " + column + " = ?", fieldId, c));
			}
		}
		for (Long i : ids) {
			if (!current.contains(i)) {
				tx.update(PreparedSql.of("insert into " + table + " (custom_field_id, " + column + ") values (?, ?)", fieldId, i));
			}
		}
	}

	/** safe_attributes=: the parameters in their order. */
	private static void assign(SqlOperations tx, State s, Attrs p, boolean isNew) {
		for (String key : p.keys()) {
			Object v = p.raw(key);
			switch (key) {
				case "name" -> s.name = p.string(key);
				case "field_format" -> {
					if (isNew) {
						s.fieldFormat = p.string(key);
					}
				}
				case "possible_values" -> {
					s.possibleValues = possibleValues(v);
					s.possibleValuesChanged = true;
				}
				case "regexp" -> s.regexp = p.string(key);
				case "min_length" -> s.minLength = p.integer(key);
				case "max_length" -> s.maxLength = p.integer(key);
				case "is_required" -> s.isRequired = Attrs.asBool(v);
				case "is_for_all" -> s.isForAll = Attrs.asBool(v);
				case "is_filter" -> s.isFilter = Attrs.asBool(v);
				case "position" -> s.position = p.integer(key);
				case "searchable" -> s.searchable = Attrs.asBool(v);
				case "default_value" -> s.defaultValue = p.string(key);
				case "editable" -> s.editable = Attrs.asBool(v);
				case "visible" -> s.visible = Attrs.asBool(v);
				case "multiple" -> s.multiple = Attrs.asBool(v);
				case "description" -> s.description = p.string(key);
				case "role_ids" -> s.roleIds = TrackerAdmin.existing(tx, "roles", p.ids(key));
				case "tracker_ids" -> {
					if ("IssueCustomField".equals(s.type)) {
						s.trackerIds = TrackerAdmin.existing(tx, "trackers", p.ids(key));
					}
				}
				case "project_ids" -> {
					if ("IssueCustomField".equals(s.type)) {
						s.projectIds = TrackerAdmin.existing(tx, "projects", p.ids(key));
					}
				}
				default -> {
					if (STORE_KEYS.contains(key)) {
						if (s.store == null) {
							s.store = new LinkedHashMap<>();
						}
						Object value = v instanceof List<?> l ? new ArrayList<Object>(l) : v == null ? null : String.valueOf(v);
						if (!s.store.containsKey(key) || !Objects.equals(s.store.get(key), value)) {
							s.store.put(key, value);
							s.storeChanged = true;
						}
					}
				}
			}
		}
	}

	/** CustomField#possible_values=: a list (stripped, blanks dropped) or a text split on line breaks. */
	static List<String> possibleValues(Object v) {
		List<String> out = new ArrayList<>();
		if (v instanceof List<?> l) {
			for (Object o : l) {
				if (o != null) {
					String s = rubyStrip(String.valueOf(o));
					if (!s.isBlank()) {
						out.add(s);
					}
				}
			}
			return out;
		}
		String text = v == null ? "" : String.valueOf(v);
		return possibleValues(List.of((Object[]) text.split("[\\n\\r]+")));
	}

	/** String#strip: whitespace and NUL. */
	static String rubyStrip(String s) {
		int b = 0;
		int e = s.length();
		while (b < e && isRubySpace(s.charAt(b))) {
			b++;
		}
		while (e > b && (isRubySpace(s.charAt(e - 1)) || s.charAt(e - 1) == '\0')) {
			e--;
		}
		return s.substring(b, e);
	}

	private static boolean isRubySpace(char c) {
		return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r';
	}

	private long save(SqlOperations tx, Field old, State s) {
		String format = s.fieldFormat == null ? "" : s.fieldFormat;
		// set_searchable (before_validation)
		if (!SEARCHABLE.contains(format)) {
			s.searchable = false;
		}
		if (!MULTIPLE.contains(format)) {
			s.multiple = false;
		}
		Checks c = new Checks();
		c.presence("name", s.name).presence("field_format", s.fieldFormat)
				.unique(tx, "name", "custom_fields", "name", s.name, old == null ? null : old.id(), "type = ?", s.type)
				.maxLength("name", s.name, 30).maxLength("regexp", s.regexp, 255).inclusion("field_format", s.fieldFormat, FORMATS);
		validateField(tx, c, old, s, format);
		c.throwIfAny();
		// before_save: the format's adjustments
		if (format.equals("date")) {
			Object mode = store(s, "default_value_mode");
			putStore(s, "default_value_mode", "date_offset".equals(mode) ? "date_offset" : "fixed_date");
			if ("date_offset".equals(mode)) {
				s.defaultValue = s.defaultValue == null ? "" : rubyStrip(s.defaultValue);
			}
		} else if (format.equals("user") || format.equals("version")) {
			String key = format.equals("user") ? "user_role" : "version_status";
			if (store(s, key) instanceof List<?> l) {
				List<Object> kept = new ArrayList<>();
				l.forEach(x -> {
					String v = x == null ? "" : String.valueOf(x);
					if (!v.isBlank()) {
						kept.add(v);
					}
				});
				if (kept.size() != l.size()) {
					putStore(s, key, kept);
				}
			}
		} else if (format.equals("progressbar")) {
			Object ri = store(s, "ratio_interval");
			if (ri == null || String.valueOf(ri).isBlank()) {
				putStore(s, "ratio_interval", (long) rubyToI(settings.raw("issue_done_ratio_interval").orElse("10")));
			}
		}
		Map<String, Object> scope = POSITIONED.scope(s.type);
		Integer position = s.position;
		if (position == null) {
			position = POSITIONED.defaultPosition(tx, scope, old == null);
		}
		Object pv = old != null && !s.possibleValuesChanged ? nullable(old.rawPossibleValues())
				: s.possibleValues == null ? BindValue.ofNull(Types.VARCHAR) : RubyYaml.dump(new ArrayList<Object>(s.possibleValues));
		Object fs = old != null && !s.storeChanged ? nullable(old.rawFormatStore())
				: s.store == null ? BindValue.ofNull(Types.VARCHAR) : RubyYaml.dump(new LinkedHashMap<Object, Object>(s.store));
		Object[] values = {s.name, s.fieldFormat, pv, nullable(s.regexp), nullableInt(s.minLength), nullableInt(s.maxLength), bool(s.isRequired),
				bool(s.isForAll), bool(s.isFilter), position, nullableBool(s.searchable), nullable(s.defaultValue), nullableBool(s.editable),
				bool(s.visible), nullableBool(s.multiple), fs, nullable(s.description)};
		long id;
		if (old == null) {
			Object[] binds = new Object[values.length + 1];
			binds[0] = s.type;
			System.arraycopy(values, 0, binds, 1, values.length);
			id = tx.insertAndGetKey(PreparedSql.of("insert into custom_fields (type, name, field_format, possible_values, `regexp`, min_length,"
					+ " max_length, is_required, is_for_all, is_filter, position, searchable, default_value, editable, visible, multiple,"
					+ " format_store, description) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", binds));
			for (Long r : s.roleIds) {
				tx.update(PreparedSql.of("insert into custom_fields_roles (custom_field_id, role_id) values (?, ?)", id, r));
			}
			for (Long p : s.projectIds) {
				tx.update(PreparedSql.of("insert into custom_fields_projects (custom_field_id, project_id) values (?, ?)", id, p));
			}
			for (Long t : s.trackerIds) {
				tx.update(PreparedSql.of("insert into custom_fields_trackers (custom_field_id, tracker_id) values (?, ?)", id, t));
			}
			for (Enumeration e : s.copiedEnumerations) {
				int max = tx.queryOne(PreparedSql.of("select coalesce(max(position), 0) from custom_field_enumerations where custom_field_id = ?",
						id), r -> r.getInt(1)).orElse(0);
				tx.insertAndGetKey(PreparedSql.of("insert into custom_field_enumerations (custom_field_id, name, active, position)"
						+ " values (?, ?, ?, ?)", id, e.name(), e.active(), max + 1));
			}
		} else {
			id = old.id();
			Object[] binds = new Object[values.length + 1];
			System.arraycopy(values, 0, binds, 0, values.length);
			binds[values.length] = id;
			tx.update(PreparedSql.of("update custom_fields set name = ?, field_format = ?, possible_values = ?, `regexp` = ?, min_length = ?,"
					+ " max_length = ?, is_required = ?, is_for_all = ?, is_filter = ?, position = ?, searchable = ?, default_value = ?,"
					+ " editable = ?, visible = ?, multiple = ?, format_store = ?, description = ? where id = ?", binds));
		}
		POSITIONED.afterSave(tx, id, old == null, scope, scope, old == null ? null : old.position(), position);
		if (old != null) {
			// handle_multiplicity_change: one value (the last) per object when the field stops being multiple
			if (Boolean.TRUE.equals(old.multiple()) && !Boolean.TRUE.equals(s.multiple)) {
				List<Long> dup = tx.queryList(PreparedSql.of("select id from custom_values where custom_field_id = ? and exists (select 1 from"
						+ " custom_values cve where cve.custom_field_id = custom_values.custom_field_id and cve.customized_type ="
						+ " custom_values.customized_type and cve.customized_id = custom_values.customized_id and cve.id > custom_values.id)", id),
						r -> r.getLong(1));
				for (Long d : dup) {
					tx.update(PreparedSql.of("delete from custom_values where id = ?", d));
				}
			}
			if (!old.visible() && Boolean.TRUE.equals(s.visible)) {
				tx.update(PreparedSql.of("delete from custom_fields_roles where custom_field_id = ?", id));
			}
		}
		return id;
	}

	private static Object store(State s, String key) {
		return s.store == null ? null : s.store.get(key);
	}

	private static void putStore(State s, String key, Object value) {
		if (s.store == null) {
			s.store = new LinkedHashMap<>();
		}
		if (!s.store.containsKey(key) || !Objects.equals(s.store.get(key), value)) {
			s.store.put(key, value);
			s.storeChanged = true;
		}
	}

	private static Object nullable(String s) {
		return s == null ? BindValue.ofNull(Types.VARCHAR) : s;
	}

	private static Object nullableInt(Integer i) {
		return i == null ? BindValue.ofNull(Types.INTEGER) : i;
	}

	private static Object nullableBool(Boolean b) {
		return b == null ? BindValue.ofNull(Types.TINYINT) : b;
	}

	/** NOT NULL booleans: nil is stored as false. */
	private static boolean bool(Boolean b) {
		return b != null && b;
	}

	// ---- validation --------------------------------------------------------------------------

	private void validateField(SqlOperations tx, Checks c, Field old, State s, String format) {
		// format.validate_custom_field
		Object pattern = store(s, "url_pattern");
		if (pattern != null && !String.valueOf(pattern).isBlank() && !safeScheme(TOKENS.matcher(String.valueOf(pattern)).replaceAll(""))) {
			c.add("url_pattern", "error.invalid");
		}
		if (format.equals("list") && (s.possibleValues == null || s.possibleValues.isEmpty())) {
			c.add("possible_values", "error.blank");
		}
		boolean regexpInvalid = false;
		if (s.regexp != null && !s.regexp.isBlank()) {
			if (rubyRegexp(s.regexp) == null) {
				c.add("regexp", "error.invalid");
				regexpInvalid = true;
			}
		}
		if (format.equals("date") && "date_offset".equals(store(s, "default_value_mode"))) {
			String v = s.defaultValue == null ? "" : rubyStrip(s.defaultValue);
			if (!v.isBlank() && !v.matches("[+-]?\\d+(_\\d+)*")) {
				c.add("default_value", "error.notANumber");
			}
		} else if (s.defaultValue != null && !s.defaultValue.isBlank() && !regexpInvalid) {
			String err = validateValue(tx, old, s, format, s.defaultValue);
			if (err != null) {
				c.add("default_value", err);
			}
		}
		// IssueCustomField / TimeEntryCustomField: roles when not visible to all
		if ((s.type.equals("IssueCustomField") || s.type.equals("TimeEntryCustomField")) && !Boolean.TRUE.equals(s.visible)
				&& s.roleIds.isEmpty()) {
			c.add("base", "error.customField.rolesBlank");
		}
	}

	/** uri_with_safe_scheme?: without ":" it is relative; else the scheme must be http, https, ftp or mailto. */
	static boolean safeScheme(String uri) {
		if (!uri.contains(":")) {
			return true;
		}
		try {
			String scheme = new URI(uri).getScheme();
			return scheme == null || Set.of("http", "https", "ftp", "mailto").contains(scheme.toLowerCase(Locale.ROOT));
		} catch (URISyntaxException e) {
			return false;
		}
	}

	/** Regexp.new: Ruby's anchors are per line. Null when the pattern does not compile. */
	static Pattern rubyRegexp(String regexp) {
		try {
			return Pattern.compile(regexp, Pattern.MULTILINE);
		} catch (PatternSyntaxException e) {
			return null;
		}
	}

	/** CustomField#validate_field_value for a single default value; a message key or null. */
	private String validateValue(SqlOperations tx, Field old, State s, String format, String v) {
		if (UNBOUNDED.contains(format)) {
			if (s.regexp != null && !s.regexp.isBlank()) {
				Pattern p = rubyRegexp(s.regexp);
				if (p != null && !p.matcher(v).find()) {
					return "error.invalid";
				}
			}
			int length = v.codePointCount(0, v.length());
			if (s.minLength != null && length < s.minLength) {
				return "error.tooShort";
			}
			if (s.maxLength != null && s.maxLength > 0 && length > s.maxLength) {
				return "error.tooLong";
			}
		}
		switch (format) {
			case "int" -> {
				return rubyStrip(v).matches("[+-]?\\d+") ? null : "error.notANumber";
			}
			case "float" -> {
				return rubyFloat(v) ? null : "error.invalid";
			}
			case "progressbar" -> {
				if (!rubyStrip(v).matches("\\d*")) {
					return "error.notANumber";
				}
				long n = rubyToI(v);
				return n >= 0 && n <= 100 ? null : "error.invalid";
			}
			case "date" -> {
				if (!v.matches("\\d{4}-\\d{2}-\\d{2}")) {
					return "error.notADate";
				}
				try {
					LocalDate.parse(v);
					return null;
				} catch (DateTimeParseException e) {
					return "error.notADate";
				}
			}
			case "list" -> {
				return s.possibleValues != null && s.possibleValues.contains(v) ? null : "error.inclusion";
			}
			case "enumeration" -> {
				if (old == null) {
					return "error.inclusion";
				}
				return tx.queryOne(PreparedSql.of("select id from custom_field_enumerations where custom_field_id = ? and active = 1 and id = ?",
						old.id(), rubyToI(v)), r -> r.getLong(1)).filter(id -> String.valueOf(id).equals(v)).isPresent() ? null : "error.inclusion";
			}
			case "user" -> {
				return "error.inclusion"; // no project: no users
			}
			case "version" -> {
				List<String> statuses = new ArrayList<>();
				if (store(s, "version_status") instanceof List<?> l) {
					l.forEach(x -> {
						if (x != null && !String.valueOf(x).isBlank()) {
							statuses.add(String.valueOf(x));
						}
					});
				}
				// Version.visible (by an administrator: projects not archived with issue tracking) shared with the system
				List<String> ids = tx.queryList(PreparedSql.of("select v.id, v.status from versions v join projects p on p.id = v.project_id"
						+ " where v.sharing = 'system' and p.status <> 9 and exists (select 1 from enabled_modules em where em.project_id = p.id"
						+ " and em.name = 'issue_tracking')"), r -> statuses.isEmpty() || statuses.contains(r.getString(2)) ? String.valueOf(r.getLong(1))
								: null);
				return ids.contains(v) ? null : "error.inclusion";
			}
			case "attachment" -> {
				Object ext = store(s, "extensions_allowed");
				if (ext == null || String.valueOf(ext).isBlank()) {
					return null;
				}
				Optional<String> filename = tx.queryOne(PreparedSql.of("select filename from attachments where id = ?", rubyToI(v)),
						r -> r.getString(1));
				if (filename.isEmpty() || !String.valueOf(rubyToI(v)).equals(rubyStrip(v))) {
					return null;
				}
				String f = filename.get();
				int dot = f.lastIndexOf('.');
				String e = dot < 0 ? "" : f.substring(dot + 1).toLowerCase(Locale.ROOT);
				for (String x : String.valueOf(ext).split("[\\s,]+")) {
					String y = x.strip().toLowerCase(Locale.ROOT);
					if (y.startsWith(".")) {
						y = y.substring(1);
					}
					if (!y.isEmpty() && y.equals(e)) {
						return null;
					}
				}
				return "error.invalid";
			}
			default -> {
				return null; // string, text, link, bool
			}
		}
	}

	/** Kernel.Float(value, exception: false) for decimal and hexadecimal text. */
	static boolean rubyFloat(String v) {
		String t = rubyStrip(v);
		return t.matches("[+-]?(\\d+(_\\d+)*)(\\.\\d+(_\\d+)*)?([eE][+-]?\\d+)?") || t.matches("[+-]?\\.\\d+([eE][+-]?\\d+)?")
				|| t.matches("[+-]?0[xX][0-9a-fA-F]+(_[0-9a-fA-F]+)*");
	}

	/** String#to_i. */
	static long rubyToI(String s) {
		var m = Pattern.compile("^\\s*([+-]?\\d+)").matcher(s.replace("_", ""));
		if (!m.find()) {
			return 0;
		}
		try {
			return Long.parseLong(m.group(1));
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	// ---- delete ------------------------------------------------------------------------------

	/** {@code DELETE /custom_fields/{id}}: its values, list values, roles, trackers and projects go with it. */
	public void delete(long id) {
		Field f = find(id);
		db.inTransaction(tx -> {
			tx.update(PreparedSql.of("delete from custom_field_enumerations where custom_field_id = ?", id));
			tx.update(PreparedSql.of("delete from custom_values where custom_field_id = ?", id));
			tx.update(PreparedSql.of("delete from custom_fields_roles where custom_field_id = ?", id));
			if ("IssueCustomField".equals(f.type())) {
				tx.update(PreparedSql.of("delete from custom_fields_projects where custom_field_id = ?", id));
				tx.update(PreparedSql.of("delete from custom_fields_trackers where custom_field_id = ?", id));
			}
			tx.update(PreparedSql.of("delete from custom_fields where id = ?", id));
			POSITIONED.afterDestroy(tx, id, POSITIONED.scope(f.type()), f.position());
			return null;
		});
	}

	// ---- key/value list values -------------------------------------------------------------------

	public List<Enumeration> enumerations(long customFieldId) {
		find(customFieldId);
		return enumerations(db, customFieldId);
	}

	private static List<Enumeration> enumerations(SqlOperations db, long customFieldId) {
		return db.queryList(PreparedSql.of("select id, custom_field_id, name, active, position from custom_field_enumerations"
				+ " where custom_field_id = ? order by position", customFieldId),
				r -> new Enumeration(r.getLong(1), r.getLong(2), r.getString(3), r.getBoolean(4), r.getNullableInt(5) == null ? 0 : r.getInt(5)));
	}

	/**
	 * {@code POST /custom_fields/{id}/enumerations}: name (required, 60), active, position
	 * (an integer, 1 when not given; the new value goes last whatever it says).
	 */
	public long createEnumeration(long customFieldId, Map<String, ?> params) {
		find(customFieldId);
		Attrs p = new Attrs(params);
		return db.inTransaction(tx -> {
			String name = p.string("name");
			Boolean active = p.has("active") ? Attrs.asBool(p.raw("active")) : Boolean.TRUE;
			validateEnumeration(name, p.has("position") ? p.raw("position") : (Object) 1); // the column default is 1
			int max = tx.queryOne(PreparedSql.of("select coalesce(max(position), 0) from custom_field_enumerations where custom_field_id = ?",
					customFieldId), r -> r.getInt(1)).orElse(0);
			return tx.insertAndGetKey(PreparedSql.of("insert into custom_field_enumerations (custom_field_id, name, active, position)"
					+ " values (?, ?, ?, ?)", customFieldId, name, active != null && active, max + 1));
		});
	}

	private static void validateEnumeration(String name, Object position) {
		Checks c = new Checks();
		c.presence("name", name).maxLength("name", name, 60).presence("position", position);
		if (position != null && !String.valueOf(position).isBlank() && !rubyStrip(String.valueOf(position)).matches("[+-]?\\d+")) {
			c.add("position", "error.notAnInteger");
		}
		c.throwIfAny();
	}

	/**
	 * {@code PUT /custom_fields/{id}/enumerations} (update_each): id → name, active, position;
	 * all or nothing. False when one is invalid.
	 */
	public boolean updateEnumerations(long customFieldId, Map<String, Map<String, ?>> byId) {
		find(customFieldId);
		try {
			db.inTransaction(tx -> {
				for (var e : byId.entrySet()) {
					Integer eid = Attrs.asInteger(e.getKey());
					if (eid == null) {
						continue;
					}
					Optional<Enumeration> cur = enumerations(tx, customFieldId).stream().filter(x -> x.id() == eid).findFirst();
					if (cur.isEmpty()) {
						continue;
					}
					Attrs p = new Attrs(e.getValue());
					String name = p.has("name") ? p.string("name") : cur.get().name();
					Boolean active = p.has("active") ? Attrs.asBool(p.raw("active")) : cur.get().active();
					Object position = p.has("position") ? p.raw("position") : cur.get().position();
					validateEnumeration(name, position);
					tx.update(PreparedSql.of("update custom_field_enumerations set name = ?, active = ?, position = ? where id = ?", name,
							active != null && active, Attrs.asInteger(position), eid));
				}
				return null;
			});
			return true;
		} catch (ValidationException e) {
			return false;
		}
	}

	/**
	 * {@code DELETE /custom_fields/{id}/enumerations/{value}}: a value in use needs another to take
	 * its custom values (else "error.enumeration.inUse").
	 */
	public void deleteEnumeration(long customFieldId, long enumerationId, Long reassignTo) {
		find(customFieldId);
		Enumeration e = enumerations(db, customFieldId).stream().filter(x -> x.id() == enumerationId).findFirst()
				.orElseThrow(() -> new NotFoundException("custom field enumeration " + enumerationId));
		Enumeration to = reassignTo == null ? null
				: enumerations(db, customFieldId).stream().filter(x -> x.id() == reassignTo.longValue()).findFirst().orElse(null);
		db.inTransaction(tx -> {
			long used = tx.queryOne(PreparedSql.of("select count(*) from custom_values where custom_field_id = ? and value = ?", customFieldId,
					String.valueOf(enumerationId)), r -> r.getLong(1)).orElse(0L);
			if (to == null && used > 0) {
				throw ValidationException.of("base", "error.enumeration.inUse");
			}
			if (to != null) {
				tx.update(PreparedSql.of("update custom_values set value = ? where custom_field_id = ? and value = ?", String.valueOf(to.id()),
						customFieldId, String.valueOf(enumerationId)));
			}
			tx.update(PreparedSql.of("delete from custom_field_enumerations where id = ?", enumerationId));
			return null;
		});
	}
}
