<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Status from '@tamacat/svelte-ui/Status.svelte';

  import { api } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { act, confirmDelete, failed, label, tick, writable, type Group } from '../app/admin.ts';
  import AdminShell from '../app/AdminShell.svelte';
  import { param } from '../app/crumbs.ts';
  import { flash } from '../app/flash.svelte.ts';
  import ServerTable from '../app/ServerTable.svelte';
  import Sudo from '../app/Sudo.svelte';
  import { USER_STATUS, type User } from '../app/user-data.ts';

  /** Users (Redmine: /users), filtered by status, name and group. */
  let status = $state(param('status') ?? '1');
  let name = $state(param('name') ?? '');
  let group = $state(param('group_id') ?? '');
  let data = $state.raw<{ users: User[]; groups: Group[] }>();
  let sudo: Sudo;

  const load = () => act(async () => {
    data = await api.get(`/api/admin/users?${new URLSearchParams({ status, name, group_id: group })}`);
  });
  void load();

  const setStatus = (u: User, to: number) => act(() => sudo.run(async (password) => {
    await api.put(`/api/admin/users/${u.id}/status`, { password: password ?? null, status: to });
    flash('ok', t('common.saved'));
    await load();
  }));

  const remove = (u: User) => confirmDelete(u.login, () => sudo.run(async (password) => {
    await api.del(`/api/admin/users/${u.id}`, { password: password ?? null });
    flash('ok', t('admin.deleted'));
    await load();
  }), t('admin.confirmDeleteUser', { login: u.login }));
</script>

{#snippet loginCell(u: User)}<a href={url(`/users/${u.id}/edit`)}>{u.login}</a>{/snippet}
{#snippet statusCell(u: User)}<Status tone={u.status === 1 ? 'ok' : u.status === 2 ? 'warn' : 'off'}>{t(`admin.userStatus.${USER_STATUS[u.status]}`)}</Status>{/snippet}
{#snippet actionsCell(u: User)}
  {#if u.id !== boot.user?.id}
    {#if u.status === 1}<button type="button" class="ghost" disabled={!writable} onclick={() => setStatus(u, 3)}>{t('admin.lock')}</button>
    {:else}<button type="button" class="ghost" disabled={!writable} onclick={() => setStatus(u, 1)}>{t(u.status === 2 ? 'admin.activate' : 'admin.unlock')}</button>{/if}
    <button type="button" class="ghost" disabled={!writable} onclick={() => remove(u)}>{t('common.delete')}</button>
  {/if}
{/snippet}

<AdminShell title={t('admin.users')} count={data?.users.length} path={[{ text: t('admin.users'), href: '/users' }]}>
  {#snippet actions()}
    {#if writable}<a class="button" href={url('/users/imports/new')}>{t('import.button')}</a><a class="button primary" href={url('/users/new')}>{t('admin.userNew')}</a>{/if}
  {/snippet}
  <div class="card ttkt-list">
    <form class="ttkt-pad" onsubmit={(e) => { e.preventDefault(); void load(); }}>
      <div class="row">
        <Field label={label('status')}><select bind:value={status} onchange={load}><option value="">{t('admin.all')}</option>{#each [1, 2, 3] as s (s)}<option value={String(s)}>{t(`admin.userStatus.${USER_STATUS[s]}`)}</option>{/each}</select></Field>
        <Field label={t('admin.group')}><select bind:value={group} onchange={load}><option value=""></option>{#each data?.groups ?? [] as g (g.id)}<option value={String(g.id)}>{g.name}</option>{/each}</select></Field>
        <Field label={t('admin.userSearch')}><input type="search" bind:value={name} /></Field>
        <button type="submit">{t('common.apply')}</button>
      </div>
    </form>
    <ServerTable rows={data?.users ?? []} empty={t(data ? 'admin.none' : 'common.loading')} columns={[
      { id: 'login', header: label('login'), cell: loginCell, rowHeader: true },
      { id: 'firstname', header: label('firstname'), text: (u) => u.firstname },
      { id: 'lastname', header: label('lastname'), text: (u) => u.lastname },
      { id: 'mail', header: label('mail'), text: (u) => u.mail ?? '' },
      { id: 'admin', header: label('admin'), text: (u) => tick(u.admin) },
      { id: 'status', header: label('status'), cell: statusCell, nowrap: true },
      { id: 'created', header: label('created_on'), text: (u) => formatTime(u.createdOn), nowrap: true },
      { id: 'last', header: label('last_login_on'), text: (u) => formatTime(u.lastLoginOn), nowrap: true },
      { id: 'actions', header: '', cell: actionsCell, nowrap: true, end: true },
    ]} />
  </div>
</AdminShell>
<Sudo bind:this={sudo} onerror={failed} />

<style>
  form .row {
    align-items: flex-end;
  }
</style>
