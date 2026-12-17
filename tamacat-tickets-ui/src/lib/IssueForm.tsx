import { useEffect, useRef, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import ColumnLayout from '@cloudscape-design/components/column-layout';
import DatePicker from '@cloudscape-design/components/date-picker';
import Form from '@cloudscape-design/components/form';
import FileUpload from '@cloudscape-design/components/file-upload';
import FormField from '@cloudscape-design/components/form-field';
import Input from '@cloudscape-design/components/input';
import Multiselect from '@cloudscape-design/components/multiselect';
import Select, { type SelectProps } from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import Textarea from '@cloudscape-design/components/textarea';

import { api, ApiError, errorText, uploadFile } from './api';
import { TextEditor } from './TextEditor';
import { t } from './boot';

interface Option {
  id: string;
  name: string;
}

interface FieldDef {
  id: number;
  name: string;
  format: string;
  multiple: boolean;
  required: boolean;
  fullWidth: boolean;
  description: string | null;
  options: Option[];
  value: string | string[] | null;
}

/** The form as /api/issues/form gives it for the current values. */
interface FormData {
  issueId: number | null;
  projectId: number;
  lockVersion: number;
  values: Record<string, string | boolean | null>;
  safe: string[];
  required: string[];
  trackers: Option[];
  statuses: Option[];
  priorities: Option[];
  assignees: Option[];
  categories: Option[];
  versions: Option[];
  customFields: FieldDef[];
  notes: boolean;
  privateNotes: boolean;
  watchers: Option[];
  projects: Option[];
}

type Params = Record<string, unknown>;

/** Changing these changes the workflow (fields, statuses): the form is asked again (Redmine's update_form). */
const REFRESH = new Set(['project_id', 'tracker_id', 'status_id']);

const none = (): SelectProps.Option => ({ value: '', label: t('issue.form.none') });

/**
 * The issue form (Redmine's issues/new and the edit part of issues/show): only the fields the
 * user may change, with the choices the server allows. Only changed values are sent.
 */
/** A new issue's values given in the URL (Redmine's issue[tracker_id]=..., e.g. issue[fixed_version_id] from a version). */
function urlParams(): Params {
  const entries: [string, string][] = [];
  new URLSearchParams(window.location.search).forEach((v, k) => {
    const m = k.match(/^issue\[([a-z_]+)\]$/);
    // not the object's own machinery ("issue[__proto__]")
    if (m && m[1] !== '__proto__' && m[1] !== 'constructor' && m[1] !== 'prototype') entries.push([m[1], v]);
  });
  // own properties only (no assignment through a name from the URL)
  return Object.fromEntries(entries) as Params;
}

export function IssueForm(props: {
  issueId?: number;
  project?: string;
  /** the issue copied (T-209: Redmine's copy_from) */
  copyFrom?: string;
  onSaved: (id: number) => void;
  onCancel?: () => void;
}) {
  const [copyOptions, setCopyOptions] = useState({ link_copy: true, copy_attachments: true, copy_subtasks: true });
  const [initial] = useState<Params>(() => (props.issueId ? {} : urlParams()));
  const [form, setForm] = useState<FormData | null>(null);
  const [params, setParams] = useState<Params>(initial);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [files, setFiles] = useState<File[]>([]);
  const seq = useRef(0);

  const load = (p: Params) => {
    const n = ++seq.current;
    api
      .post<FormData>('/api/issues/form', {
        issueId: props.issueId ?? null,
        issue: props.issueId ? p : { project_id: props.project, ...p },
        ...(props.copyFrom ? { copy_from: props.copyFrom } : {}),
      })
      .then((f) => {
        if (n === seq.current) setForm(f);
      })
      .catch((e) => setError(errorText(e)));
  };

  useEffect(() => load(initial), []);

  if (!form) {
    return error ? <Box color="text-status-error">{error}</Box> : <Spinner />;
  }

  const safe = (f: string) => form.safe.includes(f);
  const required = (f: string) => form.required.includes(f);
  const value = (f: string): string => {
    if (f in params) return String(params[f] ?? '');
    const v = form.values[f];
    return v == null ? '' : String(v);
  };
  const set = (f: string, v: unknown) => {
    const next = { ...params, [f]: v };
    setParams(next);
    if (REFRESH.has(f)) load(next);
  };
  const cfValue = (cf: FieldDef): string | string[] => {
    const changed = (params.custom_field_values as Record<string, unknown> | undefined)?.[String(cf.id)];
    if (changed !== undefined) return changed as string | string[];
    return cf.value ?? (cf.multiple ? [] : '');
  };
  const setCf = (cf: FieldDef, v: string | string[]) => {
    set('custom_field_values', { ...((params.custom_field_values as object) ?? {}), [String(cf.id)]: v });
  };
  const field = (name: string, label: string, control: React.ReactNode, key = name) => (
    <FormField key={key} label={label} errorText={errors[name] ? t(errors[name]) : undefined}
      constraintText={required(name) ? t('issue.form.required') : undefined}>
      {control}
    </FormField>
  );
  const select = (name: string, options: Option[], allowNone: boolean) => {
    const opts: SelectProps.Option[] = [...(allowNone ? [none()] : []), ...options.map((o) => ({ value: o.id, label: o.name }))];
    const current = value(name);
    return (
      <Select
        selectedOption={opts.find((o) => o.value === current) ?? (allowNone ? opts[0] : null)}
        options={opts}
        onChange={(e) => set(name, e.detail.selectedOption.value ?? '')}
      />
    );
  };
  const date = (name: string) => (
    <DatePicker value={value(name)} placeholder="YYYY/MM/DD" onChange={(e) => set(name, e.detail.value)} />
  );

  const submit = async () => {
    setSaving(true);
    setErrors({});
    setError(null);
    const issue: Params = { ...params };
    if (files.length > 0) {
      try {
        const uploads = [];
        for (const f of files) {
          const u = await uploadFile(f);
          uploads.push({ token: u.token, filename: f.name });
        }
        issue.uploads = uploads;
      } catch (e) {
        setError(`${t('issue.files')}: ${errorText(e)}`);
        setSaving(false);
        return;
      }
    }
    const req = props.issueId
      ? api.put<{ id: number }>(`/api/issues/${props.issueId}`, { issue: { ...issue, lock_version: String(form.lockVersion) } })
      : api.post<{ id: number }>('/api/issues', {
          issue: { project_id: props.project, ...issue },
          ...(props.copyFrom
            ? {
                copy_from: props.copyFrom,
                link_copy: copyOptions.link_copy ? '1' : '0',
                copy_attachments: copyOptions.copy_attachments ? '1' : '0',
                copy_subtasks: copyOptions.copy_subtasks ? '1' : '',
              }
            : {}),
        });
    req
      .then((r) => props.onSaved(r.id))
      .catch((e) => {
        if (e instanceof ApiError && Object.keys(e.fields).length > 0) {
          setErrors(e.fields);
          setError(t('issue.form.invalid'));
        } else if (e instanceof ApiError && e.status === 409) {
          setError(t('error.issue.stale'));
        } else {
          setError(errorText(e));
        }
      })
      .finally(() => setSaving(false));
  };

  const doneOptions = Array.from({ length: 11 }, (_, i) => ({ id: String(i * 10), name: `${i * 10} %` }));
  const left: React.ReactNode[] = [];
  const right: React.ReactNode[] = [];
  if (safe('status_id')) left.push(field('status_id', t('field.status'), select('status_id', form.statuses, false)));
  if (safe('priority_id')) left.push(field('priority_id', t('field.priority'), select('priority_id', form.priorities, false)));
  if (safe('assigned_to_id')) left.push(field('assigned_to_id', t('field.assignedTo'), select('assigned_to_id', form.assignees, true)));
  if (safe('category_id') && form.categories.length > 0)
    left.push(field('category_id', t('field.category'), select('category_id', form.categories, true)));
  if (safe('fixed_version_id') && form.versions.length > 0)
    left.push(field('fixed_version_id', t('field.fixedVersion'), select('fixed_version_id', form.versions, true)));
  if (safe('parent_issue_id'))
    right.push(field('parent_issue_id', t('field.parent'),
      <Input value={value('parent_issue_id')} placeholder="#" onChange={(e) => set('parent_issue_id', e.detail.value)} />));
  if (safe('start_date')) right.push(field('start_date', t('field.startDate'), date('start_date')));
  if (safe('due_date')) right.push(field('due_date', t('field.dueDate'), date('due_date')));
  if (safe('estimated_hours'))
    right.push(field('estimated_hours', t('field.estimatedHours'),
      <Input value={value('estimated_hours')} onChange={(e) => set('estimated_hours', e.detail.value)} />));
  if (safe('done_ratio')) right.push(field('done_ratio', t('field.doneRatio'), select('done_ratio', doneOptions, false)));

  const cfControl = (cf: FieldDef) => {
    const v = cfValue(cf);
    const opts: SelectProps.Option[] = cf.options.map((o) => ({
      value: o.id,
      label: cf.format === 'bool' ? (o.id === '1' ? t('common.yes') : t('common.no')) : o.name,
    }));
    if (cf.format === 'text') {
      return <Textarea value={String(v)} rows={cf.fullWidth ? 6 : 3} onChange={(e) => setCf(cf, e.detail.value)} />;
    }
    if (cf.format === 'date') {
      return <DatePicker value={String(v)} placeholder="YYYY/MM/DD" onChange={(e) => setCf(cf, e.detail.value)} />;
    }
    if (opts.length > 0 || ['list', 'bool', 'enumeration', 'user', 'version'].includes(cf.format)) {
      if (cf.multiple) {
        const list = Array.isArray(v) ? v : v ? [v] : [];
        return (
          <Multiselect
            selectedOptions={opts.filter((o) => list.includes(o.value ?? ''))}
            options={opts}
            placeholder={t('issues.choose')}
            onChange={(e) => setCf(cf, e.detail.selectedOptions.map((o) => o.value ?? ''))}
          />
        );
      }
      const all = [none(), ...opts];
      return (
        <Select selectedOption={all.find((o) => o.value === String(v)) ?? all[0]} options={all}
          onChange={(e) => setCf(cf, e.detail.selectedOption.value ?? '')} />
      );
    }
    return <Input value={String(v)} onChange={(e) => setCf(cf, e.detail.value)} />;
  };
  const cfField = (cf: FieldDef) => (
    <FormField key={`cf${cf.id}`} label={cf.name} description={cf.description ?? undefined}
      errorText={errors[`custom_field_values.${cf.id}`] ? t(errors[`custom_field_values.${cf.id}`]) : undefined}
      constraintText={cf.required ? t('issue.form.required') : undefined}>
      {cfControl(cf)}
    </FormField>
  );

  return (
    <Form
      errorText={error ?? undefined}
      actions={
        <SpaceBetween direction="horizontal" size="xs">
          {props.onCancel && (
            <Button variant="link" onClick={props.onCancel}>
              {t('common.cancel')}
            </Button>
          )}
          <Button variant="primary" loading={saving} onClick={submit}>
            {props.issueId ? t('issue.form.submit') : t('issue.form.create')}
          </Button>
        </SpaceBetween>
      }
    >
      <SpaceBetween size="l">
        {safe('project_id') && (props.issueId || props.copyFrom) && form.projects.length > 0 &&
          field('project_id', t('field.project'), select('project_id', form.projects, false))}
        {safe('tracker_id') && field('tracker_id', t('field.tracker'), select('tracker_id', form.trackers, false))}
        {safe('subject') &&
          field('subject', t('field.subject'), <Input value={value('subject')} onChange={(e) => set('subject', e.detail.value)} />)}
        {safe('description') &&
          field('description', t('field.description'),
            <TextEditor value={value('description')} rows={8} onChange={(v) => set('description', v)}
              issueId={props.issueId} project={props.project} />)}
        {safe('is_private') && (
          <Checkbox checked={value('is_private') === 'true' || value('is_private') === '1'}
            onChange={(e) => set('is_private', e.detail.checked ? '1' : '0')}>
            {t('field.private')}
          </Checkbox>
        )}
        <ColumnLayout columns={2}>
          <SpaceBetween size="m">{left}</SpaceBetween>
          <SpaceBetween size="m">{right}</SpaceBetween>
        </ColumnLayout>
        {form.customFields.filter((f) => !f.fullWidth).length > 0 && (
          <ColumnLayout columns={2}>{form.customFields.filter((f) => !f.fullWidth).map(cfField)}</ColumnLayout>
        )}
        {form.customFields.filter((f) => f.fullWidth).map(cfField)}
        {props.copyFrom && (
          <SpaceBetween direction="horizontal" size="l">
            {(['link_copy', 'copy_attachments', 'copy_subtasks'] as const).map((k) => (
              <Checkbox key={k} checked={copyOptions[k]} onChange={(e) => setCopyOptions({ ...copyOptions, [k]: e.detail.checked })}>
                {t(`issue.copy.${k}`)}
              </Checkbox>
            ))}
          </SpaceBetween>
        )}
        {(!props.issueId || form.notes || safe('subject')) && (
          <FormField label={t('issue.files')}>
            <FileUpload
              multiple
              value={files}
              onChange={(e) => setFiles(e.detail.value)}
              showFileSize
              tokenLimit={5}
              i18nStrings={{
                uploadButtonText: (m) => (m ? t('attachment.choose') : t('attachment.choose')),
                dropzoneText: () => t('attachment.drop'),
                removeFileAriaLabel: (i) => `${t('attachment.remove')} ${i + 1}`,
                limitShowFewer: t('attachment.fewer'),
                limitShowMore: t('attachment.more'),
                errorIconAriaLabel: t('error.internal'),
              }}
            />
          </FormField>
        )}
        {form.watchers.length > 0 &&
          field('watcher_user_ids', t('issue.watchers'),
            <Multiselect
              selectedOptions={form.watchers.filter((w) => ((params.watcher_user_ids as string[]) ?? []).includes(w.id))
                .map((w) => ({ value: w.id, label: w.name }))}
              options={form.watchers.map((w) => ({ value: w.id, label: w.name }))}
              placeholder={t('issues.choose')}
              onChange={(e) => set('watcher_user_ids', e.detail.selectedOptions.map((o) => o.value ?? ''))}
            />)}
        {props.issueId && form.notes &&
          field('notes', t('issue.form.notes'), <TextEditor value={value('notes')} rows={4} onChange={(v) => set('notes', v)} issueId={props.issueId} />)}
        {props.issueId && form.privateNotes && (
          <Checkbox checked={value('private_notes') === '1'} onChange={(e) => set('private_notes', e.detail.checked ? '1' : '0')}>
            {t('issue.privateNotes')}
          </Checkbox>
        )}
      </SpaceBetween>
    </Form>
  );
}
