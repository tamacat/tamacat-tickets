<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';

  import { api } from '../lib/api';
  import { t } from '../lib/boot';
  import { act, label, roleName, writable } from '../app/admin.ts';
  import Checks from '../app/Checks.svelte';
  import ErrorSummary from '../app/ErrorSummary.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import { Saving } from '../app/saving.svelte.ts';
  import type { WorkflowData } from '../app/workflow-data.ts';
  import WorkflowPage from '../app/WorkflowPage.svelte';

  /** Copies the workflow of a tracker and/or role to others (Redmine: /workflows/copy). */
  let d = $state.raw<WorkflowData>();
  let tracker = $state('');
  let role = $state('');
  let trackers = $state<string[]>([]);
  let roles = $state<string[]>([]);
  const saving = new Saving();
  const allTrackers = $derived((d?.trackers ?? []).map((x) => ({ id: String(x.id), name: x.name ?? '' })));
  const allRoles = $derived((d?.roles ?? []).map((x) => ({ id: String(x.id), name: roleName(x) })));
  void act(async () => {
    d = await api.get('/api/admin/workflows');
  });

  const copy = () => saving.run(async () => {
    await api.post('/api/admin/workflows/copy', { source_tracker_id: tracker, source_role_id: role, target_tracker_ids: trackers, target_role_ids: roles });
    flash('ok', t('admin.workflowCopied'));
  });
</script>

{#snippet options(list: { id: string; name: string }[])}<option value="">{t('admin.any')}</option>{#each list as x (x.id)}<option value={x.id}>{x.name}</option>{/each}{/snippet}

<WorkflowPage active="/workflows/copy" data={d}>
  <ErrorSummary errors={saving.errors} />
  <div class="grid-2">
    <Section title={t('admin.copySource')}>
      <Field label={label('tracker_id')}><select bind:value={tracker}>{@render options(allTrackers)}</select></Field>
      <Field label={label('role_id')}><select bind:value={role}>{@render options(allRoles)}</select></Field>
    </Section>
    <Section title={t('admin.copyTarget')}>
      <Field label={label('tracker_ids')} group><Checks items={allTrackers} bind:value={trackers} /></Field>
      <Field label={label('role_ids')} group><Checks items={allRoles} bind:value={roles} /></Field>
    </Section>
  </div>
  <div><button type="button" class="primary" disabled={saving.busy || !writable} onclick={copy}>{t('admin.copy')}</button></div>
</WorkflowPage>
