/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.web.api;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tamacat.dao.PreparedSql;
import org.tamacat.tickets.audit.AuditLog;
import org.tamacat.tickets.mail.MailQueue;
import org.tamacat.tickets.storage.AttachmentStorage;
import org.tamacat.tickets.store.schema.RedmineDatabase;
import org.tamacat.tickets.store.schema.SchemaStatus;
import org.tamacat.tickets.web.AppContext;

/**
 * The administrator's status page (T-307; Redmine's {@code AdminController#info} and more):
 * versions, the schema check, Redmine's checks, the attachment storage, the mail queue and the
 * audit log. Nothing secret (no database URL, passwords or keys).
 */
final class AdminInfo {

	private static final Logger LOG = LoggerFactory.getLogger(AdminInfo.class);

	/** Mails of each status listed. */
	private static final int LISTED_MAILS = 20;

	private final AppContext app;

	AdminInfo(AppContext app) {
		this.app = app;
	}

	Map<String, Object> info() {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("version", app.version());
		m.put("redmineVersion", "7.0.3");
		m.put("java", Runtime.version().toString());
		m.put("startedAt", app.startedAt());
		m.put("database", database());
		m.put("schema", schema());
		AttachmentStorage.Status storage = app.attachments().storage().status();
		m.put("checks", checks(storage));
		m.put("storage", storage(storage));
		m.put("mail", mail());
		Map<String, Object> audit = new LinkedHashMap<>();
		audit.put("persistent", app.audit().persistent());
		audit.put("retentionDays", app.config().getInt("audit.retention-days", (int) AuditLog.DEFAULT_RETENTION.toDays()));
		m.put("audit", audit);
		return m;
	}

	/** The database product and version, from the JDBC driver. */
	private Map<String, Object> database() {
		Map<String, Object> m = new LinkedHashMap<>();
		try {
			app.db().queryOne(PreparedSql.of("select 1"), r -> {
				java.sql.DatabaseMetaData md = r.resultSet().getStatement().getConnection().getMetaData();
				m.put("product", md.getDatabaseProductName());
				m.put("version", md.getDatabaseProductVersion());
				return 1;
			});
		} catch (RuntimeException e) {
			LOG.debug("database metadata", e);
		}
		return m;
	}

	/** The schema check (DESIGN.md 4.2) and the extension tables (4.1). */
	private Map<String, Object> schema() {
		RedmineDatabase r = app.redmine();
		SchemaStatus st = r.schemaStatus();
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("mode", st.mode().name());
		m.put("writable", r.writable());
		m.put("missing", st.missing());
		m.put("extra", st.extra());
		m.put("ignored", st.ignored());
		m.put("extensions", r.extensions().name());
		List<Map<String, Object>> versions = new ArrayList<>();
		if (r.extensions() == RedmineDatabase.Extensions.READY) {
			try {
				app.db().queryList(PreparedSql.of("select version, description, installed_at from ttkt_schema_version order by version"), x -> {
					Map<String, Object> v = new LinkedHashMap<>();
					v.put("version", x.getInt("version"));
					v.put("description", x.getString("description"));
					v.put("installedAt", x.getInstant("installed_at"));
					return versions.add(v);
				});
			} catch (RuntimeException e) {
				LOG.warn("Could not read the extension table versions", e);
			}
		}
		m.put("extensionVersions", versions);
		return m;
	}

	/** Redmine's checks (admin/info) that apply here, and the schema. */
	private List<Map<String, Object>> checks(AttachmentStorage.Status storage) {
		List<Map<String, Object>> l = new ArrayList<>();
		// User.default_admin_account_changed?: no active "admin" whose password is "admin"
		boolean defaultAdmin = app.users().findByLogin("admin").filter(u -> u.active())
				.map(u -> app.passwords().verify(u.id(), "admin")).orElse(false);
		l.add(check("defaultAdminChanged", !defaultAdmin));
		l.add(check("attachmentsWritable", storage.writable()));
		l.add(check("schemaNormal", app.redmine().schemaStatus().mode() == SchemaStatus.Mode.NORMAL));
		l.add(check("extensionsReady", app.redmine().extensions() == RedmineDatabase.Extensions.READY));
		l.add(check("mailDelivery", !app.mailSender().delivery().equals("none")));
		return l;
	}

	private static Map<String, Object> check(String name, boolean ok) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("name", name);
		m.put("ok", ok);
		return m;
	}

	private Map<String, Object> storage(AttachmentStorage.Status s) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("provider", app.attachments().storage().id());
		m.put("location", s.location());
		m.put("writable", s.writable());
		m.put("error", s.error());
		app.db().queryOne(PreparedSql.of("select count(*), coalesce(sum(filesize), 0) from attachments"), r -> {
			m.put("attachments", r.getLong(1));
			m.put("bytes", r.getLong(2));
			return 1;
		});
		return m;
	}

	private Map<String, Object> mail() {
		MailQueue q = app.notifier().queue();
		MailQueue.Stats st = q.stats();
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("delivery", app.mailSender().delivery());
		m.put("persistent", q instanceof MailQueue.Db);
		m.put("queued", st.queued());
		m.put("sent", st.sent());
		m.put("failed", st.failed());
		m.put("maxAttempts", MailQueue.MAX_ATTEMPTS);
		m.put("queuedMails", q.list(MailQueue.QUEUED, LISTED_MAILS));
		m.put("failedMails", q.list(MailQueue.FAILED, LISTED_MAILS));
		return m;
	}
}
