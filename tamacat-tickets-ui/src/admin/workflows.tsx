import { useEffect, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import ColumnLayout from '@cloudscape-design/components/column-layout';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Link from '@cloudscape-design/components/link';
import Multiselect from '@cloudscape-design/components/multiselect';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';

import { api, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { AdminShell, label, opt, useAdminFlash, useErrors, ErrorSummary } from './common';
import type { IssueStatus } from './statuses';
import type { Tracker } from './trackers';
import { coreFieldLabel } from './trackers';
import { roleName } from './roles';

interface RoleRef {
  id: number;
  name: string;
  builtin: number;
}

interface Rule {
  trackerId: number;
  oldStatusId: number;
  newStatusId: number;
  roleId: number;
  assignee: boolean;
  author: boolean;
}

interface WorkflowData {
  trackers: Tracker[];
  roles: RoleRef[];
  statuses: IssueStatus[];
  statusIds: number[];
  counts?: Record<string, number>;
  transitions?: Rule[];
  rules?: Record<string, Record<string, string[]>>;
  coreFields?: string[];
  customFields?: { id: number; name: string }[];
}

const crumb = { text: t('admin.workflows'), href: '/workflows' };

/** The selection kept in the query string: ?tracker_id=1,2&role_id=3&used_statuses_only=0. */
function selection(): { trackers: string[]; roles: string[]; used: boolean } {
  const q = new URLSearchParams(window.location.search);
  const ids = (k: string) => (q.get(k) ?? '').split(',').filter((x) => /^\d+$/.test(x));
  return { trackers: ids('tracker_id'), roles: ids('role_id'), used: q.get('used_statuses_only') !== '0' };
}

function query(trackers: string[], roles: string[], used: boolean): string {
  return `tracker_id=${trackers.join(',')}&role_id=${roles.join(',')}&used_statuses_only=${used ? '1' : '0'}`;
}

function Tabs({ active }: { active: string }) {
  const tabs = [['/workflows', 'admin.workflowTransitions'], ['/workflows/permissions', 'admin.workflowFields'], ['/workflows/copy', 'admin.workflowCopy']];
  return (
    <SpaceBetween direction="horizontal" size="m">
      {tabs.map(([href, key]) => (href === active ? <Box key={href} fontWeight="bold">{t(key)}</Box>
        : <Link key={href} href={url(href)}>{t(key)}</Link>))}
    </SpaceBetween>
  );
}

/** Tracker and role pickers; "Edit" reloads the page with the selection. */
function Selector({ d, path }: { d: WorkflowData; path: string }) {
  const sel = selection();
  const [trackers, setTrackers] = useState(sel.trackers);
  const [roles, setRoles] = useState(sel.roles);
  const [used, setUsed] = useState(sel.used);
  const to = d.trackers.map((x) => opt(x.id, x.name ?? ''));
  const ro = d.roles.map((x) => opt(x.id, roleName(x)));
  return (
    <Container>
      <SpaceBetween size="s">
        <ColumnLayout columns={2}>
          <FormField label={label('tracker_ids')}>
            <Multiselect options={to} selectedOptions={to.filter((o) => trackers.includes(o.value))}
              onChange={(e) => setTrackers(e.detail.selectedOptions.map((o) => o.value ?? ''))} />
          </FormField>
          <FormField label={label('role_ids')}>
            <Multiselect options={ro} selectedOptions={ro.filter((o) => roles.includes(o.value))}
              onChange={(e) => setRoles(e.detail.selectedOptions.map((o) => o.value ?? ''))} />
          </FormField>
        </ColumnLayout>
        <SpaceBetween direction="horizontal" size="m" alignItems="center">
          <Checkbox checked={used} onChange={(e) => setUsed(e.detail.checked)}>{t('admin.usedStatusesOnly')}</Checkbox>
          <Button disabled={trackers.length === 0 || roles.length === 0} href={url(`${path}?${query(trackers, roles, used)}`)}>{t('common.edit')}</Button>
        </SpaceBetween>
      </SpaceBetween>
    </Container>
  );
}

type Tri = boolean | 'mixed';

/** Status transitions (Redmine: /workflows/edit). */
export function WorkflowsPage() {
  const sel = selection();
  const [d, setD] = useState<WorkflowData | null>(null);
  const [changes, setChanges] = useState<Record<string, boolean>>({});
  const [saving, setSaving] = useState(false);
  const [flash, push] = useAdminFlash();
  const load = () => api.get<WorkflowData>(`/api/admin/workflows?${query(sel.trackers, sel.roles, sel.used)}`)
    .then((r) => { setD(r); setChanges({}); }).catch((e) => push('error', errorText(e)));
  useEffect(() => { load(); }, []);

  if (!d) return <AdminShell crumbs={[crumb]} flash={flash}><Spinner /></AdminShell>;
  const editing = sel.trackers.length > 0 && sel.roles.length > 0;
  const combos = sel.trackers.length * sel.roles.length;
  const statuses = d.statusIds.map((id) => d.statuses.find((s) => s.id === id)).filter((s): s is IssueStatus => !!s);
  const kindOf = (r: Rule) => (r.author ? 'author' : r.assignee ? 'assignee' : 'always');
  const state = (old: number, nw: number, kind: string): Tri => {
    const k = `${old}:${nw}:${kind}`;
    if (k in changes) return changes[k];
    const n = (d.transitions ?? []).filter((r) => r.oldStatusId === old && r.newStatusId === nw && kindOf(r) === kind).length;
    return n === 0 ? false : n >= combos ? true : 'mixed';
  };
  const save = () => {
    setSaving(true);
    const transitions: Record<string, Record<string, Record<string, string>>> = {};
    Object.entries(changes).forEach(([k, v]) => {
      const [old, nw, kind] = k.split(':');
      ((transitions[old] ??= {})[nw] ??= {})[kind] = v ? '1' : '0';
    });
    api.put('/api/admin/workflows', { tracker_id: sel.trackers, role_id: sel.roles, transitions })
      .then(() => { push('success', t('common.saved')); load(); }).catch((e) => push('error', errorText(e))).finally(() => setSaving(false));
  };

  const matrix = (kind: string) => {
    const rows: { id: number; name: string }[] = kind === 'always' ? [{ id: 0, name: t('admin.newIssue') }, ...statuses] : statuses;
    return (
      <div style={{ overflowX: 'auto' }}>
        <table className="ttkt-matrix">
          <thead>
            <tr>
              <th>{t('admin.currentStatus')}</th>
              {statuses.map((s) => <th key={s.id}>{s.name}</th>)}
            </tr>
          </thead>
          <tbody>
            {rows.map((o) => (
              <tr key={o.id}>
                <td>
                  <Link onFollow={() => {
                    const all = statuses.every((s) => s.id === o.id || state(o.id, s.id, kind) === true);
                    const next = { ...changes };
                    statuses.forEach((s) => { if (s.id !== o.id) next[`${o.id}:${s.id}:${kind}`] = !all; });
                    setChanges(next);
                  }}>{o.name}</Link>
                </td>
                {statuses.map((s) => {
                  const v = state(o.id, s.id, kind);
                  return (
                    <td key={s.id} className="ttkt-matrix-cell">
                      {s.id === o.id ? null : (
                        <Checkbox checked={v === true} indeterminate={v === 'mixed'} ariaLabel={`${o.name} → ${s.name}`}
                          onChange={(e) => setChanges({ ...changes, [`${o.id}:${s.id}:${kind}`]: e.detail.checked })} />
                      )}
                    </td>
                  );
                })}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    );
  };

  return (
    <AdminShell crumbs={[crumb]} flash={flash}>
      <ContentLayout header={<Header variant="h1">{t('admin.workflows')}</Header>}>
        <SpaceBetween size="l">
          <Tabs active="/workflows" />
          <Selector d={d} path="/workflows" />
          {editing ? (
            <>
              <Container header={<Header variant="h2" description={t('admin.transitionsAlways')}>{t('admin.workflowTransitions')}</Header>}>{matrix('always')}</Container>
              <Container header={<Header variant="h2">{t('admin.transitionsAuthor')}</Header>}>{matrix('author')}</Container>
              <Container header={<Header variant="h2">{t('admin.transitionsAssignee')}</Header>}>{matrix('assignee')}</Container>
              <Box><Button variant="primary" loading={saving} disabled={boot.readOnly} onClick={save}>{t('common.save')}</Button></Box>
            </>
          ) : (
            <Summary d={d} />
          )}
        </SpaceBetween>
      </ContentLayout>
    </AdminShell>
  );
}

/** The number of transitions by role and tracker (Redmine: /workflows). */
function Summary({ d }: { d: WorkflowData }) {
  return (
    <Container header={<Header variant="h2">{t('admin.workflowSummary')}</Header>}>
      <div style={{ overflowX: 'auto' }}>
        <table className="ttkt-matrix">
          <thead>
            <tr>
              <th />
              {d.trackers.map((x) => <th key={x.id}>{x.name}</th>)}
            </tr>
          </thead>
          <tbody>
            {d.roles.map((r) => (
              <tr key={r.id}>
                <td>{roleName(r)}</td>
                {d.trackers.map((x) => {
                  const n = d.counts?.[`${x.id}:${r.id}`] ?? 0;
                  return (
                    <td key={x.id} className="ttkt-matrix-cell">
                      <Link href={url(`/workflows?${query([String(x.id)], [String(r.id)], true)}`)}>{n > 0 ? String(n) : '-'}</Link>
                    </td>
                  );
                })}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </Container>
  );
}

/** Field permissions by status (Redmine: /workflows/permissions). */
export function WorkflowPermissionsPage() {
  const sel = selection();
  const [d, setD] = useState<WorkflowData | null>(null);
  const [changes, setChanges] = useState<Record<string, string>>({});
  const [saving, setSaving] = useState(false);
  const [flash, push] = useAdminFlash();
  const load = () => api.get<WorkflowData>(`/api/admin/workflows/permissions?${query(sel.trackers, sel.roles, sel.used)}`)
    .then((r) => { setD(r); setChanges({}); }).catch((e) => push('error', errorText(e)));
  useEffect(() => { load(); }, []);

  if (!d) return <AdminShell crumbs={[crumb]} flash={flash}><Spinner /></AdminShell>;
  const editing = sel.trackers.length > 0 && sel.roles.length > 0;
  const combos = sel.trackers.length * sel.roles.length;
  const statuses = d.statusIds.map((id) => d.statuses.find((s) => s.id === id)).filter((s): s is IssueStatus => !!s);
  const fields = [...(d.coreFields ?? []).map((f) => ({ key: f, name: coreFieldLabel(f) })),
    ...(d.customFields ?? []).map((c) => ({ key: String(c.id), name: c.name }))];
  const value = (status: number, field: string): string => {
    const k = `${status}:${field}`;
    if (k in changes) return changes[k];
    const rules = d.rules?.[String(status)]?.[field] ?? [];
    if (rules.length === 0) return '';
    return rules.length >= combos && rules.every((r) => r === rules[0]) ? rules[0] : 'no_change';
  };
  const options = [opt('', ''), opt('readonly', t('admin.readonly')), opt('required', t('admin.required'))];
  const save = () => {
    setSaving(true);
    const permissions: Record<string, Record<string, string>> = {};
    Object.entries(changes).forEach(([k, v]) => {
      const i = k.indexOf(':');
      if (v !== 'no_change') (permissions[k.substring(0, i)] ??= {})[k.substring(i + 1)] = v;
    });
    api.put('/api/admin/workflows/permissions', { tracker_id: sel.trackers, role_id: sel.roles, permissions })
      .then(() => { push('success', t('common.saved')); load(); }).catch((e) => push('error', errorText(e))).finally(() => setSaving(false));
  };
  return (
    <AdminShell crumbs={[crumb, { text: t('admin.workflowFields'), href: '/workflows/permissions' }]} flash={flash}>
      <ContentLayout header={<Header variant="h1">{t('admin.workflows')}</Header>}>
        <SpaceBetween size="l">
          <Tabs active="/workflows/permissions" />
          <Selector d={d} path="/workflows/permissions" />
          {editing && (
            <>
              <Container disableContentPaddings>
                <div style={{ overflowX: 'auto' }}>
                  <table className="ttkt-matrix">
                    <thead>
                      <tr>
                        <th />
                        {statuses.map((s) => <th key={s.id}>{s.name}</th>)}
                      </tr>
                    </thead>
                    <tbody>
                      {fields.map((f) => (
                        <tr key={f.key}>
                          <td>{f.name}</td>
                          {statuses.map((s) => {
                            const v = value(s.id, f.key);
                            const opts = v === 'no_change' ? [opt('no_change', t('admin.noChange')), ...options] : options;
                            return (
                              <td key={s.id}>
                                <Select options={opts} selectedOption={opts.find((o) => o.value === v) ?? opts[0]} ariaLabel={`${f.name} ${s.name}`}
                                  onChange={(e) => setChanges({ ...changes, [`${s.id}:${f.key}`]: e.detail.selectedOption.value ?? '' })} />
                              </td>
                            );
                          })}
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </Container>
              <Box><Button variant="primary" loading={saving} disabled={boot.readOnly} onClick={save}>{t('common.save')}</Button></Box>
            </>
          )}
        </SpaceBetween>
      </ContentLayout>
    </AdminShell>
  );
}

/** Copies the workflow of a tracker and/or role to others (Redmine: /workflows/copy). */
export function WorkflowCopyPage() {
  const [d, setD] = useState<WorkflowData | null>(null);
  const [src, setSrc] = useState({ tracker: '', role: '' });
  const [targets, setTargets] = useState<{ trackers: string[]; roles: string[] }>({ trackers: [], roles: [] });
  const [saving, setSaving] = useState(false);
  const [flash, push] = useAdminFlash();
  const { errors, setErrors, fail } = useErrors(push);
  useEffect(() => { api.get<WorkflowData>('/api/admin/workflows').then(setD).catch((e) => push('error', errorText(e))); }, []);

  if (!d) return <AdminShell crumbs={[crumb]} flash={flash}><Spinner /></AdminShell>;
  const to = d.trackers.map((x) => opt(x.id, x.name ?? ''));
  const ro = d.roles.map((x) => opt(x.id, roleName(x)));
  const any = opt('', t('admin.any'));
  const copy = () => {
    setSaving(true);
    setErrors({});
    api.post('/api/admin/workflows/copy', { source_tracker_id: src.tracker, source_role_id: src.role,
      target_tracker_ids: targets.trackers, target_role_ids: targets.roles })
      .then(() => push('success', t('admin.workflowCopied'))).catch(fail).finally(() => setSaving(false));
  };
  return (
    <AdminShell crumbs={[crumb, { text: t('admin.workflowCopy'), href: '/workflows/copy' }]} flash={flash}>
      <ContentLayout header={<Header variant="h1">{t('admin.workflows')}</Header>}>
        <SpaceBetween size="l">
          <Tabs active="/workflows/copy" />
          <ErrorSummary errors={errors} />
          <ColumnLayout columns={2}>
            <Container header={<Header variant="h2">{t('admin.copySource')}</Header>}>
              <SpaceBetween size="m">
                <FormField label={label('tracker_id')}>
                  <Select options={[any, ...to]} selectedOption={[any, ...to].find((o) => o.value === src.tracker) ?? any}
                    onChange={(e) => setSrc({ ...src, tracker: e.detail.selectedOption.value ?? '' })} />
                </FormField>
                <FormField label={label('role_id')}>
                  <Select options={[any, ...ro]} selectedOption={[any, ...ro].find((o) => o.value === src.role) ?? any}
                    onChange={(e) => setSrc({ ...src, role: e.detail.selectedOption.value ?? '' })} />
                </FormField>
              </SpaceBetween>
            </Container>
            <Container header={<Header variant="h2">{t('admin.copyTarget')}</Header>}>
              <SpaceBetween size="m">
                <FormField label={label('tracker_ids')}>
                  <Multiselect options={to} selectedOptions={to.filter((o) => targets.trackers.includes(o.value))}
                    onChange={(e) => setTargets({ ...targets, trackers: e.detail.selectedOptions.map((o) => o.value ?? '') })} />
                </FormField>
                <FormField label={label('role_ids')}>
                  <Multiselect options={ro} selectedOptions={ro.filter((o) => targets.roles.includes(o.value))}
                    onChange={(e) => setTargets({ ...targets, roles: e.detail.selectedOptions.map((o) => o.value ?? '') })} />
                </FormField>
              </SpaceBetween>
            </Container>
          </ColumnLayout>
          <Box><Button variant="primary" loading={saving} disabled={boot.readOnly} onClick={copy}>{t('admin.copy')}</Button></Box>
        </SpaceBetween>
      </ContentLayout>
    </AdminShell>
  );
}
