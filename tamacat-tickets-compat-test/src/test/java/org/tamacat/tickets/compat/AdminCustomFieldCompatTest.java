/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.tamacat.tickets.admin.CustomFieldAdmin;
import org.tamacat.tickets.common.NotFoundException;
import org.tamacat.tickets.common.ValidationException;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;

/**
 * T-301 administration against Redmine 7.0.3 (golden master), stage 2: custom fields of the
 * customized types and formats (validation of the field and its default value, the format's
 * options, roles, trackers, projects, copying, multiplicity and visibility changes, deleting)
 * and the values of key/value lists.
 */
class AdminCustomFieldCompatTest {

	static final String HELPERS = """
			User.current = User.find(1)
			def tt_res(o)
			  o.save ? "saved #{o.id}" : "errors " + o.errors.attribute_names.map(&:to_s).sort.join(",")
			end
			def tt_cf(id, type, attrs, copy = nil)
			  if id
			    cf = CustomField.find(id)
			  else
			    cf = CustomField.new_subclass_instance(type)
			    return "notfound" unless cf
			    if copy && (src = CustomField.find_by(id: copy))
			      cf.copy_from(src)
			    end
			  end
			  cf.safe_attributes = attrs
			  tt_res(cf)
			rescue ActiveRecord::RecordNotFound
			  "notfound"
			end
			def tt_cf_delete(id)
			  CustomField.find(id).destroy
			  "deleted"
			end
			def tt_cfe(cf, attrs)
			  e = CustomField.find(cf).enumerations.build
			  e.attributes = attrs.slice("name", "active", "position")
			  tt_res(e)
			end
			def tt_cfe_update(cf, h)
			  h = h.transform_values {|a| a.slice("name", "active", "position") }
			  CustomFieldEnumeration.update_each(CustomField.find(cf), h) ? "ok" : "failed"
			end
			def tt_cfe_delete(cf, id, to)
			  cf = CustomField.find(cf)
			  v = cf.enumerations.find(id)
			  r = cf.enumerations.find_by_id(to)
			  return "refused" if r.nil? && v.in_use?
			  v.destroy(r)
			  "deleted"
			end
			""";

	private Compat compat;
	private Compat.Pair pair;
	private final List<String> differences = new ArrayList<>();

	private interface Op {
		String run(CustomFieldAdmin admin) throws Exception;
	}

	private String step(String name, String rubyCall, Op ours) {
		Compat.Run byRedmine = compat.redmineWithOutput(pair, HELPERS + "puts \"OUT:\" + " + rubyCall + "\n");
		String redmineOut = byRedmine.out().isEmpty() ? "(nothing)" : byRedmine.out().get(byRedmine.out().size() - 1);
		String[] result = new String[1];
		List<String> byTickets = compat.tickets(pair, (RedmineDatabase db) -> {
			try {
				result[0] = ours.run(new CustomFieldAdmin(db.database(), new SettingsRepository(db.database())));
			} catch (ValidationException e) {
				result[0] = "errors " + String.join(",", new TreeSet<>(e.fieldErrors().keySet()));
			} catch (NotFoundException e) {
				result[0] = "notfound";
			} catch (RuntimeException e) {
				throw e;
			} catch (Exception e) {
				throw new IllegalStateException(e);
			}
		});
		if (!redmineOut.equals(result[0])) {
			differences.add(name + " result\n    redmine: " + redmineOut + "\n    tickets: " + result[0]);
		}
		if (!byRedmine.diff().equals(byTickets)) {
			differences.add(name + " changes\n    redmine: " + String.join("\n             ", byRedmine.diff())
					+ "\n    tickets: " + String.join("\n             ", byTickets));
		}
		return redmineOut;
	}

	private static String r(Object v) {
		return v == null ? "nil" : IssueEditCompatTest.ruby(v);
	}

