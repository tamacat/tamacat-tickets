import { useEffect, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Link from '@cloudscape-design/components/link';
import Modal from '@cloudscape-design/components/modal';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import Table from '@cloudscape-design/components/table';

import { api, ApiError, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { AdminShell, ErrorSummary, MoveButtons, confirmDelete, flag, flashNext, go, label, msg, opt, useAdminFlash, useErrors } from './common';

interface Enumeration {
  id: number;
  name: string;
  position: number | null;
  isDefault: boolean;
  type: string;
  active: boolean;
}

const crumb = { text: t('admin.enumerations'), href: '/enumerations' };

/** Enumerations: priorities, time entry activities, document categories (Redmine: /enumerations). */
export function EnumerationsPage() {
  const [types, setTypes] = useState<Record<string, Enumeration[]> | null>(null);
  const [deleting, setDeleting] = useState<{ e: Enumeration; count: number; others: Enumeration[] } | null>(null);
  const [reassign, setReassign] = useState('');
  const [flash, push] = useAdminFlash();
  const load = () => api.get<{ types: Record<string, Enumeration[]> }>('/api/admin/enumerations').then((r) => setTypes(r.types))
    .catch((e) => push('error', errorText(e)));
  useEffect(() => { load(); }, []);

  const failed = (e: unknown) => push('error', e instanceof ApiError && e.fields.base ? msg(e.fields.base) : errorText(e));
  const move = (e: Enumeration, position: number) =>
    api.put(`/api/admin/enumerations/${e.id}`, { enumeration: { position } }).then(load).catch(failed);
  const destroy = (e: Enumeration, to?: string) =>
    api.del(`/api/admin/enumerations/${e.id}${to ? `?reassign_to_id=${encodeURIComponent(to)}` : ''}`)
      .then(() => { setDeleting(null); push('success', t('admin.deleted')); load(); }).catch(failed);
  const remove = (e: Enumeration) =>
    api.get<{ objectsCount: number; others: Enumeration[] }>(`/api/admin/enumerations/${e.id}`).then((r) => {
      if (r.objectsCount > 0) {
        setReassign('');
        setDeleting({ e, count: r.objectsCount, others: r.others.filter((o) => o.active) });
      } else if (confirmDelete()) {
        void destroy(e);
      }
    }).catch(failed);

  if (!types) return <AdminShell crumbs={[crumb]} flash={flash}><Spinner /></AdminShell>;
  const others = deleting ? [opt('', ''), ...deleting.others.map((o) => opt(o.id, o.name))] : [];
  return (
    <AdminShell crumbs={[crumb]} flash={flash}>
      <ContentLayout header={<Header variant="h1">{t('admin.enumerations')}</Header>}>
        <SpaceBetween size="l">
          {Object.entries(types).map(([type, list]) => (
            <Table key={type} items={list}
              header={<Header variant="h2" counter={`(${list.length})`}
                actions={<Button href={url(`/enumerations/new?type=${type}`)} disabled={boot.readOnly}>{t('admin.enumerationNew')}</Button>}>
                {t(`admin.enum.${type}`)}</Header>}
              empty={<Box color="text-status-inactive">{t('admin.none')}</Box>}
              columnDefinitions={[
                { id: 'name', header: label('name'), cell: (e) => <Link href={url(`/enumerations/${e.id}/edit`)}>{e.name}</Link> },
                { id: 'default', header: label('is_default'), cell: (e) => (e.isDefault ? '✓' : '') },
                { id: 'active', header: label('active'), cell: (e) => (e.active ? '✓' : '') },
                { id: 'sort', header: t('admin.sort'), cell: (e) => <MoveButtons position={e.position ?? 0} count={list.length} onMove={(p) => move(e, p)} /> },
                { id: 'actions', header: '', cell: (e) => <Button variant="inline-link" disabled={boot.readOnly} onClick={() => remove(e)}>{t('common.delete')}</Button> },
              ]}
            />
          ))}
        </SpaceBetween>
      </ContentLayout>
      <Modal visible={deleting !== null} header={deleting?.e.name} onDismiss={() => setDeleting(null)}
        footer={
          <Box float="right">
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" onClick={() => setDeleting(null)}>{t('common.cancel')}</Button>
              <Button variant="primary" disabled={!reassign} onClick={() => deleting && destroy(deleting.e, reassign)}>{t('common.delete')}</Button>
            </SpaceBetween>
          </Box>
        }>
        <FormField label={t('admin.reassignTo')} description={t('admin.enumerationInUse', { count: deleting?.count ?? 0 })}>
          <Select options={others} selectedOption={others.find((o) => o.value === reassign) ?? null}
            onChange={(e) => setReassign(e.detail.selectedOption.value ?? '')} />
        </FormField>
      </Modal>
    </AdminShell>
  );
}

/** New / edit enumeration ({@code /enumerations/new?type=IssuePriority}). */
export function EnumerationFormPage({ id }: { id: number | null }) {
  const [e, setE] = useState<Enumeration | null>(null);
  const [saving, setSaving] = useState(false);
  const [flash, push] = useAdminFlash();
  const { errors, setErrors, fail, err } = useErrors(push);

  useEffect(() => {
    if (id == null) {
      const type = new URLSearchParams(window.location.search).get('type') ?? 'IssuePriority';
      setE({ id: 0, name: '', position: null, isDefault: false, type, active: true });
    } else {
      api.get<{ enumeration: Enumeration }>(`/api/admin/enumerations/${id}`).then((r) => setE(r.enumeration)).catch((x) => push('error', errorText(x)));
    }
  }, []);

  if (!e) return <AdminShell crumbs={[crumb]} flash={flash}><Spinner /></AdminShell>;
  const save = () => {
    setSaving(true);
    setErrors({});
    const enumeration = { name: e.name, active: flag(e.active), is_default: flag(e.isDefault) };
    (id == null ? api.post('/api/admin/enumerations', { type: e.type, enumeration }) : api.put(`/api/admin/enumerations/${id}`, { enumeration }))
      .then(() => { flashNext(t(id == null ? 'admin.created' : 'common.saved')); go('/enumerations'); })
      .catch(fail).finally(() => setSaving(false));
  };
  const title = `${t(`admin.enum.${e.type}`)}: ${id == null ? t('admin.enumerationNew') : e.name}`;
  return (
    <AdminShell crumbs={[crumb, { text: title, href: '#' }]} flash={flash} contentType="form">
      <ContentLayout header={<Header variant="h1">{title}</Header>}>
        <Form actions={
          <SpaceBetween direction="horizontal" size="xs">
            <Button variant="link" href={url('/enumerations')}>{t('common.cancel')}</Button>
            <Button variant="primary" loading={saving} disabled={boot.readOnly} onClick={save}>{t(id == null ? 'admin.create' : 'common.save')}</Button>
          </SpaceBetween>
        }>
          <SpaceBetween size="m">
            <ErrorSummary errors={errors} />
            <Container>
              <SpaceBetween size="m">
                <FormField label={label('name')} errorText={err('name')}>
                  <Input value={e.name} onChange={(x) => setE({ ...e, name: x.detail.value })} />
                </FormField>
                <Checkbox checked={e.active} onChange={(x) => setE({ ...e, active: x.detail.checked })}>{label('active')}</Checkbox>
                <Checkbox checked={e.isDefault} onChange={(x) => setE({ ...e, isDefault: x.detail.checked })}>{label('is_default')}</Checkbox>
              </SpaceBetween>
            </Container>
          </SpaceBetween>
        </Form>
      </ContentLayout>
    </AdminShell>
  );
}
