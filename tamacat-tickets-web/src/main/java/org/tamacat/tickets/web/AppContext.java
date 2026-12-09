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
import org.tamacat.tickets.permission.AccessControl;
import org.tamacat.tickets.setting.SettingsRepository;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.user.LockoutStore;
import org.tamacat.tickets.user.LoginPolicy;
import org.tamacat.tickets.user.LoginService;
import org.tamacat.tickets.user.PasswordService;
import org.tamacat.tickets.user.UserRepository;

/** Application-wide objects, stored in the ServletContext by {@link AppLifecycleListener}. */
public final class AppContext implements AutoCloseable {

	private final AppConfig config;
	private final RedmineDatabase redmine;
	private final UserRepository users;
	private final SettingsRepository settings;
	private final LoginService login;
	private final org.tamacat.tickets.user.TwofaService twofa;
	private final PasswordService passwords;
	private final Clock clock;
	private final String version;
	private final org.tamacat.tickets.attachment.AttachmentService attachments;
	/** Background jobs (Redmine's ActiveJob queue): one at a time, as the async adapter's single worker. */
	private final java.util.concurrent.ExecutorService jobs = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "ttkt-jobs");
		t.setDaemon(true);
		return t;
	});

	public AppContext(AppConfig config, RedmineDatabase redmine, Clock clock, String version) {
		this.config = Objects.requireNonNull(config, "config");
		this.redmine = Objects.requireNonNull(redmine, "redmine");
		this.users = new UserRepository(redmine.database());
		this.settings = new SettingsRepository(redmine.database());
		this.clock = Objects.requireNonNull(clock, "clock");
		// lockout in the extension tables when they can be written, otherwise in memory
		LockoutStore lockout = redmine.extensions() == RedmineDatabase.Extensions.READY
				? new LockoutStore.Db(redmine.database()) : new LockoutStore.Memory();
		// Redmine's database_cipher_key, for the two-factor keys it ciphered
		this.twofa = new org.tamacat.tickets.user.TwofaService(redmine.database(), settings, clock,
				config.secret("database.cipher-key").orElse(null));
		this.login = new LoginService(users, lockout, LoginPolicy.fromConfig(config), clock, redmine.writable(), twofa);
		this.passwords = new PasswordService(redmine, users, settings, clock);
		this.version = Objects.requireNonNull(version, "version");
		// thumbnails are cached in thumbnail.path (TTKT_THUMBNAIL_PATH), as Redmine's tmp/thumbnails
		this.attachments = new org.tamacat.tickets.attachment.AttachmentService(redmine.database(), settings,
				org.tamacat.tickets.storage.AttachmentStorageProvider.load(config), clock, java.nio.file.Path.of(config.get("thumbnail.path",
						org.tamacat.tickets.attachment.AttachmentService.defaultThumbnailDir().toString())));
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

	/** Permissions of one user (or of an anonymous visitor when null), for one request. */
	public AccessControl access(org.tamacat.tickets.user.UserAccount user) {
		return user == null ? AccessControl.anonymous(redmine.database()) : AccessControl.forUser(redmine.database(), user);
	}

	public UserRepository users() {
		return users;
	}

	public SettingsRepository settings() {
		return settings;
	}

	public LoginService login() {
		return login;
	}

	/** Two-factor authentication (T-112). */
	public org.tamacat.tickets.user.TwofaService twofa() {
		return twofa;
	}

	public PasswordService passwords() {
		return passwords;
	}

	/** Attachments in the configured storage (T-108). */
	public org.tamacat.tickets.attachment.AttachmentService attachments() {
		return attachments;
	}

	/** Creates and updates issues, with attachments. */
	public org.tamacat.tickets.issue.edit.IssueEditService issueEdit() {
		return new org.tamacat.tickets.issue.edit.IssueEditService(redmine.database(), settings, clock, attachments);
	}

	/** Project creation and life (T-302). */
	public org.tamacat.tickets.project.ProjectLifecycleService projectLifecycle() {
		return new org.tamacat.tickets.project.ProjectLifecycleService(redmine.database(), settings, clock, attachments);
	}

	/** Runs a job in the background; failures are logged. */
	public void background(String name, Runnable job) {
		jobs.execute(() -> {
			try {
				job.run();
			} catch (RuntimeException e) {
				org.slf4j.LoggerFactory.getLogger(AppContext.class).error("Background job {} failed", name, e);
			}
		});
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
		jobs.shutdown();
		try {
			if (!jobs.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS)) {
				jobs.shutdownNow();
			}
		} catch (InterruptedException e) {
			jobs.shutdownNow();
			Thread.currentThread().interrupt();
		}
		redmine.close();
	}
}