	private static Map<String, Object> m(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	private static long id(String saved) {
		return Long.parseLong(saved.substring("saved ".length()));
	}

	private String create(String name, String type, Map<String, Object> attrs) {
		return create(name, type, attrs, null);
	}

	private String create(String name, String type, Map<String, Object> attrs, Long copy) {
		return step(name, "tt_cf(nil, " + r(type) + ", " + r(attrs) + ", " + (copy == null ? "nil" : copy) + ")",
				a -> "saved " + a.create(type, attrs, copy));
	}

	private String update(String name, long id, Map<String, Object> attrs) {
		return step(name, "tt_cf(" + id + ", nil, " + r(attrs) + ")", a -> {
			a.update(id, attrs);
			return "saved " + id;
		});
	}

	@Test
	void sameCustomFieldsAsRedmine() {
		compat = Compat.require();
		pair = compat.pair("admin2");
		for (String db : List.of(pair.redmineDb(), pair.ticketsDb())) {
			assertTrue(compat.runner.run(db, PermissionCompatTest.SCENARIO).get(0).startsWith("ok"));
		}
		String issue = "IssueCustomField";
		create("unknown type", "BogusCustomField", m("name", "x", "field_format", "string"));
		create("blank", issue, m("name", "", "field_format", ""));
		create("bad format", issue, m("name", "f1", "field_format", "bogus"));
		create("roles blank", issue, m("name", "f2", "field_format", "int", "default_value", "7", "regexp", "(", "visible", "0"));
		create("int default", issue, m("name", "f3", "field_format", "int", "default_value", "1.5", "regexp", "^\\d+$", "min_length", "2"));
		create("date default", issue, m("name", "f4", "field_format", "date", "default_value", "2026-02-30"));
		create("date offset", issue, m("name", "f5", "field_format", "date", "default_value", "x", "default_value_mode", "date_offset"));
		create("list default", issue, m("name", "f6", "field_format", "list", "default_value", "z", "possible_values", List.of("a", "b")));
		create("list empty", issue, m("name", "f7", "field_format", "list", "possible_values", ""));
		create("enumeration default", issue, m("name", "f8", "field_format", "enumeration", "default_value", "5"));
		create("user default", issue, m("name", "f9", "field_format", "user", "default_value", "1"));
		create("version default", issue, m("name", "f10", "field_format", "version", "default_value", "1", "version_status", List.of("",
				"open")));
		create("unsafe url", issue, m("name", "f11", "field_format", "link", "url_pattern", "javascript:alert(%value%)"));
		create("too long default", issue, m("name", "f12", "field_format", "string", "default_value", "abc", "max_length", "2"));
		create("name too long", issue, m("name", "x".repeat(31), "field_format", "string", "regexp", "r".repeat(256)));

		long str = id(create("string", issue, m("name", "Str", "field_format", "string", "visible", "1", "is_required", "1",
				"is_filter", "1", "searchable", "1", "text_formatting", "full", "full_width_layout", "1", "description", "a string",
				"tracker_ids", List.of("", "1", "2"), "project_ids", List.of("1"), "role_ids", List.of(""), "is_for_all", "0", "position", "1")));
		create("taken", issue, m("name", "Str", "field_format", "string"));
		create("same name other type", "UserCustomField", m("name", "Str", "field_format", "string"));
		long list = id(create("list", issue, m("name", "Lst", "field_format", "list", "possible_values", "a\nb\r\n\nc ", "multiple", "1",
				"edit_tag_style", "check_box", "default_value", "b", "visible", "0", "role_ids", List.of("3", ""), "tracker_ids", List.of("1"),
				"is_filter", "1", "searchable", "1")));
		create("bool", issue, m("name", "Bool", "field_format", "bool", "default_value", "x", "edit_tag_style", "radio", "multiple", "1"));
		create("progressbar", "UserCustomField", m("name", "Prog", "field_format", "progressbar", "ratio_interval", "", "default_value", "20"));
		create("date offset ok", "ProjectCustomField", m("name", "Due", "field_format", "date", "default_value_mode", "date_offset",
				"default_value", " 3 "));
		create("date fixed", "ProjectCustomField", m("name", "Day", "field_format", "date", "default_value", "2026-12-24"));
		create("user roles", "VersionCustomField", m("name", "Who", "field_format", "user", "user_role", List.of("", "3", "4"),
				"multiple", "1"));
		create("float", "TimeEntryCustomField", m("name", "Num", "field_format", "float", "default_value", "1e3", "thousands_delimiter", "1",
				"visible", "1"));
		create("attachment", "DocumentCustomField", m("name", "File", "field_format", "attachment", "extensions_allowed", "txt, pdf"));
		long en = id(create("enumeration", issue, m("name", "Enum", "field_format", "enumeration", "multiple", "1")));

		step("enum value blank", "tt_cfe(" + en + ", " + r(m("name", "", "position", "1")) + ")", a -> "saved "
				+ a.createEnumeration(en, m("name", "", "position", "1")));
		step("enum value no position", "tt_cfe(" + en + ", " + r(m("name", "Alpha")) + ")", a -> "saved "
				+ a.createEnumeration(en, m("name", "Alpha")));
		long alpha = id(step("enum value", "tt_cfe(" + en + ", " + r(m("name", "Alpha", "position", "9")) + ")", a -> "saved "
				+ a.createEnumeration(en, m("name", "Alpha", "position", "9"))));
		long beta = id(step("enum value 2", "tt_cfe(" + en + ", " + r(m("name", "Beta", "active", "0", "position", "1")) + ")", a -> "saved "
				+ a.createEnumeration(en, m("name", "Beta", "active", "0", "position", "1"))));
		update("enumeration default active", en, m("default_value", "" + alpha));
		update("enumeration default inactive", en, m("default_value", "" + beta));
		Map<String, Object> each = m("" + alpha, m("name", "Alpha!", "position", "2"), "" + beta, m("position", "1", "active", "1"));
		step("enum values update", "tt_cfe_update(" + en + ", " + r(each) + ")", a -> a.updateEnumerations(en, cast(each)) ? "ok" : "failed");
		Map<String, Object> bad = m("" + alpha, m("name", "A"), "" + beta, m("name", ""));
		step("enum values update invalid", "tt_cfe_update(" + en + ", " + r(bad) + ")", a -> a.updateEnumerations(en, cast(bad)) ? "ok"
				: "failed");
		compat.sqlOnBoth(pair, "insert into custom_values (customized_type, customized_id, custom_field_id, value) values ('Issue', 1, " + en
				+ ", '" + alpha + "'), ('Issue', 2, " + en + ", '" + alpha + "'), ('Issue', 1, " + en + ", '" + beta + "')");
		step("enum value delete in use", "tt_cfe_delete(" + en + ", " + alpha + ", nil)", a -> {
			try {
				a.deleteEnumeration(en, alpha, null);
				return "deleted";
			} catch (ValidationException e) {
				return "refused";
			}
		});
		step("enum value delete reassign", "tt_cfe_delete(" + en + ", " + alpha + ", " + beta + ")", a -> {
			a.deleteEnumeration(en, alpha, beta);
			return "deleted";
		});
		update("enumeration single (duplicates go)", en, m("multiple", "0"));
		create("copy enumeration", issue, m("name", "Enum2"), en);
		create("copy list", issue, m("name", "Lst2", "possible_values", List.of("x")), list);

		update("format cannot change", str, m("field_format", "int", "name", "Str2", "regexp", "^a"));
		update("ids written though invalid", str, m("name", "", "tracker_ids", List.of("3"), "role_ids", List.of("4")));
		update("unknown tracker", str, m("tracker_ids", List.of("999")));
		update("list visible clears roles", list, m("visible", "1", "possible_values", List.of("a", " b ", "")));
		update("list values text", list, m("possible_values", "", "default_value", ""));
		update("store keeps others", list, m("edit_tag_style", "", "url_pattern", "http://x/%value%"));
		update("min max", str, m("min_length", "abc", "max_length", "", "default_value", "a", "regexp", "^b"));
		step("delete", "tt_cf_delete(" + list + ")", a -> {
			a.delete(list);
			return "deleted";
		});
		step("delete with values", "tt_cf_delete(" + en + ")", a -> {
			a.delete(en);
			return "deleted";
		});
		assertEquals(List.of(), differences, differences.size() + " differences\n" + String.join("\n", differences));
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Map<String, ?>> cast(Map<String, Object> m) {
		return (Map<String, Map<String, ?>>) (Map<?, ?>) m;
	}
}
