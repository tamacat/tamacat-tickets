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
import Modal from '@cloudscape-design/components/modal';
import RadioGroup from '@cloudscape-design/components/radio-group';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import Table from '@cloudscape-design/components/table';
import Tabs from '@cloudscape-design/components/tabs';
import Textarea from '@cloudscape-design/components/textarea';

import { api, ApiError, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { AdminShell, ErrorSummary, IdChecks, MoveButtons, confirmDelete, flag, flashNext, go, label, msg, opt, useAdminFlash, useErrors } from './common';
import type { ProjectRef } from './trackers';

interface Field {
  id: number;
  type: string;
  name: string | null;
  fieldFormat: string;
  possibleValues: string[];
  regexp: string | null;
  minLength: number | null;
  maxLength: number | null;
  isRequired: boolean;
  isForAll: boolean;
  isFilter: boolean;
  position: number | null;
  searchable: boolean | null;
  defaultValue: string | null;
  editable: boolean | null;
  visible: boolean;
  multiple: boolean | null;
  formatStore: Record<string, unknown>;
  description: string | null;
  roleIds: number[];
  trackerIds: number[];
  projectIds: number[];
}

interface CfEnumeration {
  id: number;
  name: string;
  active: boolean;
  position: number;
}

interface FormData {
  types: string[];
  formats: string[];
  customField?: Field;
  copy?: Field;
  enumerations?: CfEnumeration[];
  trackers: { id: number; name: string }[];
  roles: { id: number; name: string }[];
  projects: ProjectRef[];
}

const crumb = { text: t('admin.customFields'), href: '/custom_fields' };

/** Redmine's field_attributes of each format (the format_store keys and the common attributes it shows). */
const LENGTH_FORMATS = ['string', 'text', 'link', 'int', 'float'];
const DEFAULT_FORMATS = ['string', 'text', 'link', 'int', 'float', 'date', 'list', 'bool'];
const URL_FORMATS = ['string', 'link', 'int', 'float', 'date', 'list', 'bool', 'enumeration'];
const TAG_STYLE_FORMATS = ['list', 'bool', 'enumeration', 'user', 'version'];
const MULTIPLE_FORMATS = ['list', 'enumeration', 'user', 'version'];
const SEARCHABLE_FORMATS = ['string', 'text', 'list'];

const typeLabel = (type: string) => t(`admin.cfType.${type}`);
const formatLabel = (f: string) => t(`admin.cfFormat.${f}`);

/** Custom fields by type (Redmine: /custom_fields). */
export function CustomFieldsPage() {
  const [d, setD] = useState<{ types: string[]; formats: string[]; customFields: Field[] } | null>(null);
  const [tab, setTab] = useState(new URLSearchParams(window.location.search).get('tab') ?? 'IssueCustomField');
  const [flash, push] = useAdminFlash();
  const load = () => api.get<NonNullable<typeof d>>('/api/admin/custom_fields').then(setD).catch((e) => push('error', errorText(e)));
  useEffect(() => { load(); }, []);

  const failed = (e: unknown) => push('error', e instanceof ApiError && e.fields.base ? msg(e.fields.base) : errorText(e));
  const move = (f: Field, position: number) => api.put(`/api/admin/custom_fields/${f.id}`, { custom_field: { position } }).then(load).catch(failed);
  const remove = (f: Field) => {
    if (!confirmDelete()) return;
    api.del(`/api/admin/custom_fields/${f.id}`).then(() => { push('success', t('admin.deleted')); load(); }).catch(failed);
  };
  if (!d) return <AdminShell crumbs={[crumb]} flash={flash}><Spinner /></AdminShell>;
  const table = (type: string) => {
    const list = d.customFields.filter((f) => f.type === type);
    return (
      <Table items={list} variant="embedded" empty={<Box color="text-status-inactive">{t('admin.none')}</Box>}
        columnDefinitions={[
          { id: 'name', header: label('name'), cell: (f) => <Link href={url(`/custom_fields/${f.id}/edit`)}>{f.name}</Link> },
          { id: 'format', header: label('field_format'), cell: (f) => formatLabel(f.fieldFormat) },
          { id: 'required', header: label('is_required'), cell: (f) => (f.isRequired ? '✓' : '') },
          ...(type === 'IssueCustomField' ? [
            { id: 'forAll', header: label('is_for_all'), cell: (f: Field) => (f.isForAll ? '✓' : '') },
            { id: 'used', header: t('admin.usedBy'), cell: (f: Field) => (f.isForAll ? '' : t('admin.projectCount', { count: f.projectIds.length })) },
          ] : []),
          { id: 'sort', header: t('admin.sort'), cell: (f) => <MoveButtons position={f.position ?? 0} count={list.length} onMove={(p) => move(f, p)} /> },
          { id: 'actions', header: '', cell: (f) => (
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="inline-link" href={url(`/custom_fields/new?type=${f.type}&copy=${f.id}`)} disabled={boot.readOnly}>{t('admin.copy')}</Button>
              <Button variant="inline-link" disabled={boot.readOnly} onClick={() => remove(f)}>{t('common.delete')}</Button>
            </SpaceBetween>
          ) },
        ]}
      />
    );
  };
  return (
    <AdminShell crumbs={[crumb]} flash={flash}>
      <ContentLayout header={<Header variant="h1" actions={
        <Button variant="primary" href={url(`/custom_fields/new?type=${tab}`)} disabled={boot.readOnly}>{t('admin.customFieldNew')}</Button>
      }>{t('admin.customFields')}</Header>}>
        <Container disableContentPaddings>
          <Tabs activeTabId={tab} onChange={(e) => setTab(e.detail.activeTabId)}
            tabs={d.types.map((type) => ({ id: type, label: typeLabel(type), content: table(type) }))} />
        </Container>
      </ContentLayout>
    </AdminShell>
  );
}

function blankField(type: string): Field {
  return {
    id: 0, type, name: '', fieldFormat: 'string', possibleValues: [], regexp: '', minLength: null, maxLength: null, isRequired: false,
    isForAll: false, isFilter: false, position: null, searchable: false, defaultValue: '', editable: true, visible: true, multiple: false,
    formatStore: {}, description: '', roleIds: [], trackerIds: [], projectIds: [],
  };
}

/** New / edit custom field ({@code /custom_fields/new?type=IssueCustomField[&copy=id]}). */
export function CustomFieldFormPage({ id }: { id: number | null }) {
  const q = new URLSearchParams(window.location.search);
  const copy = q.get('copy');
  const [d, setD] = useState<FormData | null>(null);
  const [f, setF] = useState<Field | null>(null);
  const [values, setValues] = useState('');
  const [saving, setSaving] = useState(false);
  const [flash, push] = useAdminFlash();
  const { errors, setErrors, fail, err } = useErrors(push);

  useEffect(() => {
    api.get<FormData>(id == null ? `/api/admin/custom_fields/new${copy ? `?copy=${encodeURIComponent(copy)}` : ''}` : `/api/admin/custom_fields/${id}`)
      .then((r) => {
        setD(r);
        const type = q.get('type') ?? 'IssueCustomField';
        const field = r.customField ?? (r.copy ? { ...r.copy, id: 0, name: '', position: null } : blankField(r.types.includes(type) ? type : 'IssueCustomField'));
        setF(field);
        setValues(field.possibleValues.join('\n'));
      })
      .catch((e) => push('error', errorText(e)));
  }, []);

  if (!d || !f) return <AdminShell crumbs={[crumb]} flash={flash}><Spinner /></AdminShell>;
  const set = (patch: Partial<Field>) => setF({ ...f, ...patch });
  const store = (k: string) => f.formatStore[k];
  const setStore = (k: string, v: unknown) => set({ formatStore: { ...f.formatStore, [k]: v } });
  const fmt = f.fieldFormat;
  const issue = f.type === 'IssueCustomField';
  const user = f.type === 'UserCustomField';

  const save = () => {
    setSaving(true);
    setErrors({});
    const p: Record<string, unknown> = {};
    if (id == null) p.field_format = fmt;
    p.name = f.name ?? '';
    p.description = f.description ?? '';
    if (fmt === 'list') p.possible_values = values;
    if (LENGTH_FORMATS.includes(fmt)) {
      p.min_length = f.minLength == null ? '' : String(f.minLength);
      p.max_length = f.maxLength == null ? '' : String(f.maxLength);
      p.regexp = f.regexp ?? '';
    }
    if (DEFAULT_FORMATS.includes(fmt)) p.default_value = f.defaultValue ?? '';
    if (['string', 'text'].includes(fmt)) p.text_formatting = store('text_formatting') ?? '';
    if (fmt === 'text') p.full_width_layout = store('full_width_layout') ?? '0';
    if (URL_FORMATS.includes(fmt)) p.url_pattern = store('url_pattern') ?? '';
    if (['int', 'float'].includes(fmt)) p.thousands_delimiter = store('thousands_delimiter') ?? '0';
    if (fmt === 'date') p.default_value_mode = store('default_value_mode') ?? 'fixed_date';
    if (TAG_STYLE_FORMATS.includes(fmt)) p.edit_tag_style = store('edit_tag_style') ?? '';
    if (fmt === 'user') p.user_role = ['', ...((store('user_role') as string[] | undefined) ?? [])];
    if (fmt === 'version') p.version_status = ['', ...((store('version_status') as string[] | undefined) ?? [])];
    if (fmt === 'attachment') p.extensions_allowed = store('extensions_allowed') ?? '';
    if (MULTIPLE_FORMATS.includes(fmt)) p.multiple = flag(f.multiple);
    p.is_required = flag(f.isRequired);
    p.is_filter = flag(f.isFilter);
    if (SEARCHABLE_FORMATS.includes(fmt) && (issue || f.type === 'ProjectCustomField')) p.searchable = flag(f.searchable);
    if (user) {
      p.visible = flag(f.visible);
      p.editable = flag(f.editable);
    } else {
      p.visible = flag(f.visible);
      p.role_ids = ['', ...f.roleIds.map(String)];
    }
    if (issue) {
      p.is_for_all = flag(f.isForAll);
      p.tracker_ids = ['', ...f.trackerIds.map(String)];
      p.project_ids = ['', ...f.projectIds.map(String)];
    }
    const done = (newId?: number) => {
      flashNext(t(id == null ? 'admin.created' : 'common.saved'));
      go(id == null && fmt === 'enumeration' && newId ? `/custom_fields/${newId}/enumerations` : `/custom_fields?tab=${f.type}`);
    };
    (id == null
      ? api.post<{ id: number }>('/api/admin/custom_fields', { type: f.type, custom_field: p, ...(copy ? { copy_from: copy } : {}) }).then((r) => done(r.id))
      : api.put(`/api/admin/custom_fields/${id}`, { custom_field: p }).then(() => done()))
      .catch(fail).finally(() => setSaving(false));
  };

  const formats = d.formats.map((x) => opt(x, formatLabel(x)));
  const textFormatting = [opt('', t('admin.textFormattingNone')), opt('full', t('admin.textFormattingFull'))];
  const tagStyles = [opt('', t('admin.tagStyleDropdown')), opt('check_box', t('admin.tagStyleCheckBox')), ...(fmt === 'bool' ? [opt('radio', t('admin.tagStyleRadio'))] : [])];
  const title = `${typeLabel(f.type)}: ${id == null ? t('admin.customFieldNew') : f.name ?? ''}`;
  const list = (k: string) => (store(k) as string[] | undefined) ?? [];
  return (
    <AdminShell crumbs={[crumb, { text: title, href: '#' }]} flash={flash} contentType="form">
      <ContentLayout header={<Header variant="h1">{title}</Header>}>
        <Form actions={
          <SpaceBetween direction="horizontal" size="xs">
            <Button variant="link" href={url(`/custom_fields?tab=${f.type}`)}>{t('common.cancel')}</Button>
            <Button variant="primary" loading={saving} disabled={boot.readOnly} onClick={save}>{t(id == null ? 'admin.create' : 'common.save')}</Button>
          </SpaceBetween>
        }>
          <SpaceBetween size="m">
            <ErrorSummary errors={errors} />
            <ColumnLayout columns={2}>
              <Container>
                <SpaceBetween size="m">
                  <FormField label={label('field_format')} errorText={err('field_format')}>
                    <Select options={formats} disabled={id != null} selectedOption={formats.find((o) => o.value === fmt) ?? null}
                      onChange={(e) => set({ fieldFormat: e.detail.selectedOption.value ?? 'string' })} />
                  </FormField>
                  <FormField label={label('name')} errorText={err('name')}>
                    <Input value={f.name ?? ''} onChange={(e) => set({ name: e.detail.value })} />
                  </FormField>
                  <FormField label={label('description')} errorText={err('description')}>
                    <Textarea value={f.description ?? ''} onChange={(e) => set({ description: e.detail.value })} />
                  </FormField>
                  {MULTIPLE_FORMATS.includes(fmt) && (
                    <Checkbox checked={!!f.multiple} onChange={(e) => set({ multiple: e.detail.checked })}>{label('multiple')}</Checkbox>
                  )}
                  {fmt === 'list' && (
                    <FormField label={label('possible_values')} description={t('admin.possibleValuesHint')} errorText={err('possible_values')}>
                      <Textarea rows={8} value={values} onChange={(e) => setValues(e.detail.value)} />
                    </FormField>
                  )}
                  {fmt === 'enumeration' && id != null && (
                    <Link href={url(`/custom_fields/${id}/enumerations`)}>{t('admin.cfEnumerations')}</Link>
                  )}
                  {LENGTH_FORMATS.includes(fmt) && (
                    <ColumnLayout columns={2}>
                      <FormField label={label('min_length')} errorText={err('min_length')}>
                        <Input type="number" value={f.minLength == null ? '' : String(f.minLength)}
                          onChange={(e) => set({ minLength: e.detail.value === '' ? null : Number(e.detail.value) })} />
                      </FormField>
                      <FormField label={label('max_length')} errorText={err('max_length')}>
                        <Input type="number" value={f.maxLength == null ? '' : String(f.maxLength)}
                          onChange={(e) => set({ maxLength: e.detail.value === '' ? null : Number(e.detail.value) })} />
                      </FormField>
                    </ColumnLayout>
                  )}
                  {LENGTH_FORMATS.includes(fmt) && (
                    <FormField label={label('regexp')} description={t('admin.regexpHint')} errorText={err('regexp')}>
                      <Input value={f.regexp ?? ''} onChange={(e) => set({ regexp: e.detail.value })} />
                    </FormField>
                  )}
                  {['string', 'text'].includes(fmt) && (
                    <FormField label={label('text_formatting')}>
                      <Select options={textFormatting} selectedOption={textFormatting.find((o) => o.value === (store('text_formatting') ?? '')) ?? textFormatting[0]}
                        onChange={(e) => setStore('text_formatting', e.detail.selectedOption.value ?? '')} />
                    </FormField>
                  )}
                  {fmt === 'text' && (
                    <Checkbox checked={store('full_width_layout') === '1'} onChange={(e) => setStore('full_width_layout', flag(e.detail.checked))}>
                      {label('full_width_layout')}
                    </Checkbox>
                  )}
                  {fmt === 'date' && (
                    <FormField label={label('default_value_mode')}>
                      <RadioGroup value={String(store('default_value_mode') ?? 'fixed_date')}
                        onChange={(e) => setStore('default_value_mode', e.detail.value)}
                        items={[{ value: 'fixed_date', label: t('admin.fixedDate') }, { value: 'date_offset', label: t('admin.dateOffset') }]} />
                    </FormField>
                  )}
                  {DEFAULT_FORMATS.includes(fmt) && (
                    <FormField label={label('default_value')} errorText={err('default_value')}
                      description={fmt === 'date' && store('default_value_mode') === 'date_offset' ? t('admin.dateOffsetHint') : undefined}>
                      {fmt === 'bool' ? (
                        <Select options={[opt('', ''), opt('1', t('common.yes')), opt('0', t('common.no'))]}
                          selectedOption={[opt('', ''), opt('1', t('common.yes')), opt('0', t('common.no'))].find((o) => o.value === (f.defaultValue ?? '')) ?? null}
                          onChange={(e) => set({ defaultValue: e.detail.selectedOption.value ?? '' })} />
                      ) : fmt === 'text' ? (
                        <Textarea value={f.defaultValue ?? ''} onChange={(e) => set({ defaultValue: e.detail.value })} />
                      ) : (
                        <Input value={f.defaultValue ?? ''} onChange={(e) => set({ defaultValue: e.detail.value })} />
                      )}
                    </FormField>
                  )}
                  {URL_FORMATS.includes(fmt) && (
                    <FormField label={label('url_pattern')} description={t('admin.urlPatternHint')} errorText={err('url_pattern')}>
                      <Input value={String(store('url_pattern') ?? '')} onChange={(e) => setStore('url_pattern', e.detail.value)} />
                    </FormField>
                  )}
                  {['int', 'float'].includes(fmt) && (
                    <Checkbox checked={store('thousands_delimiter') === '1'} onChange={(e) => setStore('thousands_delimiter', flag(e.detail.checked))}>
                      {label('thousands_delimiter')}
                    </Checkbox>
                  )}
                  {TAG_STYLE_FORMATS.includes(fmt) && (
                    <FormField label={label('edit_tag_style')}>
                      <Select options={tagStyles} selectedOption={tagStyles.find((o) => o.value === (store('edit_tag_style') ?? '')) ?? tagStyles[0]}
                        onChange={(e) => setStore('edit_tag_style', e.detail.selectedOption.value ?? '')} />
                    </FormField>
                  )}
                  {fmt === 'user' && (
                    <FormField label={label('user_role')} description={t('admin.userRoleHint')}>
                      <IdChecks items={d.roles} value={list('user_role').map(Number)} onChange={(v) => setStore('user_role', v.map(String))} />
                    </FormField>
                  )}
                  {fmt === 'version' && (
                    <FormField label={label('version_status')} description={t('admin.versionStatusHint')}>
                      <SpaceBetween size="xxs">
                        {['open', 'locked', 'closed'].map((s) => (
                          <Checkbox key={s} checked={list('version_status').includes(s)}
                            onChange={(e) => setStore('version_status', e.detail.checked ? [...list('version_status'), s] : list('version_status').filter((x) => x !== s))}>
                            {t(`version.status.${s}`)}
                          </Checkbox>
                        ))}
                      </SpaceBetween>
                    </FormField>
                  )}
                  {fmt === 'attachment' && (
                    <FormField label={label('extensions_allowed')} errorText={err('extensions_allowed')}>
                      <Input value={String(store('extensions_allowed') ?? '')} onChange={(e) => setStore('extensions_allowed', e.detail.value)} />
                    </FormField>
                  )}
                </SpaceBetween>
              </Container>
              <SpaceBetween size="m">
                <Container>
                  <SpaceBetween size="xs">
                    <Checkbox checked={f.isRequired} onChange={(e) => set({ isRequired: e.detail.checked })}>{label('is_required')}</Checkbox>
                    {issue && <Checkbox checked={f.isForAll} onChange={(e) => set({ isForAll: e.detail.checked })}>{label('is_for_all')}</Checkbox>}
                    <Checkbox checked={f.isFilter} onChange={(e) => set({ isFilter: e.detail.checked })}>{label('is_filter')}</Checkbox>
                    {SEARCHABLE_FORMATS.includes(fmt) && (issue || f.type === 'ProjectCustomField') && (
                      <Checkbox checked={!!f.searchable} onChange={(e) => set({ searchable: e.detail.checked })}>{label('searchable')}</Checkbox>
                    )}
                    {user && <Checkbox checked={f.visible} onChange={(e) => set({ visible: e.detail.checked })}>{label('visible')}</Checkbox>}
                    {user && <Checkbox checked={!!f.editable} onChange={(e) => set({ editable: e.detail.checked })}>{label('editable')}</Checkbox>}
                  </SpaceBetween>
                </Container>
                {!user && (
                  <Container header={<Header variant="h3">{label('visible')}</Header>}>
                    <SpaceBetween size="xs">
                      <RadioGroup value={f.visible ? '1' : '0'} onChange={(e) => set({ visible: e.detail.value === '1' })}
                        items={[{ value: '1', label: t('admin.visibleAll') }, { value: '0', label: t('admin.visibleRoles') }]} />
                      <FormField errorText={err('role_ids')}>
                        <IdChecks items={d.roles} value={f.roleIds} disabled={f.visible} onChange={(v) => set({ roleIds: v })} />
                      </FormField>
                    </SpaceBetween>
                  </Container>
                )}
                {issue && (
                  <Container header={<Header variant="h3">{t('admin.trackers')}</Header>}>
                    <IdChecks items={d.trackers} value={f.trackerIds} onChange={(v) => set({ trackerIds: v })} />
                  </Container>
                )}
                {issue && !f.isForAll && (
                  <Container header={<Header variant="h3">{t('admin.projects')}</Header>}>
                    <IdChecks items={d.projects} value={f.projectIds} onChange={(v) => set({ projectIds: v })} />
                  </Container>
                )}
              </SpaceBetween>
            </ColumnLayout>
          </SpaceBetween>
        </Form>
      </ContentLayout>
    </AdminShell>
  );
}

/** The values of a key/value list (Redmine: /custom_fields/{id}/enumerations). */
export function CustomFieldEnumerationsPage({ id }: { id: number }) {
  const [d, setD] = useState<{ customField: Field; enumerations: CfEnumeration[] } | null>(null);
  const [edits, setEdits] = useState<Record<number, CfEnumeration>>({});
  const [name, setName] = useState('');
  const [deleting, setDeleting] = useState<CfEnumeration | null>(null);
  const [reassign, setReassign] = useState('');
  const [flash, push] = useAdminFlash();
  const { errors, setErrors, fail, err } = useErrors(push);
  const load = () => api.get<NonNullable<typeof d>>(`/api/admin/custom_fields/${id}/enumerations`)
    .then((r) => { setD(r); setEdits(Object.fromEntries(r.enumerations.map((e) => [e.id, e]))); }).catch((e) => push('error', errorText(e)));
  useEffect(() => { load(); }, []);

  if (!d) return <AdminShell crumbs={[crumb]} flash={flash}><Spinner /></AdminShell>;
  const failed = (e: unknown) => push('error', e instanceof ApiError && e.fields.base ? msg(e.fields.base) : errorText(e));
  const add = () => {
    setErrors({});
    api.post(`/api/admin/custom_fields/${id}/enumerations`, { custom_field_enumeration: { name } })
      .then(() => { setName(''); load(); }).catch(fail);
  };
  const saveAll = () => {
    const byId = Object.fromEntries(Object.values(edits).map((e) => [String(e.id), { name: e.name, active: flag(e.active), position: String(e.position) }]));
    api.put(`/api/admin/custom_fields/${id}/enumerations`, { custom_field_enumerations: byId })
      .then(() => { push('success', t('common.saved')); load(); }).catch(failed);
  };
  const destroy = (e: CfEnumeration, to?: string) =>
    api.del(`/api/admin/custom_fields/${id}/enumerations/${e.id}${to ? `?reassign_to_id=${encodeURIComponent(to)}` : ''}`)
      .then(() => { setDeleting(null); load(); })
      .catch((x) => {
        if (x instanceof ApiError && x.fields.base === 'error.enumeration.inUse' && !to) {
          setReassign('');
          setDeleting(e);
        } else {
          failed(x);
        }
      });
  const others = deleting ? [opt('', ''), ...d.enumerations.filter((x) => x.id !== deleting.id && x.active).map((x) => opt(x.id, x.name))] : [];
  const cf = d.customField;
  return (
    <AdminShell crumbs={[crumb, { text: cf.name ?? '', href: `/custom_fields/${id}/edit` }, { text: t('admin.cfEnumerations'), href: '#' }]} flash={flash}>
      <ContentLayout header={<Header variant="h1">{`${cf.name ?? ''}: ${t('admin.cfEnumerations')}`}</Header>}>
        <SpaceBetween size="l">
          <ErrorSummary errors={errors} />
          <Table items={d.enumerations.map((e) => edits[e.id] ?? e)}
            header={<Header variant="h2" actions={<Button variant="primary" disabled={boot.readOnly} onClick={saveAll}>{t('common.save')}</Button>}>
              {t('admin.cfEnumerations')}</Header>}
            empty={<Box color="text-status-inactive">{t('admin.none')}</Box>}
            columnDefinitions={[
              { id: 'name', header: label('name'), cell: (e) => <Input value={e.name} onChange={(x) => setEdits({ ...edits, [e.id]: { ...e, name: x.detail.value } })} /> },
              { id: 'active', header: label('active'), cell: (e) => <Checkbox checked={e.active} onChange={(x) => setEdits({ ...edits, [e.id]: { ...e, active: x.detail.checked } })} /> },
              { id: 'position', header: t('admin.sort'), cell: (e) => <Input type="number" value={String(e.position)}
                onChange={(x) => setEdits({ ...edits, [e.id]: { ...e, position: Number(x.detail.value) } })} /> },
              { id: 'actions', header: '', cell: (e) => <Button variant="inline-link" disabled={boot.readOnly}
                onClick={() => { if (confirmDelete()) void destroy(e); }}>{t('common.delete')}</Button> },
            ]}
          />
          <Container header={<Header variant="h2">{t('admin.cfEnumerationNew')}</Header>}>
            <SpaceBetween direction="horizontal" size="xs">
              <FormField errorText={err('name')}>
                <Input value={name} onChange={(e) => setName(e.detail.value)} />
              </FormField>
              <Button disabled={boot.readOnly} onClick={add}>{t('common.add')}</Button>
            </SpaceBetween>
          </Container>
        </SpaceBetween>
      </ContentLayout>
      <Modal visible={deleting !== null} header={deleting?.name} onDismiss={() => setDeleting(null)}
        footer={
          <Box float="right">
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" onClick={() => setDeleting(null)}>{t('common.cancel')}</Button>
              <Button variant="primary" disabled={!reassign} onClick={() => deleting && destroy(deleting, reassign)}>{t('common.delete')}</Button>
            </SpaceBetween>
          </Box>
        }>
        <FormField label={t('admin.reassignTo')} description={t('error.enumeration.inUse')}>
          <Select options={others} selectedOption={others.find((o) => o.value === reassign) ?? null} onChange={(e) => setReassign(e.detail.selectedOption.value ?? '')} />
        </FormField>
      </Modal>
    </AdminShell>
  );
}
