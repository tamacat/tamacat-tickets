import { useEffect, useState } from 'react';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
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
import { AdminShell, ErrorSummary, MoveButtons, confirmDelete, flag, flashNext, go, label, msg, opt, useAdminFlash, useErrors } from './common';

export interface IssueStatus {
  id: number;
  name: string;
  description: string | null;
  isClosed: boolean;
  position: number;
  defaultDoneRatio: number | null;
}

const crumb = { text: t('admin.issueStatuses'), href: '/issue_statuses' };

/** Issue statuses (Redmine: /issue_statuses). */
export function StatusesPage() {
  const [data, setData] = useState<{ statuses: IssueStatus[]; doneRatioByStatus: boolean } | null>(null);
  const [flash, push] = useAdminFlash();
  const load = () => api.get<{ statuses: IssueStatus[]; doneRatioByStatus: boolean }>('/api/admin/issue_statuses').then(setData)
    .catch((e) => push('error', errorText(e)));
  useEffect(() => { load(); }, []);

  const move = (s: IssueStatus, position: number) =>
    api.put(`/api/admin/issue_statuses/${s.id}`, { issue_status: { position } }).then(load).catch((e) => push('error', errorText(e)));
  const remove = (s: IssueStatus) => {
    if (!confirmDelete()) return;
    api.del(`/api/admin/issue_statuses/${s.id}`).then(() => { push('success', t('admin.deleted')); load(); })
      .catch((e) => push('error', e instanceof ApiError && e.fields.base ? msg(e.fields.base) : errorText(e)));
  };
  const updateRatios = () =>
    api.post<{ ok: boolean }>('/api/admin/issue_statuses/update_issue_done_ratio')
      .then((r) => push(r.ok ? 'success' : 'error', t(r.ok ? 'admin.doneRatioUpdated' : 'admin.doneRatioNotUpdated')))
      .catch((e) => push('error', errorText(e)));

  const items = data?.statuses ?? [];
  return (
    <AdminShell crumbs={[crumb]} flash={flash} contentType="table">
      <Table
        loading={!data}
        items={items}
        variant="full-page"
        header={
          <Header variant="awsui-h1-sticky" counter={`(${items.length})`}
            actions={
              <SpaceBetween direction="horizontal" size="xs">
                {data?.doneRatioByStatus && <Button disabled={boot.readOnly} onClick={updateRatios}>{t('admin.updateDoneRatio')}</Button>}
                <Button variant="primary" href={url('/issue_statuses/new')} disabled={boot.readOnly}>{t('admin.statusNew')}</Button>
              </SpaceBetween>
            }>
            {t('admin.issueStatuses')}
          </Header>
        }
        columnDefinitions={[
          { id: 'name', header: label('name'), cell: (s) => <Link href={url(`/issue_statuses/${s.id}/edit`)}>{s.name}</Link> },
          { id: 'description', header: label('description'), cell: (s) => s.description ?? '' },
          ...(data?.doneRatioByStatus ? [{ id: 'ratio', header: label('default_done_ratio'), cell: (s: IssueStatus) =>
            s.defaultDoneRatio == null ? '' : `${s.defaultDoneRatio}%` }] : []),
          { id: 'closed', header: label('is_closed'), cell: (s) => (s.isClosed ? '✓' : '') },
          { id: 'sort', header: t('admin.sort'), cell: (s) => <MoveButtons position={s.position} count={items.length} onMove={(p) => move(s, p)} /> },
          { id: 'actions', header: '', cell: (s) => <Button variant="inline-link" disabled={boot.readOnly} onClick={() => remove(s)}>{t('common.delete')}</Button> },
        ]}
      />
    </AdminShell>
  );
}

/** New / edit issue status. */
export function StatusFormPage({ id }: { id: number | null }) {
  const [s, setS] = useState<IssueStatus | null>(null);
  const [byStatus, setByStatus] = useState(false);
  const [saving, setSaving] = useState(false);
  const [flash, push] = useAdminFlash();
  const { errors, setErrors, fail, err } = useErrors(push);

  useEffect(() => {
    api.get<{ doneRatioByStatus: boolean }>('/api/admin/issue_statuses').then((r) => setByStatus(r.doneRatioByStatus)).catch(() => undefined);
    if (id == null) {
      setS({ id: 0, name: '', description: '', isClosed: false, position: 0, defaultDoneRatio: null });
    } else {
      api.get<{ status: IssueStatus }>(`/api/admin/issue_statuses/${id}`).then((r) => setS(r.status)).catch((e) => push('error', errorText(e)));
    }
  }, []);

  if (!s) return <AdminShell crumbs={[crumb]} flash={flash}><Spinner /></AdminShell>;
  const save = () => {
    setSaving(true);
    setErrors({});
    const body = {
      issue_status: {
        name: s.name, description: s.description ?? '', is_closed: flag(s.isClosed),
        ...(byStatus ? { default_done_ratio: s.defaultDoneRatio == null ? '' : String(s.defaultDoneRatio) } : {}),
      },
    };
    (id == null ? api.post('/api/admin/issue_statuses', body) : api.put(`/api/admin/issue_statuses/${id}`, body))
      .then(() => { flashNext(t(id == null ? 'admin.created' : 'common.saved')); go('/issue_statuses'); })
      .catch(fail).finally(() => setSaving(false));
  };
  const ratios = [opt('', ''), ...Array.from({ length: 11 }, (_, i) => opt(i * 10, `${i * 10} %`))];
  const title = id == null ? t('admin.statusNew') : s.name;
  return (
    <AdminShell crumbs={[crumb, { text: title, href: '#' }]} flash={flash} contentType="form">
      <ContentLayout header={<Header variant="h1">{title}</Header>}>
        <Form
          actions={
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" href={url('/issue_statuses')}>{t('common.cancel')}</Button>
              <Button variant="primary" loading={saving} disabled={boot.readOnly} onClick={save}>{t(id == null ? 'admin.create' : 'common.save')}</Button>
            </SpaceBetween>
          }>
          <SpaceBetween size="m">
          <ErrorSummary errors={errors} />
          <Container>
            <SpaceBetween size="m">
              <FormField label={label('name')} errorText={err('name')}>
                <Input value={s.name} onChange={(e) => setS({ ...s, name: e.detail.value })} />
              </FormField>
              <FormField label={label('description')} errorText={err('description')}>
                <Textarea value={s.description ?? ''} onChange={(e) => setS({ ...s, description: e.detail.value })} />
              </FormField>
              {byStatus && (
                <FormField label={label('default_done_ratio')} errorText={err('default_done_ratio')}>
                  <Select options={ratios} selectedOption={ratios.find((o) => o.value === (s.defaultDoneRatio == null ? '' : String(s.defaultDoneRatio))) ?? ratios[0]}
                    onChange={(e) => setS({ ...s, defaultDoneRatio: e.detail.selectedOption.value ? Number(e.detail.selectedOption.value) : null })} />
                </FormField>
              )}
              <Checkbox checked={s.isClosed} onChange={(e) => setS({ ...s, isClosed: e.detail.checked })}>{label('is_closed')}</Checkbox>
            </SpaceBetween>
          </Container>
          </SpaceBetween>
        </Form>
      </ContentLayout>
    </AdminShell>
  );
}
