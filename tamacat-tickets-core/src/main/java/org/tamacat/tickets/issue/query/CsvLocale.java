/*
 * Copyright (c) 2026 tamacat.org
 * All rights reserved.
 */
package org.tamacat.tickets.issue.query;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.Map;

/**
 * The texts and formats of Redmine 7.0.3's locales (en, ja) that its CSV exports use: column
 * captions, yes / no, relation labels, "n days", the default date and time formats, the CSV
 * encoding of the language ({@code general_csv_encoding}). The values are Redmine's, so that an
 * export reads the same as Redmine's.
 */
public final class CsvLocale {

	private final boolean ja;

	private CsvLocale(boolean ja) {
		this.ja = ja;
	}

	public static CsvLocale of(String language) {
		return new CsvLocale(language != null && language.toLowerCase(Locale.ROOT).startsWith("ja"));
	}

	public String language() {
		return ja ? "ja" : "en";
	}

	/** {@code general_csv_encoding}. */
	public String encoding() {
		return ja ? "CP932" : "ISO-8859-1";
	}

	private static final Map<String, String> EN = Map.ofEntries(Map.entry("id", "#"), Map.entry("project", "Project"),
			Map.entry("tracker", "Tracker"), Map.entry("parent", "Parent task"), Map.entry("parent.subject", "Parent task subject"),
			Map.entry("status", "Status"), Map.entry("priority", "Priority"), Map.entry("subject", "Subject"), Map.entry("author", "Author"),
			Map.entry("assigned_to", "Assignee"), Map.entry("watcher_users", "Watchers"), Map.entry("updated_on", "Updated"),
			Map.entry("category", "Category"), Map.entry("fixed_version", "Target version"), Map.entry("start_date", "Start date"),
			Map.entry("due_date", "Due date"), Map.entry("estimated_hours", "Estimated time"),
			Map.entry("estimated_remaining_hours", "Estimated remaining time"), Map.entry("total_estimated_hours", "Total estimated time"),
			Map.entry("spent_hours", "Spent time"), Map.entry("total_spent_hours", "Total spent time"), Map.entry("done_ratio", "% Done"),
			Map.entry("created_on", "Created"), Map.entry("closed_on", "Closed"), Map.entry("last_updated_by", "Last updated by"),
			Map.entry("relations", "Related issues"), Map.entry("attachments", "Files"), Map.entry("is_private", "Private"),
			Map.entry("description", "Description"), Map.entry("last_notes", "Last notes"),
			// time entries
			Map.entry("spent_on", "Date"), Map.entry("tweek", "Week"), Map.entry("user", "User"), Map.entry("activity", "Activity"),
			Map.entry("issue", "Issue"), Map.entry("issue.tracker", "Tracker"), Map.entry("issue.parent", "Parent task"),
			Map.entry("issue.status", "Status"), Map.entry("issue.category", "Category"), Map.entry("issue.fixed_version", "Target version"),
			Map.entry("comments", "Comment"), Map.entry("hours", "Hours"),
			// relations
			Map.entry("label_relates_to", "Related to"), Map.entry("label_duplicates", "Is duplicate of"),
			Map.entry("label_duplicated_by", "Has duplicate"), Map.entry("label_blocks", "Blocks"), Map.entry("label_blocked_by", "Blocked by"),
			Map.entry("label_precedes", "Precedes"), Map.entry("label_follows", "Follows"), Map.entry("label_copied_to", "Copied to"),
			Map.entry("label_copied_from", "Copied from"));

