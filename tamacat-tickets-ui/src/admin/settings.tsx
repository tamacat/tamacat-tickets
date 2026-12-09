import { useEffect, useState, type ReactNode } from 'react';
import Alert from '@cloudscape-design/components/alert';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import ColumnLayout from '@cloudscape-design/components/column-layout';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import Tabs from '@cloudscape-design/components/tabs';
import Textarea from '@cloudscape-design/components/textarea';

import { api, errorText } from '../lib/api';
import { boot, t } from '../lib/boot';
import { AdminShell, ErrorSummary, opt, useAdminFlash, useErrors, useSudo } from './common';

interface Definition {
  name: string;
  defaultValue: unknown;
  serialized: boolean;
}

/**
 * How a setting is edited: b check box ("1" / "0"), s text, t text area, n number, sel a choice,
 * multi check boxes over choices, lines a list (one per line), ro read only (edited in Redmine).
 */
type Kind = 'b' | 's' | 't' | 'n' | 'lines' | 'ro' | { sel: string[] } | { multi: string[] };

/** How notification mails are sent, and the queue (T-303). */
interface MailStatus {
  delivery: 'smtp' | 'log' | 'none';
  queued: number;
  failed: number;
}

const NOTIFIED_EVENTS = ['issue_added', 'issue_updated', 'issue_note_added', 'issue_status_updated', 'issue_assigned_to_updated',
  'issue_priority_updated', 'issue_fixed_version_updated', 'issue_attachment_added', 'news_added', 'news_comment_added', 'document_added',
  'file_added', 'message_posted', 'wiki_content_added', 'wiki_content_updated'];
const MODULES = ['issue_tracking', 'time_tracking', 'news', 'documents', 'files', 'wiki', 'repository', 'boards', 'calendar', 'gantt'];

