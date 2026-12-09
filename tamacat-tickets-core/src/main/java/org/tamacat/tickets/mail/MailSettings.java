/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.mail;

import java.util.List;

import org.tamacat.tickets.admin.SettingAdmin;
import org.tamacat.tickets.setting.SettingsRepository;

/**
 * The application settings the notification mails use (Redmine's {@code Setting}), with
 * Redmine 7.0.3's defaults when a setting has no row.
 */
public record MailSettings(List<String> notifiedEvents, String mailFrom, boolean plainTextMail, String emailsHeader, String emailsFooter,
		String hostName, String protocol, String appTitle, boolean statusInSubject, String defaultLanguage, String textFormatting) {

	public static MailSettings load(SettingsRepository s) {
		return new MailSettings(s.getStringList("notified_events", List.of("issue_added", "issue_updated")), str(s, "mail_from"),
				bool(s, "plain_text_mail"), str(s, "emails_header"), str(s, "emails_footer"), str(s, "host_name"), str(s, "protocol"),
				str(s, "app_title"), bool(s, "show_status_changes_in_mail_subject"), str(s, "default_language"), str(s, "text_formatting"));
	}

	public boolean notified(String event) {
		return notifiedEvents.contains(event);
	}

	/**
	 * Redmine's {@code default_url_options}: {@code protocol://host_name} (the host name may carry a
	 * port and a path prefix, and may start with a protocol, which is then dropped).
	 */
	public String baseUrl() {
		String host = hostName == null ? "" : hostName.strip();
		host = host.replaceFirst("(?i)\\Ahttps?://", "");
		while (host.endsWith("/")) {
			host = host.substring(0, host.length() - 1);
		}
		return (protocol == null || protocol.isBlank() ? "http" : protocol.strip()) + "://" + host;
	}

	private static String str(SettingsRepository s, String name) {
		return s.raw(name).orElseGet(() -> {
			SettingAdmin.Definition d = SettingAdmin.catalog().get(name);
			return d == null || d.defaultValue() == null ? "" : String.valueOf(d.defaultValue());
		});
	}

	private static boolean bool(SettingsRepository s, String name) {
		String v = str(s, name).strip();
		return v.equals("1") || v.equalsIgnoreCase("true");
	}
}
