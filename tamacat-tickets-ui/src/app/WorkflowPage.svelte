<script lang="ts">
  import type { Snippet } from 'svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';
  import Tabs from '@tamacat/svelte-ui/Tabs.svelte';

  import { t, url } from '../lib/boot';
  import { label, roleName } from './admin.ts';
  import AdminShell from './AdminShell.svelte';
  import Checks from './Checks.svelte';
  import { query, selection, type WorkflowData } from './workflow-data.ts';

  /** The frame of the workflow pages: their tabs, and the trackers and roles whose workflow is shown. */
  let { active, data, children }: { active: '/workflows' | '/workflows/permissions' | '/workflows/copy'; data: WorkflowData | undefined; children: Snippet } = $props();

  const TABS = { '/workflows': 'admin.workflowTransitions', '/workflows/permissions': 'admin.workflowFields', '/workflows/copy': 'admin.workflowCopy' };
  let trackers = $state(selection.trackers);
  let roles = $state(selection.roles);
  let used = $state(selection.used);
</script>

<AdminShell title={t('admin.workflows')} path={[{ text: t('admin.workflows'), href: '/workflows' }, ...(active === '/workflows' ? [] : [{ text: t(TABS[active]), href: active }])]}>
  <Tabs tabs={Object.entries(TABS).map(([id, key]) => ({ id, label: t(key) }))} {active} onchange={(id) => (window.location.href = url(id))} />
  {#if !data}
    <Spinner />
  {:else}
    {#if active !== '/workflows/copy'}
      <form class="card ttkt-pad" onsubmit={(e) => { e.preventDefault(); window.location.href = url(`${active}?${query(trackers, roles, used)}`); }}>
        <div class="grid-2">
          <Field label={label('tracker_ids')} group><Checks columns items={data.trackers.map((x) => ({ id: String(x.id), name: x.name ?? '' }))} bind:value={trackers} /></Field>
          <Field label={label('role_ids')} group><Checks columns items={data.roles.map((x) => ({ id: String(x.id), name: roleName(x) }))} bind:value={roles} /></Field>
        </div>
        <div class="row">
          <button type="submit" disabled={trackers.length === 0 || roles.length === 0}>{t('common.edit')}</button>
          <label class="check"><input type="checkbox" bind:checked={used} />{t('admin.usedStatusesOnly')}</label>
        </div>
      </form>
    {/if}
    {@render children()}
  {/if}
</AdminShell>
