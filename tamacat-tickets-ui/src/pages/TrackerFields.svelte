<script lang="ts">
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api } from '../lib/api';
  import { t } from '../lib/boot';
  import { act, label, listOf, writable, type Named, type Tracker } from '../app/admin.ts';
  import AdminShell from '../app/AdminShell.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import { Saving } from '../app/saving.svelte.ts';

  /** Fields of the trackers as a table (Redmine: /trackers/fields). */
  let d = $state.raw<{ trackers: Tracker[]; coreFields: string[]; customFields: Named[]; customFieldIds: Record<string, number[]> }>();
  let core = $state<Record<number, string[]>>({});
  let custom = $state<Record<number, number[]>>({});
  const saving = new Saving();

  async function load() {
    const r = await api.get<NonNullable<typeof d>>('/api/admin/trackers/fields');
    core = Object.fromEntries(r.trackers.map((x) => [x.id, r.coreFields.filter((f) => !x.disabledCoreFields.includes(f))]));
    custom = Object.fromEntries(r.trackers.map((x) => [x.id, r.customFieldIds[x.id] ?? []]));
    d = r;
  }
  void act(load);

  const save = () => saving.run(async () => {
    await api.put('/api/admin/trackers/fields', { trackers: Object.fromEntries(d!.trackers.map((x) => [String(x.id), { core_fields: listOf(core[x.id]), custom_field_ids: listOf(custom[x.id]) }])) });
    flash('ok', t('common.saved'));
    await load();
  });
</script>

<AdminShell title={t('admin.fieldsSummary')} path={[{ text: t('admin.trackers'), href: '/trackers' }, { text: t('admin.fieldsSummary'), href: '/trackers/fields' }]}>
  {#snippet actions()}<button type="button" class="primary" disabled={!d || saving.busy || !writable} onclick={save}>{t('common.save')}</button>{/snippet}
  {#if !d}
    <Spinner />
  {:else}
    <div class="card ttkt-scroll">
      <table class="ttkt-matrix">
        <thead><tr><th></th>{#each d.trackers as x (x.id)}<th scope="col">{x.name}</th>{/each}</tr></thead>
        <tbody>
          <tr><th colspan={d.trackers.length + 1} class="ttkt-matrix-group">{t('admin.standardFields')}</th></tr>
          {#each d.coreFields as f (f)}
            <tr><td>{label(f)}</td>{#each d.trackers as x (x.id)}<td class="ttkt-matrix-cell"><input type="checkbox" aria-label="{x.name}: {label(f)}" value={f} bind:group={core[x.id]} /></td>{/each}</tr>
          {/each}
          {#if d.customFields.length > 0}<tr><th colspan={d.trackers.length + 1} class="ttkt-matrix-group">{t('admin.customFields')}</th></tr>{/if}
          {#each d.customFields as c (c.id)}
            <tr><td>{c.name}</td>{#each d.trackers as x (x.id)}<td class="ttkt-matrix-cell"><input type="checkbox" aria-label="{x.name}: {c.name}" value={c.id} bind:group={custom[x.id]} /></td>{/each}</tr>
          {/each}
        </tbody>
      </table>
    </div>
  {/if}
</AdminShell>
