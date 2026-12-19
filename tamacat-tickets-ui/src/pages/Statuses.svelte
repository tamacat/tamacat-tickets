<script lang="ts">
  import { api } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { act, confirmDelete, label, moveTo, tick, writable, type IssueStatus } from '../app/admin.ts';
  import AdminShell from '../app/AdminShell.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import MoveButtons from '../app/MoveButtons.svelte';
  import ServerTable from '../app/ServerTable.svelte';

  /** Issue statuses (Redmine: /issue_statuses). */
  let data = $state.raw<{ statuses: IssueStatus[]; doneRatioByStatus: boolean }>();
  const load = () => act(async () => {
    data = await api.get('/api/admin/issue_statuses');
  });
  void load();

  const remove = (s: IssueStatus) => confirmDelete(s.name, async () => {
    await api.del(`/api/admin/issue_statuses/${s.id}`);
    flash('ok', t('admin.deleted'));
    await load();
  });

  const updateRatios = () => act(async () => {
    const { ok } = await api.post<{ ok: boolean }>('/api/admin/issue_statuses/update_issue_done_ratio');
    flash(ok ? 'ok' : 'bad', t(ok ? 'admin.doneRatioUpdated' : 'admin.doneRatioNotUpdated'));
  });
</script>

{#snippet nameCell(s: IssueStatus)}<a href={url(`/issue_statuses/${s.id}/edit`)}>{s.name}</a>{/snippet}
{#snippet sortCell(s: IssueStatus)}<MoveButtons position={s.position} count={data!.statuses.length} onmove={(p) => void moveTo(`/api/admin/issue_statuses/${s.id}`, 'issue_status', p, load)} />{/snippet}
{#snippet actionsCell(s: IssueStatus)}<button type="button" class="ghost" disabled={!writable} onclick={() => remove(s)}>{t('common.delete')}</button>{/snippet}

<AdminShell title={t('admin.issueStatuses')} count={data?.statuses.length} path={[{ text: t('admin.issueStatuses'), href: '/issue_statuses' }]}>
  {#snippet actions()}
    {#if data?.doneRatioByStatus}<button type="button" disabled={!writable} onclick={updateRatios}>{t('admin.updateDoneRatio')}</button>{/if}
    {#if writable}<a class="button primary" href={url('/issue_statuses/new')}>{t('admin.statusNew')}</a>{/if}
  {/snippet}
  <div class="card ttkt-list">
    <ServerTable rows={data?.statuses ?? []} empty={t(data ? 'admin.none' : 'common.loading')} columns={[
      { id: 'name', header: label('name'), cell: nameCell, rowHeader: true },
      { id: 'description', header: label('description'), text: (s) => s.description ?? '' },
      ...(data?.doneRatioByStatus ? [{ id: 'ratio', header: label('default_done_ratio'), text: (s: IssueStatus) => (s.defaultDoneRatio === null ? '' : `${s.defaultDoneRatio}%`) }] : []),
      { id: 'closed', header: label('is_closed'), text: (s) => tick(s.isClosed) },
      { id: 'sort', header: t('admin.sort'), cell: sortCell },
      { id: 'actions', header: '', cell: actionsCell, end: true },
    ]} />
  </div>
</AdminShell>
