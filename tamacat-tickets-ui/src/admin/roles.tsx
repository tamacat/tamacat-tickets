import { Fragment, useEffect, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import ColumnLayout from '@cloudscape-design/components/column-layout';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Link from '@cloudscape-design/components/link';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import Table from '@cloudscape-design/components/table';

import { api, ApiError, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import {
  AdminShell, ErrorSummary, IdChecks, MoveButtons, confirmDelete, flag, flashNext, go, label, msg, opt, useAdminFlash, useErrors, useSudo,
} from './common';

export interface Role {
  id: number;
  name: string | null;
  position: number | null;
  assignable: boolean | null;
  builtin: number;
  permissions: string[];
  issuesVisibility: string;
  usersVisibility: string;
  timeEntriesVisibility: string;
  allRolesManaged: boolean;
  permissionsAllTrackers: Record<string, string>;
  permissionsTrackerIds: Record<string, string[]>;
  defaultTimeEntryActivityId: number | null;
  managedRoleIds: number[];
}

interface Permission {
  name: string;
  module: string | null;
}

/** Permissions limited by tracker (Redmine's role form). */
const TRACKER_PERMISSIONS = ['view_issues', 'add_issues', 'edit_issues', 'add_issue_notes', 'delete_issues'];

const crumb = { text: t('admin.roles'), href: '/roles' };

/** Label of a permission (its name when there is no message). */
export function permissionLabel(name: string): string {
  const key = `perm.${name}`;
  return boot.messages[key] ?? name.replace(/_/g, ' ').replace(/^./, (c) => c.toUpperCase());
}

/** Label of a project module (none: the project itself). */
export function moduleLabel(module: string | null): string {
  return module ? t(`module.${module}`) : t('admin.moduleProject');
}

function byModule(perms: Permission[]): [string | null, Permission[]][] {
  const m = new Map<string | null, Permission[]>();
  perms.forEach((p) => m.set(p.module, [...(m.get(p.module) ?? []), p]));
  return [...m.entries()];
}

export function roleName(r: { name: string | null; builtin: number }): string {
  return r.builtin === 1 ? t('admin.roleNonMember') : r.builtin === 2 ? t('admin.roleAnonymous') : r.name ?? '';
}

/** Roles (Redmine: /roles). */
export function RolesPage() {
  const [roles, setRoles] = useState<Role[] | null>(null);
  const [flash, push] = useAdminFlash();
  const failed = (e: unknown) => push('error', e instanceof ApiError && e.fields.base ? msg(e.fields.base) : errorText(e));
  const { withSudo, modal } = useSudo(failed);
  const load = () => api.get<{ roles: Role[] }>('/api/admin/roles').then((r) => setRoles(r.roles)).catch(failed);
  useEffect(() => { load(); }, []);

  const custom = (roles ?? []).filter((r) => r.builtin === 0);
  const move = (r: Role, position: number) =>
    withSudo((pw) => api.put(`/api/admin/roles/${r.id}`, { password: pw ?? null, role: { position } }).then(load)).catch(failed);
  const remove = (r: Role) => {
    if (!confirmDelete()) return;
    withSudo((pw) => api.del(`/api/admin/roles/${r.id}`, { password: pw ?? null }).then(() => { push('success', t('admin.deleted')); load(); }))
      .catch(failed);
  };
  return (
    <AdminShell crumbs={[crumb]} flash={flash} contentType="table">
      <Table loading={!roles} items={roles ?? []} variant="full-page"
        header={
          <Header variant="awsui-h1-sticky" counter={`(${roles?.length ?? 0})`}
            actions={
              <SpaceBetween direction="horizontal" size="xs">
                <Button href={url('/roles/permissions')}>{t('admin.permissionsReport')}</Button>
                <Button variant="primary" href={url('/roles/new')} disabled={boot.readOnly}>{t('admin.roleNew')}</Button>
              </SpaceBetween>
            }>
            {t('admin.roles')}
          </Header>
        }
        columnDefinitions={[
          { id: 'name', header: label('name'), cell: (r) => (r.builtin ? <i><Link href={url(`/roles/${r.id}/edit`)}>{roleName(r)}</Link></i>
            : <Link href={url(`/roles/${r.id}/edit`)}>{roleName(r)}</Link>) },
          { id: 'sort', header: t('admin.sort'), cell: (r) => (r.builtin ? null
            : <MoveButtons position={custom.indexOf(r) + 1} count={custom.length} onMove={(p) => move(r, p)} />) },
          { id: 'actions', header: '', cell: (r) => (
            <SpaceBetween direction="horizontal" size="xs">
              {r.builtin === 0 && <Button variant="inline-link" href={url(`/roles/new?copy=${r.id}`)} disabled={boot.readOnly}>{t('admin.copy')}</Button>}
              {r.builtin === 0 && <Button variant="inline-link" disabled={boot.readOnly} onClick={() => remove(r)}>{t('common.delete')}</Button>}
            </SpaceBetween>
          ) },
        ]}
      />
      {modal}
    </AdminShell>
  );
}

interface RoleForm {
  role: Role;
  roles: Role[];
  permissions: Permission[];
  trackers: { id: number; name: string }[];
  activities: { id: number; name: string; active: boolean }[];
  issuesVisibility: string[];
  usersVisibility: string[];
  timeEntriesVisibility: string[];
}

/** New / edit role ({@code /roles/new?copy=id}). */
export function RoleFormPage({ id }: { id: number | null }) {
  const [d, setD] = useState<RoleForm | null>(null);
  const [copyWorkflow, setCopyWorkflow] = useState('');
  const [saving, setSaving] = useState(false);
  const [flash, push] = useAdminFlash();
  const { errors, setErrors, fail, err } = useErrors(push);
  const { withSudo, modal } = useSudo(fail);

  useEffect(() => {
    const copy = new URLSearchParams(window.location.search).get('copy');
    api.get<RoleForm>(id == null ? `/api/admin/roles/new${copy ? `?copy=${encodeURIComponent(copy)}` : ''}` : `/api/admin/roles/${id}`)
      .then((r) => { setD(r); if (copy) setCopyWorkflow(copy); }).catch((e) => push('error', errorText(e)));
  }, []);

  if (!d) return <AdminShell crumbs={[crumb]} flash={flash}><Spinner /></AdminShell>;
  const r = d.role;
  const set = (patch: Partial<Role>) => setD({ ...d, role: { ...r, ...patch } });
  const has = (p: string) => r.permissions.includes(p);
  const toggle = (p: string, on: boolean) => set({ permissions: on ? [...r.permissions, p] : r.permissions.filter((x) => x !== p) });
  const allTrackers = (p: string) => r.permissionsAllTrackers[p] !== '0';
  const trackerIds = (p: string) => (r.permissionsTrackerIds[p] ?? []).map(Number);

  const save = () => {
    setSaving(true);
    setErrors({});
    const tp = TRACKER_PERMISSIONS;
    const role = {
      ...(r.builtin === 0 ? { name: r.name ?? '', assignable: flag(r.assignable), all_roles_managed: flag(r.allRolesManaged),
        managed_role_ids: ['', ...r.managedRoleIds.map(String)] } : {}),
      issues_visibility: r.issuesVisibility,
      ...(r.builtin !== 2 ? { users_visibility: r.usersVisibility } : {}),
      time_entries_visibility: r.timeEntriesVisibility,
      default_time_entry_activity_id: r.defaultTimeEntryActivityId == null ? '' : String(r.defaultTimeEntryActivityId),
      permissions: ['', ...r.permissions],
      permissions_all_trackers: Object.fromEntries(tp.map((p) => [p, allTrackers(p) ? '1' : '0'])),
      permissions_tracker_ids: Object.fromEntries(tp.map((p) => [p, ['', ...trackerIds(p).map(String)]])),
    };
    withSudo((pw) => {
      const body = { password: pw ?? null, role, ...(id == null && copyWorkflow ? { copy_workflow_from: copyWorkflow } : {}) };
      return (id == null ? api.post('/api/admin/roles', body) : api.put(`/api/admin/roles/${id}`, body))
        .then(() => { flashNext(t(id == null ? 'admin.created' : 'common.saved')); go('/roles'); });
    }).catch(fail).finally(() => setSaving(false));
  };

  const visibility = (kind: string, values: string[]) => values.map((v) => opt(v, t(`admin.${kind}.${v}`)));
  const issuesVis = visibility('issuesVisibility', d.issuesVisibility);
  const usersVis = visibility('usersVisibility', d.usersVisibility);
  const timeVis = visibility('timeEntriesVisibility', d.timeEntriesVisibility);
  const activities = [opt('', ''), ...d.activities.filter((a) => a.active).map((a) => opt(a.id, a.name))];
  const copyOptions = [opt('', ''), ...d.roles.map((x) => opt(x.id, roleName(x)))];
  const title = id == null ? t('admin.roleNew') : roleName(r);
  return (
    <AdminShell crumbs={[crumb, { text: title, href: '#' }]} flash={flash} contentType="form">
      <ContentLayout header={<Header variant="h1">{title}</Header>}>
        <Form actions={
          <SpaceBetween direction="horizontal" size="xs">
            <Button variant="link" href={url('/roles')}>{t('common.cancel')}</Button>
            <Button variant="primary" loading={saving} disabled={boot.readOnly} onClick={save}>{t(id == null ? 'admin.create' : 'common.save')}</Button>
          </SpaceBetween>
        }>
          <SpaceBetween size="m">
            <ErrorSummary errors={errors} />
            <Container>
              <ColumnLayout columns={2}>
                <SpaceBetween size="m">
                  {r.builtin === 0 && (
                    <FormField label={label('name')} errorText={err('name')}>
                      <Input value={r.name ?? ''} onChange={(e) => set({ name: e.detail.value })} />
                    </FormField>
                  )}
                  {r.builtin === 0 && (
                    <Checkbox checked={!!r.assignable} onChange={(e) => set({ assignable: e.detail.checked })}>{label('assignable')}</Checkbox>
                  )}
                  <FormField label={label('issues_visibility')} errorText={err('issues_visibility')}>
                    <Select options={issuesVis} selectedOption={issuesVis.find((o) => o.value === r.issuesVisibility) ?? null}
                      onChange={(e) => set({ issuesVisibility: e.detail.selectedOption.value ?? '' })} />
                  </FormField>
                  {r.builtin !== 2 && (
                    <FormField label={label('users_visibility')} errorText={err('users_visibility')}>
                      <Select options={usersVis} selectedOption={usersVis.find((o) => o.value === r.usersVisibility) ?? null}
                        onChange={(e) => set({ usersVisibility: e.detail.selectedOption.value ?? '' })} />
                    </FormField>
                  )}
                  <FormField label={label('time_entries_visibility')} errorText={err('time_entries_visibility')}>
                    <Select options={timeVis} selectedOption={timeVis.find((o) => o.value === r.timeEntriesVisibility) ?? null}
                      onChange={(e) => set({ timeEntriesVisibility: e.detail.selectedOption.value ?? '' })} />
                  </FormField>
                  <FormField label={label('default_time_entry_activity_id')}>
                    <Select options={activities} selectedOption={activities.find((o) => o.value === String(r.defaultTimeEntryActivityId ?? '')) ?? activities[0]}
                      onChange={(e) => set({ defaultTimeEntryActivityId: e.detail.selectedOption.value ? Number(e.detail.selectedOption.value) : null })} />
                  </FormField>
                  {id == null && (
                    <FormField label={t('admin.copyWorkflowFrom')}>
                      <Select options={copyOptions} selectedOption={copyOptions.find((o) => o.value === copyWorkflow) ?? copyOptions[0]}
                        onChange={(e) => setCopyWorkflow(e.detail.selectedOption.value ?? '')} />
                    </FormField>
                  )}
                </SpaceBetween>
                {r.builtin === 0 && (
                  <FormField label={t('admin.managedRoles')}>
                    <SpaceBetween size="xs">
                      <Checkbox checked={r.allRolesManaged} onChange={(e) => set({ allRolesManaged: e.detail.checked })}>{t('admin.allRoles')}</Checkbox>
                      <IdChecks items={d.roles.filter((x) => x.builtin === 0).map((x) => ({ id: x.id, name: x.name ?? '' }))} value={r.managedRoleIds}
                        disabled={r.allRolesManaged} onChange={(v) => set({ managedRoleIds: v })} />
                    </SpaceBetween>
                  </FormField>
                )}
              </ColumnLayout>
            </Container>
            <Container header={<Header variant="h2">{t('admin.permissions')}</Header>}>
              <SpaceBetween size="m">
                {byModule(d.permissions).map(([module, perms]) => (
                  <FormField key={module ?? '-'} label={moduleLabel(module)}>
                    <ColumnLayout columns={3}>
                      {perms.map((p) => (
                        <Checkbox key={p.name} checked={has(p.name)} onChange={(e) => toggle(p.name, e.detail.checked)}>{permissionLabel(p.name)}</Checkbox>
                      ))}
                    </ColumnLayout>
                  </FormField>
                ))}
              </SpaceBetween>
            </Container>
            {TRACKER_PERMISSIONS.some(has) && (
              <Container header={<Header variant="h2">{t('admin.trackerPermissions')}</Header>}>
                <Table items={d.trackers} variant="embedded"
                  columnDefinitions={[
                    { id: 'tracker', header: '', cell: (x: { id: number; name: string }) => x.name },
                    ...TRACKER_PERMISSIONS.filter(has).map((p) => ({
                      id: p, header: permissionLabel(p),
                      cell: (x: { id: number }) => (
                        <Checkbox checked={allTrackers(p) || trackerIds(p).includes(x.id)} disabled={allTrackers(p)}
                          onChange={(e) => set({ permissionsTrackerIds: { ...r.permissionsTrackerIds,
                            [p]: (e.detail.checked ? [...trackerIds(p), x.id] : trackerIds(p).filter((v) => v !== x.id)).map(String) } })} />
                      ),
                    })),
                  ]}
                  footer={
                    <SpaceBetween direction="horizontal" size="l">
                      {TRACKER_PERMISSIONS.filter(has).map((p) => (
                        <Checkbox key={p} checked={allTrackers(p)}
                          onChange={(e) => set({ permissionsAllTrackers: { ...r.permissionsAllTrackers, [p]: e.detail.checked ? '1' : '0' } })}>
                          {permissionLabel(p)}: {t('admin.allTrackers')}
                        </Checkbox>
                      ))}
                    </SpaceBetween>
                  }
                />
              </Container>
            )}
          </SpaceBetween>
        </Form>
      </ContentLayout>
      {modal}
    </AdminShell>
  );
}

/** Permissions of all roles as a table (Redmine: /roles/permissions). */
export function RolePermissionsPage() {
  const [d, setD] = useState<{ roles: Role[]; permissions: Permission[]; setable: Record<string, string[]> } | null>(null);
  const [perms, setPerms] = useState<Record<number, string[]>>({});
  const [saving, setSaving] = useState(false);
  const [flash, push] = useAdminFlash();
  const load = () => api.get<NonNullable<typeof d>>('/api/admin/roles/permissions').then((r) => {
    setD(r);
    setPerms(Object.fromEntries(r.roles.map((x) => [x.id, x.permissions])));
  }).catch((e) => push('error', errorText(e)));
  useEffect(() => { load(); }, []);

  if (!d) return <AdminShell crumbs={[crumb]} flash={flash}><Spinner /></AdminShell>;
  const save = () => {
    setSaving(true);
    const permissions = Object.fromEntries(d.roles.map((x) => [String(x.id), ['', ...(perms[x.id] ?? [])]]));
    api.put('/api/admin/roles/permissions', { permissions }).then(() => { push('success', t('common.saved')); load(); })
      .catch((e) => push('error', errorText(e))).finally(() => setSaving(false));
  };
  return (
    <AdminShell crumbs={[crumb, { text: t('admin.permissionsReport'), href: '/roles/permissions' }]} flash={flash}>
      <ContentLayout header={<Header variant="h1" actions={<Button variant="primary" loading={saving} disabled={boot.readOnly} onClick={save}>{t('common.save')}</Button>}>
        {t('admin.permissionsReport')}</Header>}>
        <Container disableContentPaddings>
          <div style={{ overflowX: 'auto' }}>
            <table className="ttkt-matrix">
              <thead>
                <tr>
                  <th />
                  {d.roles.map((x) => <th key={x.id}>{roleName(x)}</th>)}
                </tr>
              </thead>
              <tbody>
                {byModule(d.permissions).map(([module, ps]) => (
                  <Fragment key={module ?? '-'}>
                    <tr><th colSpan={d.roles.length + 1} className="ttkt-matrix-group">{moduleLabel(module)}</th></tr>
                    {ps.map((p) => (
                      <tr key={p.name}>
                        <td>{permissionLabel(p.name)}</td>
                        {d.roles.map((x) => (
                          <td key={x.id} className="ttkt-matrix-cell">
                            {(d.setable[String(x.id)] ?? []).includes(p.name) ? (
                              <Checkbox checked={(perms[x.id] ?? []).includes(p.name)} ariaLabel={`${roleName(x)} ${p.name}`}
                                onChange={(e) => setPerms({ ...perms, [x.id]: e.detail.checked ? [...(perms[x.id] ?? []), p.name]
                                  : (perms[x.id] ?? []).filter((v) => v !== p.name) })} />
                            ) : <Box color="text-status-inactive">-</Box>}
                          </td>
                        ))}
                      </tr>
                    ))}
                  </Fragment>
                ))}
              </tbody>
            </table>
          </div>
        </Container>
      </ContentLayout>
    </AdminShell>
  );
}
