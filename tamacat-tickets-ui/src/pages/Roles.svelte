<script lang="ts">
  import { api } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { act, confirmDelete, failed, label, roleName, writable, type Role } from '../app/admin.ts';
  import AdminShell from '../app/AdminShell.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import MoveButtons from '../app/MoveButtons.svelte';
  import ServerTable from '../app/ServerTable.svelte';
  import Sudo from '../app/Sudo.svelte';

  /** Roles (Redmine: /roles). */
  let roles = $state.raw<Role[]>();
  let sudo: Sudo;
  const custom = $derived((roles ?? []).filter((r) => r.builtin === 0));
  const load = () => act(async () => {
    roles = (await api.get<{ roles: Role[] }>('/api/admin/roles')).roles;
  });
  void load();

  const move = (r: Role, position: number) => act(() => sudo.run(async (password) => {
    await api.put(`/api/admin/roles/${r.id}`, { password: password ?? null, role: { position } });
    await load();
  }));

  const remove = (r: Role) => confirmDelete(roleName(r), () => sudo.run(async (password) => {
    await api.del(`/api/admin/roles/${r.id}`, { password: password ?? null });
    flash('ok', t('admin.deleted'));
    await load();
  }));
</script>

{#snippet nameCell(r: Role)}<a class:builtin={r.builtin} href={url(`/roles/${r.id}/edit`)}>{roleName(r)}</a>{/snippet}
{#snippet sortCell(r: Role)}{#if !r.builtin}<MoveButtons position={custom.indexOf(r) + 1} count={custom.length} onmove={(p) => move(r, p)} />{/if}{/snippet}
{#snippet actionsCell(r: Role)}
  {#if !r.builtin && writable}<a class="button ghost" href={url(`/roles/new?copy=${r.id}`)}>{t('admin.copy')}</a><button type="button" class="ghost" onclick={() => remove(r)}>{t('common.delete')}</button>{/if}
{/snippet}

<AdminShell title={t('admin.roles')} count={roles?.length} path={[{ text: t('admin.roles'), href: '/roles' }]}>
  {#snippet actions()}
    <a class="button" href={url('/roles/permissions')}>{t('admin.permissionsReport')}</a>
    {#if writable}<a class="button primary" href={url('/roles/new')}>{t('admin.roleNew')}</a>{/if}
  {/snippet}
  <div class="card ttkt-list">
    <ServerTable rows={roles ?? []} empty={t(roles ? 'admin.none' : 'common.loading')} columns={[
      { id: 'name', header: label('name'), cell: nameCell, rowHeader: true },
      { id: 'sort', header: t('admin.sort'), cell: sortCell },
      { id: 'actions', header: '', cell: actionsCell, nowrap: true, end: true },
    ]} />
  </div>
</AdminShell>
<Sudo bind:this={sudo} onerror={failed} />

<style>
  .builtin {
    font-style: italic;
  }
</style>
