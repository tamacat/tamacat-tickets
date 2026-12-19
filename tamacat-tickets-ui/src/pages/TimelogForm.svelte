<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, ApiError, errorText, fieldError } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import CustomFields, { type CustomField } from '../app/CustomFields.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import Shell from '../app/Shell.svelte';
  import { crumbs, route, type Entry, type ProjectRef, type Ref } from '../app/timelog-data.ts';

  /** Logging time, or a changed entry. */
  interface FormData {
    project?: ProjectRef;
    issue?: { id: number; subject: string; tracker: string };
    timeEntry?: Entry;
    activities: Ref[];
    defaultActivityId: number | null;
    users: Ref[];
    otherUsers: boolean;
    customFields: (CustomField & { defaultValue: string | null })[];
    projects: ProjectRef[];
    today: string;
  }

  const title = t(route.id ? 'timelog.edit' : 'timelog.log');
  let data = $state.raw<FormData | null>(null);
  let project = $state(route.project ?? '');
  let f = $state({ issueId: route.issueId ? String(route.issueId) : '', spentOn: '', hours: '', activityId: '', userId: '', comments: '' });
  let custom = $state.raw<Record<string, string>>({});
  let error = $state.raw<unknown>(null);
  let saving = $state(false);

  async function load(init: boolean) {
    const p = new URLSearchParams();
    if (route.id) p.set('id', String(route.id));
    else if (route.issueId) p.set('issue_id', String(route.issueId));
    else if (project) p.set('project', project);
    try {
      const d = await api.get<FormData>(`/api/time_entries/form?${p}`);
      const e = d.timeEntry;
      if (init) {
        f.spentOn = e ? e.spentOn : d.today;
        f.hours = e ? String(e.hours) : '';
        f.comments = e?.comments ?? '';
        f.userId = String(e ? e.user.id : boot.user?.id ?? '');
        if (e?.issue) f.issueId = String(e.issue.id);
        if (d.project) project = d.project.identifier;
        custom = Object.fromEntries(d.customFields.map((x) => [String(x.id), x.defaultValue ?? '']));
      }
      f.activityId = String(init && e ? e.activity.id : d.defaultActivityId ?? '');
      data = d;
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load(true);

  async function save(ev: SubmitEvent) {
    ev.preventDefault();
    if (saving) return;
    saving = true;
    error = null;
    const time_entry: Record<string, unknown> = { issue_id: f.issueId, spent_on: f.spentOn, hours: f.hours, activity_id: f.activityId, comments: f.comments };
    if (data?.otherUsers) time_entry.user_id = f.userId;
    if (Object.keys(custom).length > 0) time_entry.custom_field_values = custom;
    if (!route.issueId && !route.id) time_entry.project_id = project;
    try {
      await (route.id ? api.put(`/api/time_entries/${route.id}`, { time_entry }) : api.post('/api/time_entries', { project: route.issueId ? null : project || null, time_entry }));
      const key = data?.project?.identifier ?? project;
      window.location.href = url(key ? `${projectPath(key)}/time_entries` : '/time_entries');
    } catch (e) {
      error = e;
      saving = false;
    }
  }

  const general = $derived.by(() => {
    if (!error) return undefined;
    if (error instanceof ApiError && Object.keys(error.fields).length > 0) return t(error.fields.base ?? 'timelog.invalid');
    return errorText(error);
  });
</script>

{#snippet options(list: Ref[], value: string)}
  {#if !list.some((x) => String(x.id) === value)}<option value={value} disabled>{t('issues.choose')}</option>{/if}
  {#each list as x (x.id)}<option value={String(x.id)}>{x.name}</option>{/each}
{/snippet}

<Shell active="/projects" {title} path={crumbs(data?.project, [{ text: title, href: '#' }])}>
  {#if !data}
    <Spinner />
  {:else}
    <form class="card stack narrow" novalidate onsubmit={save}>
      {#if !route.issueId && !route.id}
        <Field label={t('field.project')} error={fieldError(error, 'project_id')}>
          <select bind:value={project} onchange={() => void load(false)}>
            <option value="" disabled>{t('timelog.chooseProject')}</option>
            {#each data.projects as p (p.id)}<option value={p.identifier}>{p.name}</option>{/each}
          </select>
        </Field>
      {/if}
      <Field label={t('timelog.issue')} error={fieldError(error, 'issue_id')} help={data.issue ? `${data.issue.tracker} #${data.issue.id}: ${data.issue.subject}` : undefined}><input bind:value={f.issueId} placeholder="#" /></Field>
      {#if data.otherUsers}<Field label={t('field.user')} error={fieldError(error, 'user_id')}><select bind:value={f.userId}>{@render options(data.users, f.userId)}</select></Field>{/if}
      <Field label={t('timelog.date')} error={fieldError(error, 'spent_on')}><input type="date" bind:value={f.spentOn} /></Field>
      <Field label={t('timelog.hours')} error={fieldError(error, 'hours')} help={t('timelog.hoursHelp')}><input bind:value={f.hours} /></Field>
      <Field label={t('timelog.comments')} error={fieldError(error, 'comments')}><input bind:value={f.comments} /></Field>
      <Field label={t('timelog.activity')} error={fieldError(error, 'activity_id')}><select bind:value={f.activityId}>{@render options(data.activities, f.activityId)}</select></Field>
      <CustomFields fields={data.customFields} values={custom} {error} onchange={(v) => (custom = v)} />
      {#if general}<Alert tone="bad">{general}</Alert>{/if}
      <div class="row">
        <button type="submit" class="primary" disabled={saving}>{t(route.id ? 'common.save' : 'timelog.create')}</button>
        <button type="button" onclick={() => window.history.back()}>{t('common.cancel')}</button>
      </div>
    </form>
  {/if}
</Shell>

<style>
  form {
    padding: 16px;
  }
</style>
