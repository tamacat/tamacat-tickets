<script lang="ts">
  import { tick } from 'svelte';

  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import MultiSelect from '@tamacat/svelte-ui/MultiSelect.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, ApiError, errorText, uploadFile } from '../lib/api';
  import { boot, t } from '../lib/boot';
  import FileInput from './FileInput.svelte';
  import TextEditor from './TextEditor.svelte';

  /**
   * The issue form (Redmine's issues/new and the edit part of issues/show): only the fields the user may
   * change, with the choices the server allows. Only changed values are sent.
   */
  let { issueId, project, copyFrom, onsaved, oncancel }: {
    issueId?: number;
    project?: string;
    /** the issue copied (T-209: Redmine's copy_from) */
    copyFrom?: string;
    onsaved: (id: number) => void;
    oncancel?: () => void;
  } = $props();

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
  const CHOICES = ['list', 'bool', 'enumeration', 'user', 'version'];
  const DONE: Option[] = Array.from({ length: 11 }, (_, i) => ({ id: String(i * 10), name: `${i * 10} %` }));

  /** A new issue's values given in the URL (Redmine's issue[tracker_id]=..., e.g. issue[fixed_version_id] from a version). */
  function urlParams(): Params {
    const entries: [string, string][] = [];
    new URLSearchParams(window.location.search).forEach((v, k) => {
      const m = k.match(/^issue\[([a-z_]+)\]$/);
      // not the object's own machinery ("issue[__proto__]")
      if (m && m[1] !== '__proto__' && m[1] !== 'constructor' && m[1] !== 'prototype') entries.push([m[1], v]);
    });
    // own properties only (no assignment through a name from the URL)
    return Object.fromEntries(entries);
  }

  let form = $state.raw<FormData | null>(null);
  // svelte-ignore state_referenced_locally
  let params = $state.raw<Params>(issueId ? {} : urlParams());
  let errors = $state.raw<Record<string, string>>({});
  let element = $state<HTMLFormElement>();
  let error = $state<string | null>(null);
  let saving = $state(false);
  let files = $state.raw<File[]>([]);
  let copy = $state({ link_copy: true, copy_attachments: true, copy_subtasks: true });
  let asked = 0;

  async function load() {
    const n = ++asked;
    try {
      const f = await api.post<FormData>('/api/issues/form', {
        issueId: issueId ?? null,
        issue: issueId ? params : { project_id: project, ...params },
        ...(copyFrom ? { copy_from: copyFrom } : {}),
      });
      if (n === asked) form = f;
    } catch (e) {
      if (n === asked) error = errorText(e);
    }
  }
  void load();

  const safe = (f: string) => form?.safe.includes(f) ?? false;
  const help = (f: string) => (form?.required.includes(f) ? t('issue.form.required') : undefined);
  const err = (f: string) => (errors[f] ? t(errors[f]) : undefined);

  function value(f: string): string {
    if (f in params) return String(params[f] ?? '');
    const v = form?.values[f];
    return v == null ? '' : String(v);
  }

  function set(f: string, v: unknown) {
    params = { ...params, [f]: v };
    if (REFRESH.has(f)) void load();
  }

  function cfValue(cf: FieldDef): string | string[] {
    const changed = (params.custom_field_values as Record<string, string | string[]> | undefined)?.[String(cf.id)];
    return changed ?? cf.value ?? (cf.multiple ? [] : '');
  }

  const cfList = (cf: FieldDef): string[] => {
    const v = cfValue(cf);
    return Array.isArray(v) ? v : v ? [v] : [];
  };

  const setCf = (cf: FieldDef, v: string | string[]) =>
    set('custom_field_values', { ...((params.custom_field_values as object) ?? {}), [String(cf.id)]: v });

  const cfOptions = (cf: FieldDef) =>
    cf.options.map((o) => ({ value: o.id, label: cf.format === 'bool' ? t(o.id === '1' ? 'common.yes' : 'common.no') : o.name }));

  async function submit(ev: SubmitEvent) {
    ev.preventDefault();
    if (saving || !form) return;
    saving = true;
    errors = {};
    error = null;
    const issue: Params = { ...params };
    try {
      if (files.length > 0) {
        const uploads = [];
        for (const f of files) uploads.push({ token: (await uploadFile(f)).token, filename: f.name });
        issue.uploads = uploads;
      }
    } catch (e) {
      error = `${t('issue.files')}: ${errorText(e)}`;
      saving = false;
      return;
    }
    try {
      const r = issueId
        ? await api.put<{ id: number }>(`/api/issues/${issueId}`, { issue: { ...issue, lock_version: String(form.lockVersion) } })
        : await api.post<{ id: number }>('/api/issues', {
            issue: { project_id: project, ...issue },
            ...(copyFrom
              ? {
                  copy_from: copyFrom,
                  link_copy: copy.link_copy ? '1' : '0',
                  copy_attachments: copy.copy_attachments ? '1' : '0',
                  copy_subtasks: copy.copy_subtasks ? '1' : '',
                }
              : {}),
          });
      onsaved(r.id);
    } catch (e) {
      if (e instanceof ApiError && Object.keys(e.fields).length > 0) {
        errors = e.fields;
        error = t('issue.form.invalid');
        // the form is long: to the first invalid field
        await tick();
        element?.querySelector('.field > .error')?.closest('.field')?.querySelector<HTMLElement>('input, select, textarea, button')?.focus();
      } else if (e instanceof ApiError && e.status === 409) {
        error = t('error.issue.stale');
      } else {
        error = errorText(e);
      }
    }
    saving = false;
  }
