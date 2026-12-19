<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';

  import { api } from '../lib/api';
  import { t } from '../lib/boot';
  import { act, flag, id, label, listOf, type IssueStatus, type Named, type Tracker } from '../app/admin.ts';
  import AdminForm from '../app/AdminForm.svelte';
  import Checks from '../app/Checks.svelte';
  import { param } from '../app/crumbs.ts';
  import { saved, Saving } from '../app/saving.svelte.ts';

  /** New / edit tracker (/trackers/new?copy=id). */
  interface Detail {
    tracker: Tracker;
    customFieldIds: number[];
    projectIds: number[];
    statuses: IssueStatus[];
    projects: (Named & { depth: number })[];
    trackers: Tracker[];
    coreFields: string[];
    customFields: Named[];
  }

  const copy = param('copy');
  let d = $state<Detail>();
  let enabled = $state<string[]>([]);
  let copyWorkflow = $state(copy ?? '');
  const saving = new Saving();
  const err = saving.err;

  void act(async () => {
    const r = await api.get<Detail>(id === null ? `/api/admin/trackers/new${copy ? `?copy=${encodeURIComponent(copy)}` : ''}` : `/api/admin/trackers/${id}`);
    enabled = r.coreFields.filter((f) => !r.tracker.disabledCoreFields.includes(f));
    d = r;
  });

  const save = () => saving.run(async () => {
    const { tracker: x, customFieldIds, projectIds } = d!;
    const body = {
      tracker: {
        name: x.name ?? '', default_status_id: String(x.defaultStatusId ?? ''), description: x.description ?? '',
        is_in_roadmap: flag(x.isInRoadmap), private_by_default: flag(x.privateByDefault), core_fields: listOf(enabled),
        custom_field_ids: listOf(customFieldIds), project_ids: listOf(projectIds),
      },
      ...(id === null && copyWorkflow ? { copy_workflow_from: copyWorkflow } : {}),
    };
    await (id === null ? api.post('/api/admin/trackers', body) : api.put(`/api/admin/trackers/${id}`, body));
    saved('/trackers');
  });
</script>

<AdminForm crumb={{ text: t('admin.trackers'), href: '/trackers' }} title={id === null ? t('admin.trackerNew') : d?.tracker.name ?? ''} {saving} ready={!!d} onsave={save}>
  {#if d}
    <div class="card ttkt-columns">
      <div class="stack">
        <Field label={label('name')} error={err('name')}><input bind:value={d.tracker.name} /></Field>
        <Field label={label('default_status_id')} error={err('default_status_id', 'default_status')}>
          <select bind:value={d.tracker.defaultStatusId}>{#if d.tracker.defaultStatusId === null}<option value={null}></option>{/if}{#each d.statuses as s (s.id)}<option value={s.id}>{s.name}</option>{/each}</select>
        </Field>
        <Field label={label('description')} error={err('description')}><textarea rows="3" bind:value={d.tracker.description}></textarea></Field>
        <label class="check"><input type="checkbox" bind:checked={d.tracker.isInRoadmap} />{label('is_in_roadmap')}</label>
        <label class="check"><input type="checkbox" bind:checked={d.tracker.privateByDefault} />{label('private_by_default')}</label>
        <Field label={t('admin.standardFields')} group><Checks items={d.coreFields.map((f) => ({ id: f, name: label(f) }))} bind:value={enabled} /></Field>
        <Field label={t('admin.customFields')} group><Checks items={d.customFields} bind:value={d.customFieldIds} /></Field>
        {#if id === null}
          <Field label={t('admin.copyWorkflowFrom')}><select bind:value={copyWorkflow}><option value=""></option>{#each d.trackers as x (x.id)}<option value={String(x.id)}>{x.name}</option>{/each}</select></Field>
        {/if}
      </div>
      <Field label={t('admin.projects')} group><Checks items={d.projects} bind:value={d.projectIds} /></Field>
    </div>
  {/if}
</AdminForm>
