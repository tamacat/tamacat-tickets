/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Rails time zone names ("Tokyo", "Eastern Time (US &amp; Canada)") as Redmine stores them in
 * {@code user_preferences.time_zone}, and their IANA zones (ActiveSupport::TimeZone::MAPPING,
 * {@code rails-time-zones.txt}).
 */
public final class RailsTimeZones {

	private static final Map<String, ZoneId> ZONES = load();

	private RailsTimeZones() {
	}

	private static Map<String, ZoneId> load() {
		try (InputStream in = RailsTimeZones.class.getResourceAsStream("rails-time-zones.txt")) {
			Map<String, ZoneId> map = new LinkedHashMap<>();
			for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
				if (line.isBlank() || line.startsWith("#")) {
					continue;
				}
				String[] f = line.split("\t");
				map.put(f[0], ZoneId.of(f[1].strip()));
			}
			return Map.copyOf(map);
		} catch (IOException | RuntimeException e) {
			throw new IllegalStateException("Cannot read rails-time-zones.txt", e);
		}
	}

	/** The Rails names, as ActiveSupport::TimeZone.all lists them: by standard UTC offset, then name. */
	public static java.util.List<String> names() {
		java.time.Instant now = java.time.Instant.now();
		return ZONES.entrySet().stream()
				.sorted(java.util.Comparator.<Map.Entry<String, ZoneId>>comparingInt(e -> e.getValue().getRules().getStandardOffset(now).getTotalSeconds())
						.thenComparing(Map.Entry::getKey))
				.map(Map.Entry::getKey).toList();
	}

	/** The zone of a Rails name; empty for a blank or unknown name. */
	public static Optional<ZoneId> zone(String railsName) {
		return railsName == null || railsName.isBlank() ? Optional.empty() : Optional.ofNullable(ZONES.get(railsName));
	}
}
