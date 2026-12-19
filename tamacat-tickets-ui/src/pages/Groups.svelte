<script lang="ts">
  import { api } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { act, confirmDelete, failed, label, writable, type Group } from '../app/admin.ts';
  import AdminShell from '../app/AdminShell.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import ServerTable from '../app/ServerTable.svelte';
  import Sudo from '../app/Sudo.svelte';

  /** Groups (Redmine: /groups). */
  let groups = $state.raw<Group[]>();
  let sudo: Sudo;
  const load = () => act(async () => {
    groups = (await api.get<{ groups: Group[] }>('/api/admin/groups')).groups;
  });
  void load();

  const remove = (g: Group) => confirmDelete(g.name, () => sudo.run(async (password) => {
    await api.del(`/api/admin/groups/${g.id}`, { password: password ?? null });
    flash('ok', t('admin.deleted'));
    await load();
  }));
</script>

{#snippet nameCell(g: Group)}
  {#if g.type === 'Group'}<a href={url(`/groups/${g.id}/edit`)}>{g.name}</a>
  {:else}<i>{g.type === 'GroupAnonymous' ? t('admin.groupAnonymous') : g.type === 'GroupNonMember' ? t('admin.groupNonMember') : g.name}</i>{/if}
{/snippet}
{#snippet actionsCell(g: Group)}{#if g.type === 'Group'}<button type="button" class="ghost" disabled={!writable} onclick={() => remove(g)}>{t('common.delete')}</button>{/if}{/snippet}

<AdminShell title={t('admin.groups')} count={groups?.length} path={[{ text: t('admin.groups'), href: '/groups' }]}>
  {#snippet actions()}{#if writable}<a class="button primary" href={url('/groups/new')}>{t('admin.groupNew')}</a>{/if}{/snippet}
  <div class="card ttkt-list">
    <ServerTable rows={groups ?? []} empty={t(groups ? 'admin.none' : 'common.loading')} columns={[
      { id: 'name', header: label('name'), cell: nameCell, rowHeader: true },
      { id: 'users', header: t('admin.users'), text: (g) => (g.type === 'Group' ? String(g.userIds.length) : '') },
      { id: 'actions', header: '', cell: actionsCell, end: true },
    ]} />
  </div>
</AdminShell>
<Sudo bind:this={sudo} onerror={failed} />
