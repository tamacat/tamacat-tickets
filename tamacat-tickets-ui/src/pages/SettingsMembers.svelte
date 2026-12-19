<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Modal from '@tamacat/svelte-ui/Modal.svelte';

  import { api, errorText } from '../lib/api';
  import { t } from '../lib/boot';
  import { ask } from '../app/ask.svelte.ts';
  import Choose from '../app/Choose.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import ServerTable from '../app/ServerTable.svelte';
  import type { Member, SettingsData } from '../app/settings-data.ts';

  /** The members of the project (Redmine: the "members" tab). */
  let { data, onsaved }: { data: SettingsData; onsaved: () => Promise<void> } = $props();

  /** the dialog: a member whose roles are changed, or new ones */
  let dialog = $state.raw<{ member?: Member } | null>(null);
  let principals = $state.raw<string[]>([]);
  let roles = $state<number[]>([]);

  function label(m: Member): string {
    if (m.type === 'GroupNonMember') return t('settings.groupNonMember');
    if (m.type === 'GroupAnonymous') return t('settings.groupAnonymous');
    return m.name;
  }

  function open(member?: Member) {
    dialog = { member };
    principals = [];
    roles = member ? member.roles.filter((r) => !r.inherited).map((r) => r.id) : [];
  }

  async function save() {
    const m = dialog?.member;
    const role_ids = roles.map(String);
    try {
      if (m) await api.put(`/api/memberships/${m.id}`, { role_ids });
      else {
        const r = await api.post<{ created: (number | null)[] }>(`/api/projects/${encodeURIComponent(data.project.identifier)}/memberships`, { user_ids: principals, role_ids });
        if (r.created.some((x) => x === null)) flash('bad', t('settings.memberNotAdded'));
      }
      dialog = null;
      await onsaved();
    } catch (e) {
      flash('bad', errorText(e));
      dialog = null;
    }
  }

  const remove = (m: Member) => ask({
    title: t('common.delete'),
    text: t('settings.confirmRemoveMember', { name: label(m) }),
    run: async () => {
      await api.del(`/api/memberships/${m.id}`);
      await onsaved();
    },
  });
</script>

{#snippet rowActions(m: Member)}
  <span class="row end">
    <button type="button" class="ghost" disabled={data.managedRoleIds.length === 0} onclick={() => open(m)}>{t('common.edit')}</button>
    {#if m.deletable}<button type="button" class="ghost" onclick={() => remove(m)}>{t('common.delete')}</button>{/if}
  </span>
{/snippet}

<div class="row end"><button type="button" class="primary" onclick={() => open()}>{t('settings.newMember')}</button></div>
<ServerTable rows={data.members} empty={t('settings.noMembers')} columns={[
  { id: 'name', header: t('settings.userOrGroup'), text: label, rowHeader: true },
  { id: 'roles', header: t('settings.roles'), text: (m) => m.roles.map((r) => (r.inherited && r.inheritedFrom.length > 0 ? `${r.name} (${r.inheritedFrom.join(', ')})` : r.name)).join(', ') },
  { id: 'actions', header: '', cell: rowActions },
]} />

{#if dialog}
  {@const member = dialog.member}
  <Modal title={member ? label(member) : t('settings.newMember')} confirmLabel={t(member ? 'common.save' : 'common.add')} canConfirm={!!member || (principals.length > 0 && roles.length > 0)}
    onclose={() => (dialog = null)} onconfirm={save}>
    {#if !member}
      <Field label={t('settings.userOrGroup')} group>
        <Choose label={t('settings.userOrGroup')} bind:value={principals} items={data.principals.map((p) => ({ id: String(p.id), name: p.name }))} />
      </Field>
    {/if}
    <Field label={t('settings.roles')} group>
      {#each data.roles as r (r.id)}
        {#if member?.roles.some((x) => x.id === r.id && x.inherited)}<label class="check"><input type="checkbox" checked disabled />{r.name}</label>
        {:else}<label class="check"><input type="checkbox" bind:group={roles} value={r.id} disabled={!data.managedRoleIds.includes(r.id)} />{r.name}</label>{/if}
      {/each}
    </Field>
  </Modal>
{/if}

<style>
  .end {
    justify-content: flex-end;
  }
</style>
