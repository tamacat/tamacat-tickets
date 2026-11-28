/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.edit;

import java.util.List;

import org.tamacat.tickets.setting.SettingsRepository;

/** The settings an issue save reads, with Redmine 7.0.3's defaults ({@code config/settings.yml}). */
record IssueSettings(boolean datesDerived, boolean priorityDerived, boolean doneRatioDerived, boolean doneRatioFromStatus,
		boolean closeDuplicates, boolean groupAssignment, boolean startDateToday, Integer dueDateOffset, String crossProjectSubtasks,
		boolean crossProjectRelations, List<Integer> nonWorkingDays, List<String> defaultAutoWatchOn) {

	static IssueSettings of(SettingsRepository s) {
		String offset = s.raw("default_issue_due_date_offset").map(String::strip).orElse("");
		List<Integer> nonWorking = s.getStringList("non_working_week_days", List.of("6", "7")).stream().map(String::strip)
				.filter(x -> x.matches("\\d+")).map(Integer::valueOf).toList();
		return new IssueSettings(
				"derived".equals(s.raw("parent_issue_dates").orElse("derived")),
				"derived".equals(s.raw("parent_issue_priority").orElse("derived")),
				"derived".equals(s.raw("parent_issue_done_ratio").orElse("derived")),
				"issue_status".equals(s.raw("issue_done_ratio").orElse("issue_field")),
				flag(s, "close_duplicate_issues", true),
				flag(s, "issue_group_assignment", false),
				flag(s, "default_issue_start_date_to_creation_date", false),
				offset.matches("-?\\d+") ? Integer.valueOf(offset) : null,
				s.raw("cross_project_subtasks").orElse("tree"),
				flag(s, "cross_project_issue_relations", false),
				nonWorking.size() < 7 ? nonWorking : List.of(),
				s.getStringList("default_users_auto_watch_on", List.of("issue_created", "issue_contributed_to")));
	}

	/** Redmine's boolean settings: "1" (or "true") is on. */
	private static boolean flag(SettingsRepository s, String name, boolean def) {
		return s.raw(name).map(v -> v.strip().equals("1") || v.strip().equalsIgnoreCase("true")).orElse(def);
	}
}
