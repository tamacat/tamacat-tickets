<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';

  import { api } from '../lib/api';
  import { t } from '../lib/boot';
  import { act, byModule, flag, id, label, listOf, moduleLabel, permissionLabel, roleName, type Named, type Permission, type Role } from '../app/admin.ts';
  import AdminForm from '../app/AdminForm.svelte';
  import Checks from '../app/Checks.svelte';
  import { param } from '../app/crumbs.ts';
  import { saved, Saving } from '../app/saving.svelte.ts';
  import Sudo from '../app/Sudo.svelte';

  /** New / edit role (/roles/new?copy=id). */
  interface FormData {
    role: Role;
    roles: Role[];
    permissions: Permission[];
    trackers: Named[];
    activities: (Named & { active: boolean })[];
    issuesVisibility: string[];
    usersVisibility: string[];
    timeEntriesVisibility: string[];
  }

  /** Permissions limited by tracker (Redmine's role form). */
  const TRACKER_PERMISSIONS = ['view_issues', 'add_issues', 'edit_issues', 'add_issue_notes', 'delete_issues'];
  const copy = param('copy');
  let d = $state.raw<FormData>();
  let r = $state<Role>();
  /** of the permissions limited by tracker: all trackers, or these */
  let all = $state<Record<string, boolean>>({});
  let some = $state<Record<string, number[]>>({});
  let copyWorkflow = $state(copy ?? '');
  const saving = new Saving();
  const err = saving.err;
  let sudo: Sudo;
  const limited = $derived(TRACKER_PERMISSIONS.filter((p) => r?.permissions.includes(p)));

  void act(async () => {
    const x = await api.get<FormData>(id === null ? `/api/admin/roles/new${copy ? `?copy=${encodeURIComponent(copy)}` : ''}` : `/api/admin/roles/${id}`);
    all = Object.fromEntries(TRACKER_PERMISSIONS.map((p) => [p, x.role.permissionsAllTrackers[p] !== '0']));
    some = Object.fromEntries(TRACKER_PERMISSIONS.map((p) => [p, (x.role.permissionsTrackerIds[p] ?? []).map(Number)]));
    r = x.role;
    d = x;
  });

  const save = () => saving.run(() => sudo.run(async (password) => {
    const x = r!;
    const role = {
      ...(x.builtin === 0 ? { name: x.name ?? '', assignable: flag(x.assignable), all_roles_managed: flag(x.allRolesManaged), managed_role_ids: listOf(x.managedRoleIds) } : {}),
      issues_visibility: x.issuesVisibility,
      ...(x.builtin !== 2 ? { users_visibility: x.usersVisibility } : {}),
      time_entries_visibility: x.timeEntriesVisibility,
      default_time_entry_activity_id: String(x.defaultTimeEntryActivityId ?? ''),
      permissions: listOf(x.permissions),
      permissions_all_trackers: Object.fromEntries(TRACKER_PERMISSIONS.map((p) => [p, flag(all[p])])),
      permissions_tracker_ids: Object.fromEntries(TRACKER_PERMISSIONS.map((p) => [p, listOf(some[p])])),
    };
    const body = { password: password ?? null, role, ...(id === null && copyWorkflow ? { copy_workflow_from: copyWorkflow } : {}) };
    await (id === null ? api.post('/api/admin/roles', body) : api.put(`/api/admin/roles/${id}`, body));
    saved('/roles');
  }));
</script>

{#snippet options(kind: string, values: string[])}{#each values as v (v)}<option value={v}>{t(`admin.${kind}.${v}`)}</option>{/each}{/snippet}

<AdminForm crumb={{ text: t('admin.roles'), href: '/roles' }} title={id === null ? t('admin.roleNew') : r ? roleName(r) : ''} {saving} ready={!!d} onsave={save}>
  {#if d && r}
    <div class="card ttkt-columns">
      <div class="stack">
        {#if r.builtin === 0}
          <Field label={label('name')} error={err('name')}><input bind:value={r.name} /></Field>
          <label class="check"><input type="checkbox" bind:checked={r.assignable} />{label('assignable')}</label>
        {/if}
        <Field label={label('issues_visibility')} error={err('issues_visibility')}><select bind:value={r.issuesVisibility}>{@render options('issuesVisibility', d.issuesVisibility)}</select></Field>
        {#if r.builtin !== 2}<Field label={label('users_visibility')} error={err('users_visibility')}><select bind:value={r.usersVisibility}>{@render options('usersVisibility', d.usersVisibility)}</select></Field>{/if}
        <Field label={label('time_entries_visibility')} error={err('time_entries_visibility')}><select bind:value={r.timeEntriesVisibility}>{@render options('timeEntriesVisibility', d.timeEntriesVisibility)}</select></Field>
        <Field label={label('default_time_entry_activity_id')}>
          <select bind:value={r.defaultTimeEntryActivityId}><option value={null}></option>{#each d.activities.filter((a) => a.active || a.id === r?.defaultTimeEntryActivityId) as a (a.id)}<option value={a.id}>{a.name}</option>{/each}</select>
        </Field>
        {#if id === null}
          <Field label={t('admin.copyWorkflowFrom')}><select bind:value={copyWorkflow}><option value=""></option>{#each d.roles as x (x.id)}<option value={String(x.id)}>{roleName(x)}</option>{/each}</select></Field>
        {/if}
      </div>
      {#if r.builtin === 0}
        <Field label={t('admin.managedRoles')} group>
          <label class="check"><input type="checkbox" bind:checked={r.allRolesManaged} />{t('admin.allRoles')}</label>
          <Checks items={d.roles.filter((x) => x.builtin === 0).map((x) => ({ id: x.id, name: x.name ?? '' }))} bind:value={r.managedRoleIds} disabled={r.allRolesManaged} />
        </Field>
      {/if}
    </div>
    <Section title={t('admin.permissions')}>
      {#each byModule(d.permissions) as [module, permissions] (module)}
        <Field label={moduleLabel(module)} group><Checks columns items={permissions.map((p) => ({ id: p.name, name: permissionLabel(p.name) }))} bind:value={r.permissions} /></Field>
      {/each}
    </Section>
    {#if limited.length > 0}
      <Section title={t('admin.trackerPermissions')}>
        <div class="scroll">
          <table class="ttkt-matrix">
            <thead><tr><th></th>{#each limited as p (p)}<th scope="col">{permissionLabel(p)}</th>{/each}</tr></thead>
            <tbody>
              <tr><th scope="row">{t('admin.allTrackers')}</th>{#each limited as p (p)}<td class="ttkt-matrix-cell"><input type="checkbox" aria-label="{t('admin.allTrackers')}: {permissionLabel(p)}" bind:checked={all[p]} /></td>{/each}</tr>
              {#each d.trackers as x (x.id)}
                <tr>
                  <td>{x.name}</td>
                  {#each limited as p (p)}
                    <td class="ttkt-matrix-cell"><input type="checkbox" aria-label="{x.name}: {permissionLabel(p)}" disabled={all[p]} checked={all[p] || some[p].includes(x.id)}
                      onchange={(e) => (some[p] = e.currentTarget.checked ? [...some[p], x.id] : some[p].filter((v) => v !== x.id))} /></td>
                  {/each}
                </tr>
              {/each}
            </tbody>
          </table>
        </div>
      </Section>
    {/if}
  {/if}
</AdminForm>
<Sudo bind:this={sudo} onerror={saving.fail} />

<style>
  .scroll {
    overflow-x: auto;
  }
</style>