	private static final Map<String, String> JA = Map.ofEntries(Map.entry("id", "#"), Map.entry("project", "プロジェクト"),
			Map.entry("tracker", "トラッカー"), Map.entry("parent", "親チケット"), Map.entry("parent.subject", "親チケットの題名"),
			Map.entry("status", "ステータス"), Map.entry("priority", "優先度"), Map.entry("subject", "題名"), Map.entry("author", "作成者"),
			Map.entry("assigned_to", "担当者"), Map.entry("watcher_users", "ウォッチャー"), Map.entry("updated_on", "更新日"),
			Map.entry("category", "カテゴリ"), Map.entry("fixed_version", "対象バージョン"), Map.entry("start_date", "開始日"),
			Map.entry("due_date", "期日"), Map.entry("estimated_hours", "予定工数"), Map.entry("estimated_remaining_hours", "残工数"),
			Map.entry("total_estimated_hours", "合計予定工数"), Map.entry("spent_hours", "作業時間"), Map.entry("total_spent_hours", "合計作業時間"),
			Map.entry("done_ratio", "進捗率"), Map.entry("created_on", "作成日"), Map.entry("closed_on", "終了日"),
			Map.entry("last_updated_by", "最終更新者"), Map.entry("relations", "関連するチケット"), Map.entry("attachments", "ファイル"),
			Map.entry("is_private", "プライベート"), Map.entry("description", "説明"), Map.entry("last_notes", "最新のコメント"),
			Map.entry("spent_on", "日付"), Map.entry("tweek", "週"), Map.entry("user", "ユーザー"), Map.entry("activity", "作業分類"),
			Map.entry("issue", "チケット"), Map.entry("issue.tracker", "トラッカー"), Map.entry("issue.parent", "親チケット"),
			Map.entry("issue.status", "ステータス"), Map.entry("issue.category", "カテゴリ"), Map.entry("issue.fixed_version", "対象バージョン"),
			Map.entry("comments", "コメント"), Map.entry("hours", "時間"),
			Map.entry("label_relates_to", "関連している"), Map.entry("label_duplicates", "次のチケットと重複"),
			Map.entry("label_duplicated_by", "次のチケットが重複"), Map.entry("label_blocks", "ブロック先"), Map.entry("label_blocked_by", "ブロック元"),
			Map.entry("label_precedes", "次のチケットに先行"), Map.entry("label_follows", "次のチケットに後続"), Map.entry("label_copied_to", "コピー先"),
			Map.entry("label_copied_from", "コピー元"));

	/** A column caption or a label. */
	public String t(String key) {
		return (ja ? JA : EN).getOrDefault(key, key);
	}

	public String yes() {
		return ja ? "はい" : "Yes";
	}

	public String no() {
		return ja ? "いいえ" : "No";
	}

	/** {@code datetime.distance_in_words.x_days}. */
	public String days(int n) {
		return ja ? n + "日" : n + (n == 1 ? " day" : " days");
	}

	/** {@code format_date}: the setting {@code date_format}, else the language's. */
	public String date(LocalDate d, String setting) {
		if (d == null) {
			return null;
		}
		String f = setting == null || setting.isBlank() ? (ja ? "%Y/%m/%d" : "%m/%d/%Y") : setting;
		return strftime(f, d.atStartOfDay(java.time.ZoneOffset.UTC));
	}

	/** {@code format_time}: the date, then the setting {@code time_format} or the language's. */
	public String time(ZonedDateTime t, String dateSetting, String timeSetting) {
		if (t == null) {
			return null;
		}
		String f = timeSetting == null || timeSetting.isBlank() ? (ja ? "%H:%M" : "%I:%M %p") : timeSetting;
		return date(t.toLocalDate(), dateSetting) + " " + strftime(f, t);
	}

	/** Ruby's strftime for the directives of Redmine's formats (month names in the language). */
	String strftime(String format, ZonedDateTime t) {
		Locale locale = ja ? Locale.JAPANESE : Locale.ENGLISH;
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < format.length(); i++) {
			char c = format.charAt(i);
			if (c != '%' || i + 1 >= format.length()) {
				sb.append(c);
				continue;
			}
			char d = format.charAt(++i);
			switch (d) {
				case 'Y' -> sb.append(t.getYear());
				case 'y' -> sb.append(String.format("%02d", t.getYear() % 100));
				case 'm' -> sb.append(String.format("%02d", t.getMonthValue()));
				case 'd' -> sb.append(String.format("%02d", t.getDayOfMonth()));
				case 'e' -> sb.append(String.format("%2d", t.getDayOfMonth()));
				case 'H' -> sb.append(String.format("%02d", t.getHour()));
				case 'I' -> sb.append(String.format("%02d", t.getHour() % 12 == 0 ? 12 : t.getHour() % 12));
				case 'M' -> sb.append(String.format("%02d", t.getMinute()));
				case 'S' -> sb.append(String.format("%02d", t.getSecond()));
				case 'p' -> sb.append(ja ? (t.getHour() < 12 ? "午前" : "午後") : (t.getHour() < 12 ? "AM" : "PM"));
				case 'b' -> sb.append(ja ? t.getMonthValue() + "月" : t.getMonth().getDisplayName(TextStyle.SHORT, locale));
				case 'B' -> sb.append(ja ? t.getMonthValue() + "月" : t.getMonth().getDisplayName(TextStyle.FULL, locale));
				case '%' -> sb.append('%');
				default -> sb.append('%').append(d);
			}
		}
		return sb.toString();
	}
}
