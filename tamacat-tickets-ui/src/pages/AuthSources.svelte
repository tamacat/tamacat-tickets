<script lang="ts">
  import { api } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { act, confirmDelete, failed, label, msg, tick, writable } from '../app/admin.ts';
  import AdminShell from '../app/AdminShell.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import ServerTable from '../app/ServerTable.svelte';
  import Sudo from '../app/Sudo.svelte';

  /** LDAP authentication (Redmine: /auth_sources, T-404). */
  interface Row {
    id: number;
    name: string;
    host: string;
    port: number;
    ldapMode: string;
    ontheflyRegister: boolean;
    users: number;
  }

  let items = $state.raw<Row[]>();
  let sudo: Sudo;
  const load = () => act(async () => {
    items = (await api.get<{ authSources: Row[] }>('/api/admin/auth_sources')).authSources;
  });
  void load();

  const test = (a: Row) => act(async () => {
    const r = await api.post<{ ok: boolean; error?: string }>(`/api/admin/auth_sources/${a.id}/test_connection`);
    if (r.ok) flash('ok', t('admin.authSource.connectionOk'));
    else flash('bad', `${t('admin.authSource.connectionFailed')}: ${r.error?.startsWith('error.') ? msg(r.error) : r.error ?? ''}`);
  });

  const remove = (a: Row) => confirmDelete(a.name, () => sudo.run(async (password) => {
    await api.del(`/api/admin/auth_sources/${a.id}`, { password: password ?? null });
    flash('ok', t('admin.deleted'));
    await load();
  }));
</script>

{#snippet nameCell(a: Row)}<a href={url(`/auth_sources/${a.id}/edit`)}>{a.name}</a>{/snippet}
{#snippet actionsCell(a: Row)}
  <button type="button" class="ghost" onclick={() => test(a)}>{t('admin.authSource.test')}</button>
  <button type="button" class="ghost" disabled={!writable || a.users > 0} onclick={() => remove(a)}>{t('common.delete')}</button>
{/snippet}

<AdminShell title={t('admin.authSources')} count={items?.length} path={[{ text: t('admin.authSources'), href: '/auth_sources' }]}>
  {#snippet actions()}{#if writable}<a class="button primary" href={url('/auth_sources/new')}>{t('admin.authSource.new')}</a>{/if}{/snippet}
  <div class="card ttkt-list">
    <ServerTable rows={items ?? []} empty={t(items ? 'admin.none' : 'common.loading')} columns={[
      { id: 'name', header: label('name'), cell: nameCell, rowHeader: true },
      { id: 'type', header: t('admin.authSource.type'), text: () => 'LDAP' },
      { id: 'host', header: label('host'), text: (a) => `${a.host}:${a.port}` },
      { id: 'mode', header: label('ldap_mode'), text: (a) => t(`admin.authSource.mode.${a.ldapMode}`) },
      { id: 'onthefly', header: label('onthefly_register'), text: (a) => tick(a.ontheflyRegister) },
      { id: 'users', header: t('admin.users'), text: (a) => String(a.users) },
      { id: 'actions', header: '', cell: actionsCell, nowrap: true, end: true },
    ]} />
  </div>
</AdminShell>
<Sudo bind:this={sudo} onerror={failed} />
