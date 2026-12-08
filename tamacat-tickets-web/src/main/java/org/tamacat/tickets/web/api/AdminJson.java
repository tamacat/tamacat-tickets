/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.TemporalAccessor;
import java.util.Collection;
import java.util.Map;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonValue;

import org.tamacat.tickets.yaml.RubySymbol;

/**
 * JSON of the administration API: records become objects by their component names (camelCase),
 * maps objects (symbol keys by name), collections arrays, numbers, booleans and strings stay,
 * times are ISO-8601, anything else its string.
 */
final class AdminJson {

	private AdminJson() {
	}

	static JsonValue of(Object v) {
		if (v == null) {
			return JsonValue.NULL;
		}
		if (v instanceof JsonValue j) {
			return j;
		}
		if (v instanceof String s) {
			return Json.createValue(s);
		}
		if (v instanceof Boolean b) {
			return b ? JsonValue.TRUE : JsonValue.FALSE;
		}
		if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte) {
			return Json.createValue(((Number) v).longValue());
		}
		if (v instanceof BigDecimal d) {
			return Json.createValue(d);
		}
		if (v instanceof Number n) {
			return Json.createValue(n.doubleValue());
		}
		if (v instanceof RubySymbol s) {
			return Json.createValue(s.name());
		}
		if (v instanceof Instant || v instanceof TemporalAccessor) {
			return Json.createValue(v.toString());
		}
		if (v instanceof Map<?, ?> m) {
			JsonObjectBuilder b = Json.createObjectBuilder();
			m.forEach((k, x) -> b.add(k instanceof RubySymbol s ? s.name() : String.valueOf(k), of(x)));
			return b.build();
		}
		if (v instanceof Collection<?> c) {
			JsonArrayBuilder a = Json.createArrayBuilder();
			c.forEach(x -> a.add(of(x)));
			return a.build();
		}
		if (v instanceof Record r) {
			return record(r).build();
		}
		return Json.createValue(v.toString());
	}

	static JsonObjectBuilder record(Record r) {
		JsonObjectBuilder b = Json.createObjectBuilder();
		for (RecordComponent c : r.getClass().getRecordComponents()) {
			try {
				b.add(c.getName(), of(c.getAccessor().invoke(r)));
			} catch (IllegalAccessException | InvocationTargetException e) {
				throw new IllegalStateException(c.getName(), e);
			}
		}
		return b;
	}
}
