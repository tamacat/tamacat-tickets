/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.permission;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A row of {@code roles} (COMPATIBILITY.md 4.1, 4.2).
 *
 * @param builtin               0 a member role, 1 Non member, 2 Anonymous
 * @param permissions           {@code roles.permissions}
 * @param issuesVisibility      {@code all}, {@code default} (not private ones of others) or {@code own}
 * @param permissionsAllTrackers {@code roles.settings[permissions_all_trackers]}: "0" limits a permission to trackers
 * @param permissionsTrackerIds {@code roles.settings[permissions_tracker_ids]}: the trackers when limited
 */
public record Role(long id, String name, int builtin, Set<String> permissions, String issuesVisibility,
		String usersVisibility, String timeEntriesVisibility, Map<String, String> permissionsAllTrackers,
		Map<String, List<Long>> permissionsTrackerIds) {

	public static final int BUILTIN_NON_MEMBER = 1;
	public static final int BUILTIN_ANONYMOUS = 2;

	/** A role given to members (not built in). */
	public boolean member() {
		return builtin == 0;
	}

	public boolean anonymous() {
		return builtin == BUILTIN_ANONYMOUS;
	}

	public boolean hasPermission(String permission) {
		return permissions.contains(permission);
	}

	/** Redmine's {@code Role#allowed_to?}: its permissions plus the public ones. */
	public boolean allowedTo(String permission) {
		return hasPermission(permission) || PermissionCatalog.get().isPublic(permission);
	}

	/** Redmine's {@code permissions_all_trackers?}: unless the setting says "0". */
	public boolean permissionsAllTrackers(String permission) {
		return hasPermission(permission) && !"0".equals(permissionsAllTrackers.getOrDefault(permission, ""));
	}

	/** The trackers a tracker-limited permission applies to. */
	public List<Long> permissionsTrackerIds(String permission) {
		return permissionsTrackerIds.getOrDefault(permission, List.of());
	}
}
