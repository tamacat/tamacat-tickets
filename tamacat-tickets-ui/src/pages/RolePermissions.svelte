<script lang="ts">
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api } from '../lib/api';
  import { t } from '../lib/boot';
  import { act, byModule, listOf, moduleLabel, permissionLabel, roleName, writable, type Permission, type Role } from '../app/admin.ts';
  import AdminShell from '../app/AdminShell.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import { Saving } from '../app/saving.svelte.ts';

  /** Permissions of all roles as a table (Redmine: /roles/permissions). */
  let d = $state.raw<{ roles: Role[]; permissions: Permission[]; setable: Record<string, string[]> }>();
  let granted = $state<Record<number, string[]>>({});
  const saving = new Saving();

  async function load() {
    const r = await api.get<NonNullable<typeof d>>('/api/admin/roles/permissions');
    granted = Object.fromEntries(r.roles.map((x) => [x.id, x.permissions]));
    d = r;
  }
  void act(load);

  const save = () => saving.run(async () => {
    await api.put('/api/admin/roles/permissions', { permissions: Object.fromEntries(d!.roles.map((x) => [String(x.id), listOf(granted[x.id])])) });
    flash('ok', t('common.saved'));
    await load();
  });
</script>

<AdminShell title={t('admin.permissionsReport')} path={[{ text: t('admin.roles'), href: '/roles' }, { text: t('admin.permissionsReport'), href: '/roles/permissions' }]}>
  {#snippet actions()}<button type="button" class="primary" disabled={!d || saving.busy || !writable} onclick={save}>{t('common.save')}</button>{/snippet}
  {#if !d}
    <Spinner />
  {:else}
    <div class="card ttkt-scroll">
      <table class="ttkt-matrix">
        <thead><tr><th></th>{#each d.roles as x (x.id)}<th scope="col">{roleName(x)}</th>{/each}</tr></thead>
        {#each byModule(d.permissions) as [module, permissions] (module)}
          <tbody>
            <tr><th colspan={d.roles.length + 1} scope="rowgroup" class="ttkt-matrix-group">{moduleLabel(module)}</th></tr>
            {#each permissions as p (p.name)}
              <tr>
                <td>{permissionLabel(p.name)}</td>
                {#each d.roles as x (x.id)}
                  <td class="ttkt-matrix-cell">{#if d.setable[x.id]?.includes(p.name)}<input type="checkbox" aria-label="{roleName(x)}: {permissionLabel(p.name)}" value={p.name} bind:group={granted[x.id]} />{:else}<span class="muted">-</span>{/if}</td>
                {/each}
              </tr>
            {/each}
          </tbody>
        {/each}
      </table>
    </div>
  {/if}
</AdminShell>
