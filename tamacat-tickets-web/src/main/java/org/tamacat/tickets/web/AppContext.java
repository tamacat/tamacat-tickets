/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web;

import java.time.Clock;
import java.util.Objects;

import jakarta.servlet.ServletContext;

import org.tamacat.sql.Database;
import org.tamacat.tickets.config.AppConfig;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.UserRepository;

/** Application-wide objects, stored in the ServletContext by {@link AppLifecycleListener}. */
public final class AppContext implements AutoCloseable {

	private final AppConfig config;
	private final RedmineDatabase redmine;
	private final UserRepository users;
	private final Clock clock;
	private final String version;

	public AppContext(AppConfig config, RedmineDatabase redmine, Clock clock, String version) {
		this.config = Objects.requireNonNull(config, "config");
		this.redmine = Objects.requireNonNull(redmine, "redmine");
		this.users = new UserRepository(redmine.database());
		this.clock = Objects.requireNonNull(clock, "clock");
		this.version = Objects.requireNonNull(version, "version");
	}

	public static AppContext of(ServletContext sc) {
		Object ctx = sc.getAttribute(AppLifecycleListener.APP_CONTEXT);
		if (ctx instanceof AppContext app) {
			return app;
		}
		throw new IllegalStateException("Application is not initialized");
	}

	public AppConfig config() {
		return config;
	}

	/** The Redmine database with its schema status (read-only mode). */
	public RedmineDatabase redmine() {
		return redmine;
	}

	public Database db() {
		return redmine.database();
	}

	public UserRepository users() {
		return users;
	}

	public Clock clock() {
		return clock;
	}

	/** Application version, used to bust browser caches of static files. */
	public String version() {
		return version;
	}

	@Override
	public void close() {
		redmine.close();
	}
}
