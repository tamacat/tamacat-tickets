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
	/** Notification mails (T-303): the queue, how they are sent, and the sender in the background. */
	private final org.tamacat.tickets.mail.MailSender mailSender;
	private final org.tamacat.tickets.mail.Notifier notifier;
	private final org.tamacat.tickets.mail.MailWorker mailWorker;
	/** The audit log (T-307): in the extension table, or in memory when it cannot be written. */
	private final org.tamacat.tickets.audit.AuditLog audit;
	private final java.time.Instant startedAt;
	/** LDAP sources (T-404). */
	private final org.tamacat.tickets.authsource.AuthSourceRepository authSources;
	private final org.tamacat.tickets.authsource.LdapAuthentication ldap;
	/** Passkeys (T-403): off without webauthn.rp-id or the extension tables. */
	private final org.tamacat.tickets.user.PasskeyService passkeys;
	/** The client address behind trusted proxies (security.trusted-proxies). */
	private final ClientAddress clientAddress;
	/** Stateless sessions (T-407): signed cookies any node can verify. */
	private final org.tamacat.tickets.web.session.SessionTokens sessions;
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
		this.startedAt = clock.instant();
		this.audit = redmine.extensions() == RedmineDatabase.Extensions.READY
				? new org.tamacat.tickets.audit.AuditLog.Db(redmine.database(), clock,
						java.time.Duration.ofDays(config.getInt("audit.retention-days", (int) org.tamacat.tickets.audit.AuditLog.DEFAULT_RETENTION.toDays())))
				: new org.tamacat.tickets.audit.AuditLog.Memory(clock, 1000);
		// lockout in the extension tables when they can be written, otherwise in memory
		LockoutStore lockout = redmine.extensions() == RedmineDatabase.Extensions.READY
				? new LockoutStore.Db(redmine.database()) : new LockoutStore.Memory();
		// Redmine's database_cipher_key, for the two-factor keys it ciphered
		this.twofa = new org.tamacat.tickets.user.TwofaService(redmine.database(), settings, clock,
				config.secret("database.cipher-key").orElse(null));
		// the per-user session keys in the extension table; without it, derived from the password hash
		org.tamacat.tickets.user.SessionKeys sessionKeys = redmine.extensions() == RedmineDatabase.Extensions.READY
				? new org.tamacat.tickets.user.SessionKeys.Db(redmine.database(), clock) : new org.tamacat.tickets.user.SessionKeys.Derived(users);
		this.clientAddress = ClientAddress.of(config.get("security.trusted-proxies", ""));
		if (clientAddress.hasTrustedProxies()) {
			org.slf4j.LoggerFactory.getLogger(AppContext.class).info("Trusted proxies: {} (client address from {})",
					config.get("security.trusted-proxies", ""), ClientAddress.CHAIN_HEADER);
		}
		this.sessions = new org.tamacat.tickets.web.session.SessionTokens(sessionSecret(config), sessionKeys,
				java.time.Duration.ofMinutes(config.getInt("session.timeout-minutes", 30)),
				java.time.Duration.ofHours(config.getInt("session.absolute-timeout-hours", 12)), config.getBoolean("session.cookie-secure", true));
		this.passkeys = new org.tamacat.tickets.user.PasskeyService(
				redmine.extensions() == RedmineDatabase.Extensions.READY ? redmine.database() : null, webAuthn(config), users, lockout,
				LoginPolicy.fromConfig(config), clock);
		// LDAP (T-404), off unless ldap.enabled (TTKT_LDAP_ENABLED=true): no directory is contacted, the administration
		// of auth sources answers 404 and users of an auth source cannot sign in. The account passwords are ciphered
		// with Redmine's database_cipher_key, as the two-factor keys
		this.authSources = new org.tamacat.tickets.authsource.AuthSourceRepository(redmine.database(),
				config.secret("database.cipher-key").orElse(null));
		this.ldap = !config.getBoolean("ldap.enabled", false) ? null
				: new org.tamacat.tickets.authsource.LdapAuthentication(authSources, redmine.writable() ? a -> {
			java.util.Map<String, Object> attrs = new java.util.HashMap<>();
			attrs.put("firstname", a.firstname());
			attrs.put("lastname", a.lastname());
			attrs.put("mail", a.mail());
			return new org.tamacat.tickets.admin.UserAdmin(redmine.database(), settings, clock).createFromAuthSource(a.login(),
					a.authSourceId(), attrs, new java.util.LinkedHashMap<>(), null);
		} : null);
		if (ldap != null) {
			org.slf4j.LoggerFactory.getLogger(AppContext.class).info("LDAP authentication: enabled");
		}
		this.login = new LoginService(users, lockout, LoginPolicy.fromConfig(config), clock, redmine.writable(), twofa, ldap);
		this.passwords = new PasswordService(redmine, users, settings, clock).withLdap(ldap);
		this.version = Objects.requireNonNull(version, "version");
		// thumbnails are cached in thumbnail.path (TTKT_THUMBNAIL_PATH), as Redmine's tmp/thumbnails
		this.attachments = new org.tamacat.tickets.attachment.AttachmentService(redmine.database(), settings,
				org.tamacat.tickets.storage.AttachmentStorageProvider.load(config), clock, java.nio.file.Path.of(config.get("thumbnail.path",
						org.tamacat.tickets.attachment.AttachmentService.defaultThumbnailDir().toString())));
		// the mail queue in the extension table when it can be written, otherwise in memory (lost at restart, as Redmine's)
		org.tamacat.tickets.mail.MailQueue queue = redmine.extensions() == RedmineDatabase.Extensions.READY
				? new org.tamacat.tickets.mail.MailQueue.Db(redmine.database()) : new org.tamacat.tickets.mail.MailQueue.Memory();
		this.mailSender = org.tamacat.tickets.mail.MailSender.from(config);
		this.notifier = new org.tamacat.tickets.mail.Notifier(redmine.database(), settings, Messages::get, queue, clock);
		this.mailWorker = new org.tamacat.tickets.mail.MailWorker(queue, mailSender, clock);
		org.slf4j.LoggerFactory.getLogger(AppContext.class).info("Mail delivery: {} ({}, queue {})", mailSender.delivery(), mailSender,
				queue.getClass().getSimpleName());
		if (!mailSender.delivery().equals("none")) {
			mailWorker.start(config.getSeconds("mail.queue.interval", java.time.Duration.ofSeconds(15)));
		}
	}

	/**
	 * {@code session.secret} ({@code TTKT_SESSION_SECRET(_FILE)}): the key the session tokens are
	 * signed with, the same on every node, at least 32 characters. Without it a random key is made
	 * at startup: sessions end at a restart and cannot be shared by several nodes.
	 */
	static byte[] sessionSecret(AppConfig config) {
		java.util.Optional<String> s = config.secret("session.secret").map(String::strip).filter(v -> !v.isEmpty());
		if (s.isPresent()) {
			if (s.get().length() < 32) {
				throw new IllegalStateException("session.secret (TTKT_SESSION_SECRET) must be at least 32 characters");
			}
			return s.get().getBytes(java.nio.charset.StandardCharsets.UTF_8);
		}
		org.slf4j.LoggerFactory.getLogger(AppContext.class).warn("session.secret (TTKT_SESSION_SECRET) is not set: a random key is used;"
				+ " sessions end at a restart and cannot be shared by several nodes");
		byte[] key = new byte[32];
		new java.security.SecureRandom().nextBytes(key);
		return key;
	}

	/**
	 * Passkeys (T-403) are on when {@code webauthn.rp-id} ({@code TTKT_WEBAUTHN_RP_ID}) is set: the
	 * host name of the tamacat-tickets URL (e.g. {@code tickets.example.com}; {@code localhost} for
	 * development). {@code webauthn.origins} lists the accepted origins, comma-separated (default
	 * {@code https://<rp-id>}); {@code webauthn.rp-name} is shown by the authenticator.
	 */
	static org.tamacat.tickets.security.webauthn.WebAuthn webAuthn(AppConfig config) {
		String id = config.get("webauthn.rp-id", "").strip();
		if (id.isEmpty()) {
			return null;
		}
		java.util.Set<String> origins = new java.util.LinkedHashSet<>();
		for (String o : config.get("webauthn.origins", "https://" + id).split(",")) {
			if (!o.isBlank()) {
				origins.add(o.strip().replaceAll("/+$", ""));
			}
		}
		org.slf4j.LoggerFactory.getLogger(AppContext.class).info("Passkeys: RP ID {}, origins {}", id, origins);
		return new org.tamacat.tickets.security.webauthn.WebAuthn(
				new org.tamacat.tickets.security.webauthn.WebAuthn.RelyingParty(id, config.get("webauthn.rp-name", "tamacat-tickets"), origins));
	}

	/** The client address for the audit log and the per-address sign-in limit. */
	public ClientAddress clientAddress() {
		return clientAddress;
	}

	public org.tamacat.tickets.authsource.AuthSourceRepository authSources() {
		return authSources;
	}

	/** null when LDAP is off (the default). */
	public org.tamacat.tickets.authsource.LdapAuthentication ldap() {
		return ldap;
	}

	public boolean ldapEnabled() {
		return ldap != null;
	}

	/** Passkeys (T-403). */
	public org.tamacat.tickets.user.PasskeyService passkeys() {
		return passkeys;
	}

	/** Stateless sessions (T-407). */
	public org.tamacat.tickets.web.session.SessionTokens sessions() {
		return sessions;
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

	/** Password recovery (T-304). */
	public org.tamacat.tickets.user.PasswordRecoveryService recovery() {
		return new org.tamacat.tickets.user.PasswordRecoveryService(redmine.database(), users, passwords, settings, clock);
	}

	/** Self-registration and activation (T-304). */
	public org.tamacat.tickets.user.RegistrationService registration() {
		return new org.tamacat.tickets.user.RegistrationService(redmine.database(), settings, clock);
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

	/** How notification mails are sent (T-303). */
	public org.tamacat.tickets.mail.MailSender mailSender() {
		return mailSender;
	}

	public org.tamacat.tickets.mail.Notifier notifier() {
		return notifier;
	}

	/**
	 * Builds the notification mails of a request's events in the background and has them sent
	 * (Redmine's {@code after_commit} callbacks and {@code deliver_later}); nothing when mail
	 * delivery is off.
	 */
	public void mail(java.util.List<org.tamacat.tickets.mail.MailEvents.Event> events) {
		if (events.isEmpty() || mailSender.delivery().equals("none")) {
			return;
		}
		background("notifications", () -> {
			notifier.dispatch(events);
			mailWorker.trigger();
		});
	}

	/** Has the queued mails sent now (a mail queued again by the administrator); nothing when mail delivery is off. */
	public void sendQueuedMails() {
		if (!mailSender.delivery().equals("none")) {
			mailWorker.trigger();
		}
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

	/** The audit log (T-307). */
	public org.tamacat.tickets.audit.AuditLog audit() {
		return audit;
	}

	/** When the application started. */
	public java.time.Instant startedAt() {
		return startedAt;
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
		mailWorker.close();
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
