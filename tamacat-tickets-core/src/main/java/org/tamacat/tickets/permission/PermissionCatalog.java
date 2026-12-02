/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.permission;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Redmine 7.0.3's permissions (COMPATIBILITY.md C-03), from
 * {@code redmine-7.0.3-permissions.txt}: the project module a permission belongs to, whether it
 * is public (every role has it), whether it is a read permission (allowed on closed projects)
 * and whether it needs a member or a signed-in user (only which roles may be given it).
 */
public final class PermissionCatalog {

	/** {@code require} of a permission. */
	public enum Require { NONE, MEMBER, LOGGEDIN }

	/** One permission; {@code module} is null when it belongs to no project module. */
	public record Permission(String name, String module, boolean isPublic, boolean read, Require require) {
	}

	private static final PermissionCatalog INSTANCE = load();

	private final Map<String, Permission> permissions;

	private PermissionCatalog(Map<String, Permission> permissions) {
		this.permissions = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(permissions)); // in Redmine's order
	}

	public static PermissionCatalog get() {
		return INSTANCE;
	}

	private static PermissionCatalog load() {
		String name = "redmine-7.0.3-permissions.txt";
		try (InputStream in = PermissionCatalog.class.getResourceAsStream(name)) {
			if (in == null) {
				throw new IllegalStateException("Missing resource " + name);
			}
			Map<String, Permission> map = new LinkedHashMap<>();
			for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
				String l = line.strip();
				if (l.isEmpty() || l.startsWith("#")) {
					continue;
				}
				String[] f = l.split("\\s+");
				Require require = switch (f[4]) {
					case "member" -> Require.MEMBER;
					case "loggedin" -> Require.LOGGEDIN;
					default -> Require.NONE;
				};
				map.put(f[0], new Permission(f[0], f[1].equals("-") ? null : f[1], Boolean.parseBoolean(f[2]),
						Boolean.parseBoolean(f[3]), require));
			}
			return new PermissionCatalog(map);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	public Optional<Permission> find(String name) {
		return Optional.ofNullable(permissions.get(name));
	}

	public Collection<Permission> all() {
		return permissions.values();
	}

	public boolean isPublic(String name) {
		Permission p = permissions.get(name);
		return p != null && p.isPublic();
	}

	/** Redmine's {@code read_action?}: unknown permissions are not read permissions. */
	public boolean isRead(String name) {
		Permission p = permissions.get(name);
		return p != null && p.read();
	}

	/** Redmine's {@code available_project_modules}: the modules of the permissions, in their order. */
	public List<String> modules() {
		return permissions.values().stream().map(Permission::module).filter(java.util.Objects::nonNull).distinct().toList();
	}

	/** The permissions of a project with these modules: those of no module and of enabled modules. */
	public Set<String> projectPermissions(Set<String> enabledModules) {
		return permissions.values().stream().filter(p -> p.module() == null || enabledModules.contains(p.module()))
				.map(Permission::name).collect(Collectors.toUnmodifiableSet());
	}
}
