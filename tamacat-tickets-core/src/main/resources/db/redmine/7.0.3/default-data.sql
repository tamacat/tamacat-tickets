-- Default data of a new Redmine 7.0.3 database: what `rake db:migrate` and
-- `rake redmine:load_default_data` leave in it. Generated from a reference install
-- (docs/reference/README.md). Portable SQL for MySQL and H2: no backslash escapes.
-- {{key}} is a bound parameter: names come from default-data-<lang>.properties,
-- {{now}} / {{now6}} is the install time (seconds / microseconds, UTC).

INSERT INTO `ar_internal_metadata` (`key`, `value`, `created_at`, `updated_at`) VALUES ('environment', 'production', {{now6}}, {{now6}});

INSERT INTO `users` (`id`, `login`, `hashed_password`, `firstname`, `lastname`, `admin`, `status`, `last_login_on`, `language`, `auth_source_id`, `created_on`, `updated_on`, `type`, `mail_notification`, `salt`, `must_change_passwd`, `passwd_changed_on`, `twofa_scheme`, `twofa_totp_key`, `twofa_totp_last_used_at`, `twofa_required`) VALUES (1, 'admin', {{admin.hashed_password}}, 'Redmine', 'Admin', 1, 1, NULL, '', NULL, {{now}}, {{now}}, 'User', 'all', {{admin.salt}}, 1, NULL, NULL, NULL, NULL, 0);
INSERT INTO `users` (`id`, `login`, `hashed_password`, `firstname`, `lastname`, `admin`, `status`, `last_login_on`, `language`, `auth_source_id`, `created_on`, `updated_on`, `type`, `mail_notification`, `salt`, `must_change_passwd`, `passwd_changed_on`, `twofa_scheme`, `twofa_totp_key`, `twofa_totp_last_used_at`, `twofa_required`) VALUES (2, '', '', '', 'Anonymous users', 0, 1, NULL, '', NULL, {{now}}, {{now}}, 'GroupAnonymous', '', NULL, 0, NULL, NULL, NULL, NULL, 0);
INSERT INTO `users` (`id`, `login`, `hashed_password`, `firstname`, `lastname`, `admin`, `status`, `last_login_on`, `language`, `auth_source_id`, `created_on`, `updated_on`, `type`, `mail_notification`, `salt`, `must_change_passwd`, `passwd_changed_on`, `twofa_scheme`, `twofa_totp_key`, `twofa_totp_last_used_at`, `twofa_required`) VALUES (3, '', '', '', 'Non member users', 0, 1, NULL, '', NULL, {{now}}, {{now}}, 'GroupNonMember', '', NULL, 0, NULL, NULL, NULL, NULL, 0);
INSERT INTO `users` (`id`, `login`, `hashed_password`, `firstname`, `lastname`, `admin`, `status`, `last_login_on`, `language`, `auth_source_id`, `created_on`, `updated_on`, `type`, `mail_notification`, `salt`, `must_change_passwd`, `passwd_changed_on`, `twofa_scheme`, `twofa_totp_key`, `twofa_totp_last_used_at`, `twofa_required`) VALUES (4, '', '', '', 'Anonymous', 0, 0, NULL, '', NULL, {{now}}, {{now}}, 'AnonymousUser', 'only_assigned', NULL, 0, NULL, NULL, NULL, NULL, 0);

INSERT INTO `email_addresses` (`id`, `user_id`, `address`, `is_default`, `notify`, `created_on`, `updated_on`) VALUES (1, 1, 'admin@dummy.invalid', 1, 1, {{now}}, {{now}});

