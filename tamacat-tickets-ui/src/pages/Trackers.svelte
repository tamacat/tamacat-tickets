<script lang="ts">
  import { api } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { act, confirmDelete, label, moveTo, writable, type IssueStatus, type Tracker } from '../app/admin.ts';
  import AdminShell from '../app/AdminShell.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import MoveButtons from '../app/MoveButtons.svelte';
  import ServerTable from '../app/ServerTable.svelte';

  /** Trackers (Redmine: /trackers). */
  let trackers = $state.raw<Tracker[]>();
  let statuses = $state.raw<IssueStatus[]>([]);
  const load = () => act(async () => {
    trackers = (await api.get<{ trackers: Tracker[] }>('/api/admin/trackers')).trackers;
  });
  void load();
  void act(async () => {
    statuses = (await api.get<{ statuses: IssueStatus[] }>('/api/admin/issue_statuses')).statuses;
  });

  const remove = (x: Tracker) => confirmDelete(x.name ?? '', async () => {
    await api.del(`/api/admin/trackers/${x.id}`);
    flash('ok', t('admin.deleted'));
    await load();
  });
</script>

{#snippet nameCell(x: Tracker)}<a href={url(`/trackers/${x.id}/edit`)}>{x.name}</a>{/snippet}
{#snippet sortCell(x: Tracker)}<MoveButtons position={x.position} count={trackers!.length} onmove={(p) => void moveTo(`/api/admin/trackers/${x.id}`, 'tracker', p, load)} />{/snippet}
{#snippet actionsCell(x: Tracker)}<button type="button" class="ghost" disabled={!writable} onclick={() => remove(x)}>{t('common.delete')}</button>{/snippet}

<AdminShell title={t('admin.trackers')} count={trackers?.length} path={[{ text: t('admin.trackers'), href: '/trackers' }]}>
  {#snippet actions()}
    <a class="button" href={url('/trackers/fields')}>{t('admin.fieldsSummary')}</a>
    {#if writable}<a class="button primary" href={url('/trackers/new')}>{t('admin.trackerNew')}</a>{/if}
  {/snippet}
  <div class="card ttkt-list">
    <ServerTable rows={trackers ?? []} empty={t(trackers ? 'admin.none' : 'common.loading')} columns={[
      { id: 'name', header: label('name'), cell: nameCell, rowHeader: true },
      { id: 'status', header: label('default_status_id'), text: (x) => statuses.find((s) => s.id === x.defaultStatusId)?.name ?? '' },
      { id: 'description', header: label('description'), text: (x) => x.description ?? '' },
      { id: 'sort', header: t('admin.sort'), cell: sortCell },
      { id: 'actions', header: '', cell: actionsCell, end: true },
    ]} />
  </div>
</AdminShell>
