import { useEffect, useState } from 'react';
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
import Textarea from '@cloudscape-design/components/textarea';

import { api, ApiError, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { AdminShell, ErrorSummary, IdChecks, MoveButtons, confirmDelete, flag, flashNext, go, label, msg, opt, useAdminFlash, useErrors } from './common';
import type { IssueStatus } from './statuses';

export interface Tracker {
  id: number;
  name: string | null;
  description: string | null;
  position: number;
  isInRoadmap: boolean;
  defaultStatusId: number | null;
  privateByDefault: boolean;
  disabledCoreFields: string[];
}

interface CustomFieldRef {
  id: number;
  name: string;
  isForAll: boolean;
}

export interface ProjectRef {
  id: number;
  name: string;
  identifier: string;
  status: number;
  depth: number;
}

interface Detail {
  tracker: Tracker;
  customFieldIds: number[];
  projectIds: number[];
  statuses: IssueStatus[];
  projects: ProjectRef[];
  trackers: Tracker[];
  coreFields: string[];
  customFields: CustomFieldRef[];
}

const crumb = { text: t('admin.trackers'), href: '/trackers' };

/** Text of a standard issue field ("assigned_to_id" → its label). */
export function coreFieldLabel(f: string): string {
  return t(`admin.field.${f}`);
}

/** Trackers (Redmine: /trackers). */
export function TrackersPage() {
  const [items, setItems] = useState<Tracker[] | null>(null);
  const [statuses, setStatuses] = useState<IssueStatus[]>([]);
  const [flash, push] = useAdminFlash();
  const load = () => api.get<{ trackers: Tracker[] }>('/api/admin/trackers').then((r) => setItems(r.trackers)).catch((e) => push('error', errorText(e)));
  useEffect(() => {
    load();
    api.get<{ statuses: IssueStatus[] }>('/api/admin/issue_statuses').then((r) => setStatuses(r.statuses)).catch(() => undefined);
  }, []);

  const move = (tr: Tracker, position: number) =>
    api.put(`/api/admin/trackers/${tr.id}`, { tracker: { position } }).then(load).catch((e) => push('error', errorText(e)));
  const remove = (tr: Tracker) => {
    if (!confirmDelete()) return;
    api.del(`/api/admin/trackers/${tr.id}`).then(() => { push('success', t('admin.deleted')); load(); })
      .catch((e) => push('error', e instanceof ApiError && e.fields.base ? msg(e.fields.base) : errorText(e)));
  };
  const list = items ?? [];
  return (
    <AdminShell crumbs={[crumb]} flash={flash} contentType="table">
      <Table loading={!items} items={list} variant="full-page"
        header={
          <Header variant="awsui-h1-sticky" counter={`(${list.length})`}
            actions={
              <SpaceBetween direction="horizontal" size="xs">
                <Button href={url('/trackers/fields')}>{t('admin.fieldsSummary')}</Button>
                <Button variant="primary" href={url('/trackers/new')} disabled={boot.readOnly}>{t('admin.trackerNew')}</Button>
              </SpaceBetween>
            }>
            {t('admin.trackers')}
          </Header>
        }
        columnDefinitions={[
          { id: 'name', header: label('name'), cell: (x) => <Link href={url(`/trackers/${x.id}/edit`)}>{x.name}</Link> },
          { id: 'status', header: label('default_status_id'), cell: (x) => statuses.find((s) => s.id === x.defaultStatusId)?.name ?? '' },
          { id: 'description', header: label('description'), cell: (x) => x.description ?? '' },
          { id: 'sort', header: t('admin.sort'), cell: (x) => <MoveButtons position={x.position} count={list.length} onMove={(p) => move(x, p)} /> },
          { id: 'actions', header: '', cell: (x) => <Button variant="inline-link" disabled={boot.readOnly} onClick={() => remove(x)}>{t('common.delete')}</Button> },
        ]}
      />
    </AdminShell>
  );
}

/** New / edit tracker ({@code /trackers/new?copy=id}). */
export function TrackerFormPage({ id }: { id: number | null }) {
  const [d, setD] = useState<Detail | null>(null);
  const [enabled, setEnabled] = useState<string[]>([]);
  const [copyWorkflow, setCopyWorkflow] = useState('');
  const [saving, setSaving] = useState(false);
  const [flash, push] = useAdminFlash();
  const { errors, setErrors, fail, err } = useErrors(push);

  useEffect(() => {
    const copy = new URLSearchParams(window.location.search).get('copy');
    api.get<Detail>(id == null ? `/api/admin/trackers/new${copy ? `?copy=${encodeURIComponent(copy)}` : ''}` : `/api/admin/trackers/${id}`)
      .then((r) => {
        setD(r);
        setEnabled(r.coreFields.filter((f) => !r.tracker.disabledCoreFields.includes(f)));
        if (copy) setCopyWorkflow(copy);
      })
      .catch((e) => push('error', errorText(e)));
  }, []);

  if (!d) return <AdminShell crumbs={[crumb]} flash={flash}><Spinner /></AdminShell>;
  const tr = d.tracker;
  const set = (patch: Partial<Tracker>) => setD({ ...d, tracker: { ...tr, ...patch } });
  const statusOptions = d.statuses.map((s) => opt(s.id, s.name));
  const save = () => {
    setSaving(true);
    setErrors({});
    const body = {
      tracker: {
        name: tr.name ?? '', default_status_id: tr.defaultStatusId == null ? '' : String(tr.defaultStatusId), description: tr.description ?? '',
        is_in_roadmap: flag(tr.isInRoadmap), private_by_default: flag(tr.privateByDefault), core_fields: ['', ...enabled],
        custom_field_ids: ['', ...d.customFieldIds.map(String)], project_ids: ['', ...d.projectIds.map(String)],
      },
      ...(id == null && copyWorkflow ? { copy_workflow_from: copyWorkflow } : {}),
    };
    (id == null ? api.post('/api/admin/trackers', body) : api.put(`/api/admin/trackers/${id}`, body))
      .then(() => { flashNext(t(id == null ? 'admin.created' : 'common.saved')); go('/trackers'); })
      .catch(fail).finally(() => setSaving(false));
  };
  const title = id == null ? t('admin.trackerNew') : tr.name ?? '';
  const copyOptions = [opt('', ''), ...d.trackers.map((x) => opt(x.id, x.name ?? ''))];
  return (
    <AdminShell crumbs={[crumb, { text: title, href: '#' }]} flash={flash} contentType="form">
      <ContentLayout header={<Header variant="h1">{title}</Header>}>
        <Form actions={
          <SpaceBetween direction="horizontal" size="xs">
            <Button variant="link" href={url('/trackers')}>{t('common.cancel')}</Button>
            <Button variant="primary" loading={saving} disabled={boot.readOnly} onClick={save}>{t(id == null ? 'admin.create' : 'common.save')}</Button>
          </SpaceBetween>
        }>
          <SpaceBetween size="m">
            <ErrorSummary errors={errors} />
            <Container>
              <ColumnLayout columns={2}>
                <SpaceBetween size="m">
                  <FormField label={label('name')} errorText={err('name')}>
                    <Input value={tr.name ?? ''} onChange={(e) => set({ name: e.detail.value })} />
                  </FormField>
                  <FormField label={label('default_status_id')} errorText={err('default_status_id', 'default_status')}>
                    <Select options={statusOptions} selectedOption={statusOptions.find((o) => o.value === String(tr.defaultStatusId)) ?? null}
                      onChange={(e) => set({ defaultStatusId: Number(e.detail.selectedOption.value) })} />
                  </FormField>
                  <FormField label={label('description')} errorText={err('description')}>
                    <Textarea value={tr.description ?? ''} onChange={(e) => set({ description: e.detail.value })} />
                  </FormField>
                  <Checkbox checked={tr.isInRoadmap} onChange={(e) => set({ isInRoadmap: e.detail.checked })}>{label('is_in_roadmap')}</Checkbox>
                  <Checkbox checked={tr.privateByDefault} onChange={(e) => set({ privateByDefault: e.detail.checked })}>{label('private_by_default')}</Checkbox>
                  <FormField label={t('admin.standardFields')}>
                    <SpaceBetween size="xxs">
                      {d.coreFields.map((f) => (
                        <Checkbox key={f} checked={enabled.includes(f)}
                          onChange={(e) => setEnabled(e.detail.checked ? [...enabled, f] : enabled.filter((x) => x !== f))}>
                          {coreFieldLabel(f)}
                        </Checkbox>
                      ))}
                    </SpaceBetween>
                  </FormField>
                  <FormField label={t('admin.customFields')}>
                    <IdChecks items={d.customFields} value={d.customFieldIds} onChange={(v) => setD({ ...d, customFieldIds: v })} />
                  </FormField>
                  {id == null && (
                    <FormField label={t('admin.copyWorkflowFrom')}>
                      <Select options={copyOptions} selectedOption={copyOptions.find((o) => o.value === copyWorkflow) ?? copyOptions[0]}
                        onChange={(e) => setCopyWorkflow(e.detail.selectedOption.value ?? '')} />
                    </FormField>
                  )}
                </SpaceBetween>
                <FormField label={t('admin.projects')}>
                  <IdChecks items={d.projects} value={d.projectIds} onChange={(v) => setD({ ...d, projectIds: v })} />
                </FormField>
              </ColumnLayout>
            </Container>
          </SpaceBetween>
        </Form>
      </ContentLayout>
    </AdminShell>
  );
}

/** Fields of the trackers as a table (Redmine: /trackers/fields). */
export function TrackerFieldsPage() {
  const [d, setD] = useState<{ trackers: Tracker[]; coreFields: string[]; customFields: CustomFieldRef[]; customFieldIds: Record<string, number[]> } | null>(null);
  const [core, setCore] = useState<Record<number, string[]>>({});
  const [cfs, setCfs] = useState<Record<number, number[]>>({});
  const [saving, setSaving] = useState(false);
  const [flash, push] = useAdminFlash();
  const load = () => api.get<NonNullable<typeof d>>('/api/admin/trackers/fields').then((r) => {
    setD(r);
    setCore(Object.fromEntries(r.trackers.map((x) => [x.id, r.coreFields.filter((f) => !x.disabledCoreFields.includes(f))])));
    setCfs(Object.fromEntries(r.trackers.map((x) => [x.id, r.customFieldIds[String(x.id)] ?? []])));
  }).catch((e) => push('error', errorText(e)));
  useEffect(() => { load(); }, []);

  if (!d) return <AdminShell crumbs={[crumb]} flash={flash}><Spinner /></AdminShell>;
  const save = () => {
    setSaving(true);
    const trackers = Object.fromEntries(d.trackers.map((x) => [String(x.id), {
      core_fields: ['', ...(core[x.id] ?? [])], custom_field_ids: ['', ...(cfs[x.id] ?? []).map(String)],
    }]));
    api.put('/api/admin/trackers/fields', { trackers }).then(() => { push('success', t('common.saved')); load(); })
      .catch((e) => push('error', errorText(e))).finally(() => setSaving(false));
  };
  type Row = { key: string; name: string; core?: string; cf?: number };
  const rows: Row[] = [
    ...d.coreFields.map((f) => ({ key: f, name: coreFieldLabel(f), core: f })),
    ...d.customFields.map((c) => ({ key: `cf${c.id}`, name: c.name, cf: c.id })),
  ];
  const checked = (r: Row, tid: number) => (r.core ? (core[tid] ?? []).includes(r.core) : (cfs[tid] ?? []).includes(r.cf!));
  const toggle = (r: Row, tid: number, on: boolean) => {
    if (r.core) setCore({ ...core, [tid]: on ? [...(core[tid] ?? []), r.core] : (core[tid] ?? []).filter((x) => x !== r.core) });
    else setCfs({ ...cfs, [tid]: on ? [...(cfs[tid] ?? []), r.cf!] : (cfs[tid] ?? []).filter((x) => x !== r.cf) });
  };
  return (
    <AdminShell crumbs={[crumb, { text: t('admin.fieldsSummary'), href: '/trackers/fields' }]} flash={flash} contentType="table">
      <SpaceBetween size="m">
        <Table items={rows} variant="full-page" stickyHeader wrapLines
          header={<Header variant="awsui-h1-sticky" actions={<Button variant="primary" loading={saving} disabled={boot.readOnly} onClick={save}>{t('common.save')}</Button>}>
            {t('admin.fieldsSummary')}</Header>}
          columnDefinitions={[
            { id: 'name', header: '', cell: (r) => (r.cf ? <Box>{r.name}</Box> : <Box fontWeight="bold">{r.name}</Box>) },
            ...d.trackers.map((x) => ({
              id: `t${x.id}`, header: x.name ?? '',
              cell: (r: Row) => <Checkbox checked={checked(r, x.id)} onChange={(e) => toggle(r, x.id, e.detail.checked)} />,
            })),
          ]}
        />
      </SpaceBetween>
    </AdminShell>
  );
}