</script>

{#snippet select(name: string, label: string, options: Option[], none: boolean)}
  {@const current = value(name)}
  <Field {label} help={help(name)} error={err(name)}>
    <select value={current} onchange={(e) => set(name, e.currentTarget.value)}>
      {#if none}<option value="">{t('issue.form.none')}</option>{:else if !options.some((o) => o.id === current)}<option value={current}></option>{/if}
      {#each options as o (o.id)}<option value={o.id}>{o.name}</option>{/each}
    </select>
  </Field>
{/snippet}

{#snippet input(name: string, label: string, type: string, placeholder?: string)}
  <Field {label} help={help(name)} error={err(name)}><input {type} {placeholder} value={value(name)} oninput={(e) => set(name, e.currentTarget.value)} /></Field>
{/snippet}

{#snippet custom(cf: FieldDef)}
  {@const help = [cf.required ? t('issue.form.required') : '', cf.description ?? ''].filter(Boolean).join(' - ')}
  <Field label={cf.name} {help} error={err(`custom_field_values.${cf.id}`)} group={cf.multiple}>
    {#if cf.format === 'text'}
      <textarea rows={cf.fullWidth ? 6 : 3} value={String(cfValue(cf))} oninput={(e) => setCf(cf, e.currentTarget.value)}></textarea>
    {:else if cf.options.length > 0 || CHOICES.includes(cf.format)}
      {#if cf.multiple}
        <MultiSelect label={cf.name} options={cfOptions(cf)} values={cfList(cf)} placeholder={t('issues.choose')} empty={t('select.noMatch')} onchange={(v) => setCf(cf, v)} />
      {:else}
        <select value={String(cfValue(cf))} onchange={(e) => setCf(cf, e.currentTarget.value)}>
          <option value="">{t('issue.form.none')}</option>
          {#each cfOptions(cf) as o (o.value)}<option value={o.value}>{o.label}</option>{/each}
        </select>
      {/if}
    {:else}
      <input type={cf.format === 'date' ? 'date' : 'text'} value={String(cfValue(cf))} oninput={(e) => setCf(cf, e.currentTarget.value)} />
    {/if}
  </Field>
{/snippet}

{#if !form}
  {#if error}<Alert tone="bad">{error}</Alert>{:else}<Spinner />{/if}
{:else}
  <form bind:this={element} class="stack" onsubmit={submit} novalidate>
    {#if safe('project_id') && (issueId || copyFrom) && form.projects.length > 0}{@render select('project_id', t('field.project'), form.projects, false)}{/if}
    {#if safe('tracker_id')}{@render select('tracker_id', t('field.tracker'), form.trackers, false)}{/if}
    {#if safe('subject')}{@render input('subject', t('field.subject'), 'text')}{/if}
    {#if safe('description')}
      <Field label={t('field.description')} help={help('description')} error={err('description')} group>
        <TextEditor label={t('field.description')} value={value('description')} rows={8} onchange={(v) => set('description', v)} {issueId} {project} />
      </Field>
    {/if}
    {#if safe('is_private')}
      <label class="check"><input type="checkbox" checked={['true', '1'].includes(value('is_private'))} onchange={(e) => set('is_private', e.currentTarget.checked ? '1' : '0')} />{t('field.private')}</label>
    {/if}
    <div class="columns">
      <div class="stack">
        {#if safe('status_id')}{@render select('status_id', t('field.status'), form.statuses, false)}{/if}
        {#if safe('priority_id')}{@render select('priority_id', t('field.priority'), form.priorities, false)}{/if}
        {#if safe('assigned_to_id')}{@render select('assigned_to_id', t('field.assignedTo'), form.assignees, true)}{/if}
        {#if safe('category_id') && form.categories.length > 0}{@render select('category_id', t('field.category'), form.categories, true)}{/if}
        {#if safe('fixed_version_id') && form.versions.length > 0}{@render select('fixed_version_id', t('field.fixedVersion'), form.versions, true)}{/if}
      </div>
      <div class="stack">
        {#if safe('parent_issue_id')}{@render input('parent_issue_id', t('field.parent'), 'text', '#')}{/if}
        {#if safe('start_date')}{@render input('start_date', t('field.startDate'), 'date')}{/if}
        {#if safe('due_date')}{@render input('due_date', t('field.dueDate'), 'date')}{/if}
        {#if safe('estimated_hours')}{@render input('estimated_hours', t('field.estimatedHours'), 'text')}{/if}
        {#if safe('done_ratio')}{@render select('done_ratio', t('field.doneRatio'), DONE, false)}{/if}
      </div>
    </div>
    {#if form.customFields.some((f) => !f.fullWidth)}
      <div class="columns">{#each form.customFields.filter((f) => !f.fullWidth) as cf (cf.id)}{@render custom(cf)}{/each}</div>
    {/if}
    {#each form.customFields.filter((f) => f.fullWidth) as cf (cf.id)}{@render custom(cf)}{/each}
    {#if copyFrom}
      <div class="row">
        <label class="check"><input type="checkbox" bind:checked={copy.link_copy} />{t('issue.copy.link_copy')}</label>
        <label class="check"><input type="checkbox" bind:checked={copy.copy_attachments} />{t('issue.copy.copy_attachments')}</label>
        <label class="check"><input type="checkbox" bind:checked={copy.copy_subtasks} />{t('issue.copy.copy_subtasks')}</label>
      </div>
    {/if}
    {#if !issueId || form.notes || safe('subject')}
      <Field label={t('issue.files')} group><FileInput label={t('issue.files')} {files} onchange={(f) => (files = f)} /></Field>
    {/if}
    {#if form.watchers.length > 0}
      <Field label={t('issue.watchers')} help={help('watcher_user_ids')} error={err('watcher_user_ids')} group>
        <MultiSelect label={t('issue.watchers')} options={form.watchers.map((w) => ({ value: w.id, label: w.name }))} values={(params.watcher_user_ids as string[]) ?? []}
          placeholder={t('issues.choose')} onchange={(v) => set('watcher_user_ids', v)} />
      </Field>
    {/if}
    {#if issueId && form.notes}
      <Field label={t('issue.form.notes')} error={err('notes')} group>
        <TextEditor label={t('issue.form.notes')} value={value('notes')} rows={4} onchange={(v) => set('notes', v)} {issueId} />
      </Field>
    {/if}
    {#if issueId && form.privateNotes}
      <label class="check"><input type="checkbox" checked={value('private_notes') === '1'} onchange={(e) => set('private_notes', e.currentTarget.checked ? '1' : '0')} />{t('issue.privateNotes')}</label>
    {/if}
    {#if error}<Alert tone="bad">{error}</Alert>{/if}
    <div class="row">
      <button type="submit" class="primary" disabled={saving || boot.readOnly}>{t(issueId ? 'issue.form.submit' : 'issue.form.create')}</button>
      {#if oncancel}<button type="button" onclick={oncancel}>{t('common.cancel')}</button>{/if}
    </div>
  </form>
{/if}

<style>
  .columns {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(280px, 100%), 1fr));
    gap: 12px 24px;
    align-items: start;
  }
  textarea {
    resize: vertical;
  }
</style>
