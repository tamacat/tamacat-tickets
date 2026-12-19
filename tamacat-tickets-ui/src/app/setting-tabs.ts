// Redmine's settings tabs and the settings each one shows.

/**
 * How a setting is edited: b check box ("1" / "0"), s text, t text area, n number, sel a choice,
 * multi check boxes over choices, lines a list (one per line), ro read only (edited in Redmine).
 */
export type Kind = 'b' | 's' | 't' | 'n' | 'lines' | 'ro' | { sel: string[] } | { multi: string[] };

const NOTIFIED_EVENTS = ['issue_added', 'issue_updated', 'issue_note_added', 'issue_status_updated', 'issue_assigned_to_updated',
  'issue_priority_updated', 'issue_fixed_version_updated', 'issue_attachment_added', 'news_added', 'news_comment_added', 'document_added',
  'file_added', 'message_posted', 'wiki_content_added', 'wiki_content_updated'];
const MODULES = ['issue_tracking', 'time_tracking', 'news', 'documents', 'files', 'wiki', 'repository', 'boards', 'calendar', 'gantt'];

export const TABS: [string, [string, Kind][]][] = [
  ['general', [['app_title', 's'], ['welcome_text', 't'], ['per_page_options', 's'], ['search_results_per_page', 'n'],
    ['activity_days_default', 'n'], ['host_name', 's'], ['protocol', { sel: ['http', 'https'] }],
    ['text_formatting', { sel: ['common_mark', 'textile', ''] }], ['cache_formatted_text', 'b'], ['wiki_compression', { sel: ['', 'gzip'] }],
    ['feeds_limit', 'n']]],
  ['display', [['ui_theme', 's'], ['default_language', { sel: ['en', 'ja'] }], ['force_default_language_for_anonymous', 'b'],
    ['force_default_language_for_loggedin', 'b'], ['start_of_week', { sel: ['', '1', '6', '7'] }], ['date_format', 's'], ['time_format', 's'],
    ['timespan_format', { sel: ['decimal', 'minutes'] }],
    ['user_format', { sel: ['firstname_lastname', 'firstname_lastinitial', 'firstinitial_lastname', 'firstname', 'lastname_firstname',
      'lastnamefirstname', 'lastname_comma_firstname', 'lastname', 'username'] }],
    ['gravatar_enabled', 'b'], ['gravatar_default', { sel: ['', 'wavatar', 'identicon', 'monsterid', 'retro', 'mm', 'robohash'] }],
    ['thumbnails_enabled', 'b'], ['thumbnails_size', 'n'], ['new_item_menu_tab', { sel: ['0', '1', '2'] }], ['wiki_tablesort_enabled', 'b'],
    ['reactions_enabled', 'b']]],
  ['authentication', [['login_required', 'b'], ['autologin', { sel: ['0', '1', '7', '30', '365'] }],
    ['self_registration', { sel: ['0', '1', '2', '3'] }], ['show_custom_fields_on_registration', 'b'], ['password_min_length', 'n'],
    ['password_required_char_classes', { multi: ['uppercase', 'lowercase', 'digits', 'special_chars'] }], ['password_max_age', { sel: ['0', '7', '30', '60', '90', '180', '365'] }],
    ['lost_password', 'b'], ['twofa', { sel: ['0', '1', '3', '2'] }], ['session_lifetime', 'n'], ['session_timeout', 'n']]],
  ['api', [['rest_api_enabled', 'b'], ['jsonp_enabled', 'b'], ['webhooks_enabled', 'b']]],
  ['projects', [['default_projects_public', 'b'], ['default_projects_modules', { multi: MODULES }], ['default_projects_tracker_ids', 'lines'],
    ['sequential_project_identifiers', 'b'], ['new_project_user_role_id', 's'], ['project_list_display_type', { sel: ['board', 'list'] }],
    ['default_project_query', 's'], ['project_list_defaults', 'ro']]],
  ['users', [['max_additional_emails', 'n'], ['email_domains_allowed', 't'], ['email_domains_denied', 't'],
    ['default_notification_option', { sel: ['all', 'selected', 'only_my_events', 'only_assigned', 'only_owner', 'none'] }],
    ['default_users_hide_mail', 'b'], ['default_users_no_self_notified', 'b'], ['default_users_time_zone', 's'],
    ['default_users_auto_watch_on', { multi: ['issue_created', 'issue_contributed_to'] }]]],
  ['issues', [['cross_project_issue_relations', 'b'], ['link_copied_issue', { sel: ['yes', 'no', 'ask'] }],
    ['cross_project_subtasks', { sel: ['', 'system', 'tree', 'hierarchy', 'descendants'] }], ['close_duplicate_issues', 'b'],
    ['issue_group_assignment', 'b'], ['default_issue_start_date_to_creation_date', 'b'], ['default_issue_due_date_offset', 's'],
    ['display_subprojects_issues', 'b'], ['issue_done_ratio', { sel: ['issue_field', 'issue_status'] }],
    ['issue_done_ratio_interval', { sel: ['5', '10'] }], ['non_working_week_days', { multi: ['1', '2', '3', '4', '5', '6', '7'] }],
    ['issues_export_limit', 'n'], ['gantt_items_limit', 'n'], ['gantt_months_limit', 'n'],
    ['parent_issue_dates', { sel: ['derived', 'independent'] }], ['parent_issue_priority', { sel: ['derived', 'independent'] }],
    ['parent_issue_done_ratio', { sel: ['derived', 'independent'] }], ['copy_attachments_on_issue_copy', { sel: ['yes', 'no', 'ask'] }],
    ['assignee_dropdown_display_format', { sel: ['users_then_groups', 'groups_then_users'] }], ['default_issue_query', 's'],
    ['issue_list_default_columns', 'lines'], ['issue_list_default_totals', 'lines'], ['related_issues_default_columns', 'lines'],
    ['display_related_issues_table_headers', 'b']]],
  ['timelog', [['timelog_required_fields', { multi: ['issue_id', 'comments'] }], ['timelog_max_hours_per_day', 'n'],
    ['timelog_accept_0_hours', 'b'], ['timelog_accept_future_dates', 'b'], ['timelog_accept_closed_issues', 'b'], ['time_entry_list_defaults', 'ro']]],
  ['attachments', [['attachment_max_size', 'n'], ['bulk_download_max_size', 'n'], ['attachment_extensions_allowed', 's'],
    ['attachment_extensions_denied', 's'], ['file_max_size_displayed', 'n'], ['diff_max_lines_displayed', 'n'], ['repositories_encodings', 's']]],
  ['notifications', [['mail_from', 's'], ['plain_text_mail', 'b'], ['show_status_changes_in_mail_subject', 'b'],
    ['notified_events', { multi: NOTIFIED_EVENTS }], ['emails_header', 't'], ['emails_footer', 't']]],
  ['mail_handler', [['mail_handler_body_delimiters', 't'], ['mail_handler_enable_regex_delimiters', 'b'], ['mail_handler_excluded_filenames', 's'],
    ['mail_handler_enable_regex_excluded_filenames', 'b'], ['mail_handler_preferred_body_part', { sel: ['plain', 'html'] }],
    ['mail_handler_api_enabled', 'b'], ['mail_handler_api_key', 's']]],
  ['repositories', [['enabled_scm', 'lines'], ['autofetch_changesets', 'b'], ['sys_api_enabled', 'b'], ['sys_api_key', 's'],
    ['commit_cross_project_ref', 'b'], ['commit_ref_keywords', 's'], ['commit_update_keywords', 'ro'], ['commit_logtime_enabled', 'b'],
    ['commit_logtime_activity_id', 's'], ['commit_logs_encoding', 's'], ['commit_logs_formatting', 'b'], ['repository_log_display_limit', 'n']]],
];
