/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.master;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The master data records (read from Redmine's tables; T-102). */
public final class Masters {

	private Masters() {
	}

	/**
	 * {@code trackers}. {@code fieldsBits} disables standard fields: bit i is {@link #CORE_FIELDS}[i].
	 */
	public record Tracker(long id, String name, String description, int position, boolean isInRoadmap, int fieldsBits,
			Long defaultStatusId, boolean privateByDefault) {

		/** Fields every tracker has. */
		public static final List<String> CORE_FIELDS_UNDISABLABLE = List.of("project_id", "tracker_id", "subject", "is_private");
		/** Fields a tracker can disable, in bit order (Redmine's Tracker::CORE_FIELDS). */
		public static final List<String> CORE_FIELDS = List.of("assigned_to_id", "category_id", "fixed_version_id",
				"parent_issue_id", "start_date", "due_date", "estimated_hours", "done_ratio", "description", "priority_id");

		public List<String> disabledCoreFields() {
			List<String> disabled = new ArrayList<>();
			for (int i = 0; i < CORE_FIELDS.size(); i++) {
				if ((fieldsBits & (1 << i)) != 0) {
					disabled.add(CORE_FIELDS.get(i));
				}
			}
			return disabled;
		}

		public List<String> coreFields() {
			List<String> fields = new ArrayList<>(CORE_FIELDS);
			fields.removeAll(disabledCoreFields());
			return fields;
		}
	}

	/** {@code issue_statuses}. */
	public record IssueStatus(long id, String name, String description, boolean isClosed, int position, Integer defaultDoneRatio) {
	}

	/**
	 * {@code enumerations}: {@code IssuePriority}, {@code TimeEntryActivity}, {@code DocumentCategory}.
	 * {@code projectId} / {@code parentId} are set for a project's own copy of a shared value.
	 */
	public record Enumeration(long id, String name, int position, boolean isDefault, String type, boolean active, Long projectId,
			Long parentId, String positionName) {
	}

	/** {@code issue_categories}. */
	public record IssueCategory(long id, long projectId, String name, Long assignedToId) {
	}

	/** {@code versions}. {@code status}: open / locked / closed; {@code sharing}: none / descendants / hierarchy / tree / system. */
	public record Version(long id, long projectId, String name, String description, LocalDate effectiveDate, Instant createdOn,
			Instant updatedOn, String wikiPageTitle, String status, String sharing) {

		public static final List<String> STATUSES = List.of("open", "locked", "closed");
		public static final List<String> SHARINGS = List.of("none", "descendants", "hierarchy", "tree", "system");
	}

	/**
	 * {@code custom_fields} (all types). {@code possibleValues} and {@code formatStore} are the
	 * YAML columns read with RubyYaml (empty when not readable).
	 */
	public record CustomField(long id, String type, String name, String fieldFormat, List<String> possibleValues, String regexp,
			Integer minLength, Integer maxLength, boolean isRequired, boolean isForAll, boolean isFilter, int position,
			boolean searchable, String defaultValue, boolean editable, boolean visible, boolean multiple,
			Map<String, Object> formatStore, String description) {
	}
}