/** Redmine's settings tabs and the settings each one shows. */
const TABS: [string, [string, Kind][]][] = [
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

const settingLabel = (name: string) => boot.messages[`admin.setting.${name}`] ?? name;
const choiceLabel = (name: string, v: string) => boot.messages[`admin.setting.${name}.${v}`] ?? (v === '' ? t('admin.settingNone') : v);
const asText = (v: unknown) => (v == null ? '' : typeof v === 'string' ? v : String(v));
const asList = (v: unknown): string[] => (Array.isArray(v) ? v.map(String) : []);

/** The application settings (Redmine: /settings), one tab at a time. */
export function SettingsPage() {
  const [d, setD] = useState<{ catalog: Definition[]; values: Record<string, unknown>; mail?: MailStatus } | null>(null);
  const [testing, setTesting] = useState(false);
  const [values, setValues] = useState<Record<string, unknown>>({});
  const [tab, setTab] = useState(new URLSearchParams(window.location.search).get('tab') ?? 'general');
  const [saving, setSaving] = useState(false);
  const [flash, push] = useAdminFlash();
  const { errors, setErrors, fail, err } = useErrors(push);
  const { withSudo, modal } = useSudo(fail);
  const load = () => api.get<NonNullable<typeof d>>('/api/admin/settings').then((r) => { setD(r); setValues(r.values); })
    .catch((e) => push('error', errorText(e)));
  useEffect(() => { load(); }, []);

  if (!d) return <AdminShell crumbs={[{ text: t('admin.settings'), href: '/settings' }]} flash={flash}><Spinner /></AdminShell>;
  const known = new Set(d.catalog.map((c) => c.name));
  const set = (k: string, v: unknown) => setValues({ ...values, [k]: v });

  const save = (settings: [string, Kind][]) => {
    setSaving(true);
    setErrors({});
    const body: Record<string, unknown> = {};
    settings.forEach(([name, kind]) => {
      if (!known.has(name) || kind === 'ro') return;
      const v = values[name];
      if (kind === 'lines') body[name] = ['', ...asText(Array.isArray(v) ? v.join('\n') : v).split('\n').map((x) => x.trim()).filter((x) => x)];
      else if (typeof kind === 'object' && 'multi' in kind) body[name] = ['', ...asList(v)];
      else body[name] = asText(v);
    });
    withSudo((pw) => api.put('/api/admin/settings', { password: pw ?? null, settings: body }).then(() => {
      push('success', t('common.saved'));
      load();
    })).catch(fail).finally(() => setSaving(false));
  };

  // AdminController#test_email: sent now, the delivery error shown as it is
  const testEmail = () => {
    setTesting(true);
    api.post<{ ok: boolean; to?: string; error?: string }>('/api/admin/test_email')
      .then((r) => (r.ok ? push('success', t('admin.mail.testSent', { to: r.to ?? '' }))
        : push('error', t('admin.mail.testFailed', { error: r.error ?? '' }))))
      .catch(fail).finally(() => setTesting(false));
  };

  const mailStatus = (m: MailStatus | undefined): ReactNode => {
    if (!m) return null;
    return (
      <SpaceBetween size="xs">
        {m.delivery === 'none' && <Alert type="warning">{t('admin.mail.deliveryNone')}</Alert>}
        {m.delivery === 'log' && <Alert type="info">{t('admin.mail.deliveryLog')}</Alert>}
        <Box color="text-body-secondary">{t('admin.mail.queue', { queued: m.queued, failed: m.failed })}</Box>
      </SpaceBetween>
    );
  };

  const editor = (name: string, kind: Kind): ReactNode => {
    const v = values[name];
    if (kind === 'b') {
      return <Checkbox checked={asText(v) === '1' || v === true} onChange={(e) => set(name, e.detail.checked ? '1' : '0')}>{settingLabel(name)}</Checkbox>;
    }
    let input: ReactNode;
    if (kind === 's' || kind === 'n') {
      input = <Input type={kind === 'n' ? 'number' : 'text'} value={asText(v)} onChange={(e) => set(name, e.detail.value)} />;
    } else if (kind === 't') {
      input = <Textarea rows={5} value={asText(v)} onChange={(e) => set(name, e.detail.value)} />;
    } else if (kind === 'lines') {
      input = <Textarea rows={4} value={Array.isArray(v) ? v.join('\n') : asText(v)} onChange={(e) => set(name, e.detail.value)} />;
    } else if (kind === 'ro') {
      input = <Box variant="code">{JSON.stringify(v ?? null)}</Box>;
    } else if ('sel' in kind) {
      const options = kind.sel.map((x) => opt(x, choiceLabel(name, x)));
      const cur = asText(v);
      const all = options.some((o) => o.value === cur) ? options : [...options, opt(cur, cur)];
      input = <Select options={all} selectedOption={all.find((o) => o.value === cur) ?? null} onChange={(e) => set(name, e.detail.selectedOption.value ?? '')} />;
    } else {
      const list = asList(v);
      input = (
        <ColumnLayout columns={kind.multi.length > 6 ? 3 : 2}>
          {kind.multi.map((x) => (
            <Checkbox key={x} checked={list.includes(x)} onChange={(e) => set(name, e.detail.checked ? [...list, x] : list.filter((y) => y !== x))}>
              {choiceLabel(name, x)}
            </Checkbox>
          ))}
        </ColumnLayout>
      );
    }
    return <FormField label={settingLabel(name)} errorText={err(name)} description={kind === 'ro' ? t('admin.settingReadOnly') : undefined}>{input}</FormField>;
  };

  return (
    <AdminShell crumbs={[{ text: t('admin.settings'), href: '/settings' }]} flash={flash}>
      <ContentLayout header={<Header variant="h1">{t('admin.settings')}</Header>}>
        <SpaceBetween size="m">
          <ErrorSummary errors={errors} />
          <Container disableContentPaddings>
            <Tabs activeTabId={tab} onChange={(e) => { setTab(e.detail.activeTabId); setErrors({}); }}
              tabs={TABS.map(([id, settings]) => ({
                id,
                label: t(`admin.settingsTab.${id}`),
                content: (
                  <Box padding="l">
                    <SpaceBetween size="m">
                      {id === 'notifications' && mailStatus(d.mail)}
                      {settings.filter(([name]) => known.has(name)).map(([name, kind]) => <div key={name}>{editor(name, kind)}</div>)}
                      <SpaceBetween direction="horizontal" size="xs">
                        <Button variant="primary" loading={saving} disabled={boot.readOnly} onClick={() => save(settings)}>{t('common.save')}</Button>
                        {id === 'notifications' && (
                          <Button loading={testing} disabled={d.mail?.delivery === 'none'} onClick={testEmail}>{t('admin.mail.testEmail')}</Button>
                        )}
                      </SpaceBetween>
                    </SpaceBetween>
                  </Box>
                ),
              }))} />
          </Container>
        </SpaceBetween>
      </ContentLayout>
      {modal}
    </AdminShell>
  );
}