INSERT INTO `roles` (`id`, `name`, `position`, `assignable`, `builtin`, `permissions`, `issues_visibility`, `users_visibility`, `time_entries_visibility`, `all_roles_managed`, `settings`, `default_time_entry_activity_id`) VALUES (1, 'Non member', 0, 1, 1, '---
- :view_issues
- :add_issues
- :add_issue_notes
- :save_queries
- :view_gantt
- :view_calendar
- :view_time_entries
- :view_news
- :comment_news
- :view_documents
- :view_wiki_pages
- :view_wiki_edits
- :view_messages
- :add_messages
- :view_files
- :browse_repository
- :view_changesets
', 'default', 'members_of_visible_projects', 'all', 1, NULL, NULL);
INSERT INTO `roles` (`id`, `name`, `position`, `assignable`, `builtin`, `permissions`, `issues_visibility`, `users_visibility`, `time_entries_visibility`, `all_roles_managed`, `settings`, `default_time_entry_activity_id`) VALUES (2, 'Anonymous', 0, 1, 2, '---
- :view_issues
- :view_gantt
- :view_calendar
- :view_time_entries
- :view_news
- :view_documents
- :view_wiki_pages
- :view_wiki_edits
- :view_messages
- :view_files
- :browse_repository
- :view_changesets
', 'default', 'members_of_visible_projects', 'all', 1, NULL, NULL);
INSERT INTO `roles` (`id`, `name`, `position`, `assignable`, `builtin`, `permissions`, `issues_visibility`, `users_visibility`, `time_entries_visibility`, `all_roles_managed`, `settings`, `default_time_entry_activity_id`) VALUES (3, {{role.manager}}, 1, 1, 0, '---
- :add_project
- :edit_project
- :close_project
- :delete_project
- :select_project_publicity
- :select_project_modules
- :manage_members
- :manage_versions
- :add_subprojects
- :manage_public_queries
- :save_queries
- :use_webhooks
- :view_issues
- :add_issues
- :edit_issues
- :edit_own_issues
- :copy_issues
- :manage_issue_relations
- :manage_subtasks
- :set_issues_private
- :set_own_issues_private
- :add_issue_notes
- :edit_issue_notes
- :edit_own_issue_notes
- :view_private_notes
- :set_notes_private
- :delete_issues
- :view_issue_watchers
- :add_issue_watchers
- :delete_issue_watchers
- :import_issues
- :manage_categories
- :view_time_entries
- :log_time
- :edit_time_entries
- :edit_own_time_entries
- :manage_project_activities
- :log_time_for_other_users
- :import_time_entries
- :view_news
- :manage_news
- :comment_news
- :view_documents
- :add_documents
- :edit_documents
- :delete_documents
- :view_files
- :manage_files
- :view_wiki_pages
- :view_wiki_edits
- :export_wiki_pages
- :edit_wiki_pages
- :rename_wiki_pages
- :delete_wiki_pages
- :delete_wiki_pages_attachments
- :view_wiki_page_watchers
- :add_wiki_page_watchers
- :delete_wiki_page_watchers
- :protect_wiki_pages
- :manage_wiki
- :view_changesets
- :browse_repository
- :commit_access
- :manage_related_issues
- :manage_repository
- :view_messages
- :add_messages
- :edit_messages
- :edit_own_messages
- :delete_messages
- :delete_own_messages
- :view_message_watchers
- :add_message_watchers
- :delete_message_watchers
- :manage_boards
- :view_calendar
- :view_gantt
', 'all', 'all', 'all', 1, NULL, NULL);
INSERT INTO `roles` (`id`, `name`, `position`, `assignable`, `builtin`, `permissions`, `issues_visibility`, `users_visibility`, `time_entries_visibility`, `all_roles_managed`, `settings`, `default_time_entry_activity_id`) VALUES (4, {{role.developer}}, 2, 1, 0, '---
- :manage_versions
- :manage_categories
- :view_issues
- :add_issues
- :edit_issues
- :view_private_notes
- :set_notes_private
- :manage_issue_relations
- :manage_subtasks
- :add_issue_notes
- :save_queries
- :view_gantt
- :view_calendar
- :log_time
- :view_time_entries
- :view_news
- :comment_news
- :view_documents
- :view_wiki_pages
- :view_wiki_edits
- :edit_wiki_pages
- :delete_wiki_pages
- :view_messages
- :add_messages
- :edit_own_messages
- :view_files
- :manage_files
- :browse_repository
- :view_changesets
- :commit_access
- :manage_related_issues
', 'default', 'members_of_visible_projects', 'all', 1, NULL, NULL);
INSERT INTO `roles` (`id`, `name`, `position`, `assignable`, `builtin`, `permissions`, `issues_visibility`, `users_visibility`, `time_entries_visibility`, `all_roles_managed`, `settings`, `default_time_entry_activity_id`) VALUES (5, {{role.reporter}}, 3, 1, 0, '---
- :view_issues
- :add_issues
- :add_issue_notes
- :save_queries
- :view_gantt
- :view_calendar
- :log_time
- :view_time_entries
- :view_news
- :comment_news
- :view_documents
- :view_wiki_pages
- :view_wiki_edits
- :view_messages
- :add_messages
- :edit_own_messages
- :view_files
- :browse_repository
- :view_changesets
', 'default', 'members_of_visible_projects', 'all', 1, NULL, NULL);

INSERT INTO `settings` (`id`, `name`, `value`, `updated_on`) VALUES (1, 'default_notification_option', 'only_assigned', NULL);
INSERT INTO `settings` (`id`, `name`, `value`, `updated_on`) VALUES (2, 'text_formatting', 'common_mark', NULL);
INSERT INTO `settings` (`id`, `name`, `value`, `updated_on`) VALUES (3, 'wiki_tablesort_enabled', '0', NULL);
INSERT INTO `settings` (`id`, `name`, `value`, `updated_on`) VALUES (4, 'default_issue_start_date_to_creation_date', '0', NULL);
INSERT INTO `settings` (`id`, `name`, `value`, `updated_on`) VALUES (5, 'default_projects_tracker_ids', '---
- ''1''
- ''2''
- ''3''
', {{now}});

INSERT INTO `trackers` (`id`, `name`, `description`, `position`, `is_in_roadmap`, `fields_bits`, `default_status_id`, `private_by_default`) VALUES (1, {{tracker.bug}}, NULL, 1, 0, 0, 1, 0);
INSERT INTO `trackers` (`id`, `name`, `description`, `position`, `is_in_roadmap`, `fields_bits`, `default_status_id`, `private_by_default`) VALUES (2, {{tracker.feature}}, NULL, 2, 1, 0, 1, 0);
INSERT INTO `trackers` (`id`, `name`, `description`, `position`, `is_in_roadmap`, `fields_bits`, `default_status_id`, `private_by_default`) VALUES (3, {{tracker.support}}, NULL, 3, 0, 0, 1, 0);

INSERT INTO `issue_statuses` (`id`, `name`, `description`, `is_closed`, `position`, `default_done_ratio`) VALUES (1, {{status.new}}, NULL, 0, 1, NULL);
INSERT INTO `issue_statuses` (`id`, `name`, `description`, `is_closed`, `position`, `default_done_ratio`) VALUES (2, {{status.in_progress}}, NULL, 0, 2, NULL);
INSERT INTO `issue_statuses` (`id`, `name`, `description`, `is_closed`, `position`, `default_done_ratio`) VALUES (3, {{status.resolved}}, NULL, 0, 3, NULL);
INSERT INTO `issue_statuses` (`id`, `name`, `description`, `is_closed`, `position`, `default_done_ratio`) VALUES (4, {{status.feedback}}, NULL, 0, 4, NULL);
INSERT INTO `issue_statuses` (`id`, `name`, `description`, `is_closed`, `position`, `default_done_ratio`) VALUES (5, {{status.closed}}, NULL, 1, 5, NULL);
INSERT INTO `issue_statuses` (`id`, `name`, `description`, `is_closed`, `position`, `default_done_ratio`) VALUES (6, {{status.rejected}}, NULL, 1, 6, NULL);

INSERT INTO `enumerations` (`id`, `name`, `position`, `is_default`, `type`, `active`, `project_id`, `parent_id`, `position_name`) VALUES (1, {{priority.low}}, 1, 0, 'IssuePriority', 1, NULL, NULL, 'lowest');
INSERT INTO `enumerations` (`id`, `name`, `position`, `is_default`, `type`, `active`, `project_id`, `parent_id`, `position_name`) VALUES (2, {{priority.normal}}, 2, 1, 'IssuePriority', 1, NULL, NULL, 'default');
INSERT INTO `enumerations` (`id`, `name`, `position`, `is_default`, `type`, `active`, `project_id`, `parent_id`, `position_name`) VALUES (3, {{priority.high}}, 3, 0, 'IssuePriority', 1, NULL, NULL, 'high3');
INSERT INTO `enumerations` (`id`, `name`, `position`, `is_default`, `type`, `active`, `project_id`, `parent_id`, `position_name`) VALUES (4, {{priority.urgent}}, 4, 0, 'IssuePriority', 1, NULL, NULL, 'high2');
INSERT INTO `enumerations` (`id`, `name`, `position`, `is_default`, `type`, `active`, `project_id`, `parent_id`, `position_name`) VALUES (5, {{priority.immediate}}, 5, 0, 'IssuePriority', 1, NULL, NULL, 'highest');
INSERT INTO `enumerations` (`id`, `name`, `position`, `is_default`, `type`, `active`, `project_id`, `parent_id`, `position_name`) VALUES (6, {{document_category.user}}, 1, 0, 'DocumentCategory', 1, NULL, NULL, NULL);
INSERT INTO `enumerations` (`id`, `name`, `position`, `is_default`, `type`, `active`, `project_id`, `parent_id`, `position_name`) VALUES (7, {{document_category.technical}}, 2, 0, 'DocumentCategory', 1, NULL, NULL, NULL);
INSERT INTO `enumerations` (`id`, `name`, `position`, `is_default`, `type`, `active`, `project_id`, `parent_id`, `position_name`) VALUES (8, {{activity.design}}, 1, 0, 'TimeEntryActivity', 1, NULL, NULL, NULL);
INSERT INTO `enumerations` (`id`, `name`, `position`, `is_default`, `type`, `active`, `project_id`, `parent_id`, `position_name`) VALUES (9, {{activity.development}}, 2, 0, 'TimeEntryActivity', 1, NULL, NULL, NULL);

INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (1, 1, 1, 2, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (2, 1, 1, 3, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (3, 1, 1, 4, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (4, 1, 1, 5, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (5, 1, 1, 6, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (6, 1, 2, 1, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (7, 1, 2, 3, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (8, 1, 2, 4, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (9, 1, 2, 5, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (10, 1, 2, 6, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (11, 1, 3, 1, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (12, 1, 3, 2, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (13, 1, 3, 4, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (14, 1, 3, 5, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (15, 1, 3, 6, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (16, 1, 4, 1, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (17, 1, 4, 2, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (18, 1, 4, 3, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (19, 1, 4, 5, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (20, 1, 4, 6, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (21, 1, 5, 1, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (22, 1, 5, 2, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (23, 1, 5, 3, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (24, 1, 5, 4, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (25, 1, 5, 6, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (26, 1, 6, 1, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (27, 1, 6, 2, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (28, 1, 6, 3, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (29, 1, 6, 4, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (30, 1, 6, 5, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (31, 2, 1, 2, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (32, 2, 1, 3, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (33, 2, 1, 4, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (34, 2, 1, 5, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (35, 2, 1, 6, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (36, 2, 2, 1, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (37, 2, 2, 3, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (38, 2, 2, 4, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (39, 2, 2, 5, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (40, 2, 2, 6, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (41, 2, 3, 1, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (42, 2, 3, 2, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (43, 2, 3, 4, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (44, 2, 3, 5, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (45, 2, 3, 6, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (46, 2, 4, 1, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (47, 2, 4, 2, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (48, 2, 4, 3, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (49, 2, 4, 5, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (50, 2, 4, 6, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (51, 2, 5, 1, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (52, 2, 5, 2, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (53, 2, 5, 3, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (54, 2, 5, 4, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (55, 2, 5, 6, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (56, 2, 6, 1, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (57, 2, 6, 2, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (58, 2, 6, 3, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (59, 2, 6, 4, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (60, 2, 6, 5, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (61, 3, 1, 2, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (62, 3, 1, 3, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (63, 3, 1, 4, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (64, 3, 1, 5, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (65, 3, 1, 6, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (66, 3, 2, 1, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (67, 3, 2, 3, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (68, 3, 2, 4, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (69, 3, 2, 5, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (70, 3, 2, 6, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (71, 3, 3, 1, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (72, 3, 3, 2, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (73, 3, 3, 4, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (74, 3, 3, 5, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (75, 3, 3, 6, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (76, 3, 4, 1, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (77, 3, 4, 2, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (78, 3, 4, 3, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (79, 3, 4, 5, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (80, 3, 4, 6, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (81, 3, 5, 1, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (82, 3, 5, 2, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (83, 3, 5, 3, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (84, 3, 5, 4, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (85, 3, 5, 6, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (86, 3, 6, 1, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (87, 3, 6, 2, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (88, 3, 6, 3, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (89, 3, 6, 4, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (90, 3, 6, 5, 3, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (91, 1, 1, 2, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (92, 1, 1, 3, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (93, 1, 1, 4, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (94, 1, 1, 5, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (95, 1, 2, 3, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (96, 1, 2, 4, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (97, 1, 2, 5, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (98, 1, 3, 2, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (99, 1, 3, 4, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (100, 1, 3, 5, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (101, 1, 4, 2, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (102, 1, 4, 3, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (103, 1, 4, 5, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (104, 2, 1, 2, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (105, 2, 1, 3, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (106, 2, 1, 4, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (107, 2, 1, 5, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (108, 2, 2, 3, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (109, 2, 2, 4, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (110, 2, 2, 5, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (111, 2, 3, 2, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (112, 2, 3, 4, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (113, 2, 3, 5, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (114, 2, 4, 2, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (115, 2, 4, 3, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (116, 2, 4, 5, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (117, 3, 1, 2, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (118, 3, 1, 3, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (119, 3, 1, 4, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (120, 3, 1, 5, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (121, 3, 2, 3, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (122, 3, 2, 4, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (123, 3, 2, 5, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (124, 3, 3, 2, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (125, 3, 3, 4, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (126, 3, 3, 5, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (127, 3, 4, 2, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (128, 3, 4, 3, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (129, 3, 4, 5, 4, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (130, 1, 1, 5, 5, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (131, 1, 2, 5, 5, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (132, 1, 3, 5, 5, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (133, 1, 4, 5, 5, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (134, 1, 3, 4, 5, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (135, 2, 1, 5, 5, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (136, 2, 2, 5, 5, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (137, 2, 3, 5, 5, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (138, 2, 4, 5, 5, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (139, 2, 3, 4, 5, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (140, 3, 1, 5, 5, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (141, 3, 2, 5, 5, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (142, 3, 3, 5, 5, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (143, 3, 4, 5, 5, 0, 0, 'WorkflowTransition', NULL, NULL);
INSERT INTO `workflows` (`id`, `tracker_id`, `old_status_id`, `new_status_id`, `role_id`, `assignee`, `author`, `type`, `field_name`, `rule`) VALUES (144, 3, 3, 4, 5, 0, 0, 'WorkflowTransition', NULL, NULL);

INSERT INTO `queries` (`id`, `project_id`, `name`, `filters`, `user_id`, `column_names`, `sort_criteria`, `group_by`, `type`, `visibility`, `options`, `description`) VALUES (1, NULL, {{query.assigned_to_me}}, '---
status_id:
  :operator: o
  :values:
  - ''''
assigned_to_id:
  :operator: "="
  :values:
  - me
project.status:
  :operator: "="
  :values:
  - ''1''
', 0, NULL, '---
- - priority
  - desc
- - updated_on
  - desc
', NULL, 'IssueQuery', 2, NULL, NULL);
INSERT INTO `queries` (`id`, `project_id`, `name`, `filters`, `user_id`, `column_names`, `sort_criteria`, `group_by`, `type`, `visibility`, `options`, `description`) VALUES (2, NULL, {{query.reported}}, '---
status_id:
  :operator: o
  :values:
  - ''''
author_id:
  :operator: "="
  :values:
  - me
project.status:
  :operator: "="
  :values:
  - ''1''
', 0, NULL, '---
- - updated_on
  - desc
', NULL, 'IssueQuery', 2, NULL, NULL);
INSERT INTO `queries` (`id`, `project_id`, `name`, `filters`, `user_id`, `column_names`, `sort_criteria`, `group_by`, `type`, `visibility`, `options`, `description`) VALUES (3, NULL, {{query.updated}}, '---
status_id:
  :operator: o
  :values:
  - ''''
updated_by:
  :operator: "="
  :values:
  - me
project.status:
  :operator: "="
  :values:
  - ''1''
', 0, NULL, '---
- - updated_on
  - desc
', NULL, 'IssueQuery', 2, NULL, NULL);
INSERT INTO `queries` (`id`, `project_id`, `name`, `filters`, `user_id`, `column_names`, `sort_criteria`, `group_by`, `type`, `visibility`, `options`, `description`) VALUES (4, NULL, {{query.watched}}, '---
status_id:
  :operator: o
  :values:
  - ''''
watcher_id:
  :operator: "="
  :values:
  - me
project.status:
  :operator: "="
  :values:
  - ''1''
', 0, NULL, '---
- - updated_on
  - desc
', NULL, 'IssueQuery', 2, NULL, NULL);
INSERT INTO `queries` (`id`, `project_id`, `name`, `filters`, `user_id`, `column_names`, `sort_criteria`, `group_by`, `type`, `visibility`, `options`, `description`) VALUES (5, NULL, {{query.my_projects}}, '---
status:
  :operator: "="
  :values:
  - ''1''
id:
  :operator: "="
  :values:
  - mine
', 0, NULL, NULL, NULL, 'ProjectQuery', 2, NULL, NULL);
INSERT INTO `queries` (`id`, `project_id`, `name`, `filters`, `user_id`, `column_names`, `sort_criteria`, `group_by`, `type`, `visibility`, `options`, `description`) VALUES (6, NULL, {{query.my_bookmarks}}, '---
status:
  :operator: "="
  :values:
  - ''1''
id:
  :operator: "="
  :values:
  - bookmarks
', 0, NULL, NULL, NULL, 'ProjectQuery', 2, NULL, NULL);
INSERT INTO `queries` (`id`, `project_id`, `name`, `filters`, `user_id`, `column_names`, `sort_criteria`, `group_by`, `type`, `visibility`, `options`, `description`) VALUES (7, NULL, {{query.spent_time}}, '---
spent_on:
  :operator: "*"
  :values:
  - ''''
user_id:
  :operator: "="
  :values:
  - me
', 0, NULL, '---
- - spent_on
  - desc
', NULL, 'TimeEntryQuery', 2, '---
:totalable_names:
- :hours
', NULL);
