<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';

  import { api } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { act, flag, id, label, writable, type Group } from '../app/admin.ts';
  import AdminForm from '../app/AdminForm.svelte';
  import Choose from '../app/Choose.svelte';
  import { saved, Saving } from '../app/saving.svelte.ts';
  import ServerTable from '../app/ServerTable.svelte';
  import Sudo from '../app/Sudo.svelte';

  /** New / edit group with its users. */
  interface GroupUser {
    id: number;
    login: string;
    /** follows user_format */
    name: string;
  }

  let d = $state.raw<{ group: Group; users: GroupUser[]; available: GroupUser[] }>();
  let name = $state('');
  let twofa = $state(false);
  let adding = $state<string[]>([]);
  const saving = new Saving();
  let sudo: Sudo;

  const load = async () => {
    d = await api.get(`/api/admin/groups/${id}`);
  };
  if (id !== null) {
    void act(async () => {
      await load();
      name = d!.group.name;
      twofa = d!.group.twofaRequired;
    });
  }

  const save = () => saving.run(() => sudo.run(async (password) => {
    const body = { password: password ?? null, group: { name, twofa_required: flag(twofa) } };
    await (id === null ? api.post('/api/admin/groups', body) : api.put(`/api/admin/groups/${id}`, body));
    saved('/groups');
  }));

  const add = () => act(() => sudo.run(async (password) => {
    await api.post(`/api/admin/groups/${id}/users`, { password: password ?? null, user_ids: adding });
    adding = [];
    await load();
  }));

  const remove = (u: GroupUser) => act(() => sudo.run(async (password) => {
    await api.del(`/api/admin/groups/${id}/users/${u.id}`, { password: password ?? null });
    await load();
  }));
</script>

{#snippet loginCell(u: GroupUser)}<a href={url(`/users/${u.id}/edit`)}>{u.login}</a>{/snippet}
{#snippet actionsCell(u: GroupUser)}<button type="button" class="ghost" disabled={!writable} onclick={() => remove(u)}>{t('common.delete')}</button>{/snippet}

<AdminForm crumb={{ text: t('admin.groups'), href: '/groups' }} title={id === null ? t('admin.groupNew') : d?.group.name ?? ''} {saving} ready={id === null || !!d} onsave={save}>
  <div class="card ttkt-pad">
    <Field label={label('name')} error={saving.err('lastname', 'name')}><input bind:value={name} /></Field>
    <label class="check"><input type="checkbox" bind:checked={twofa} />{label('twofa_required')}</label>
  </div>
  {#if d}
    <Section title={t('admin.users')} count={d.users.length}>
      <ServerTable rows={d.users} empty={t('admin.none')} columns={[
        { id: 'login', header: label('login'), cell: loginCell, rowHeader: true },
        { id: 'name', header: label('name'), text: (u) => u.name },
        { id: 'actions', header: '', cell: actionsCell, end: true },
      ]} />
      {#if writable && d.available.length > 0}
        <details>
          <summary>{t('admin.addUsers')}</summary>
          <div class="stack">
            <Choose label={t('admin.addUsers')} bind:value={adding} items={d.available.map((u) => ({ id: String(u.id), name: `${u.name} (${u.login})` }))} />
            <div><button type="button" disabled={adding.length === 0} onclick={add}>{t('common.add')}</button></div>
          </div>
        </details>
      {/if}
    </Section>
  {/if}
</AdminForm>
<Sudo bind:this={sudo} onerror={saving.fail} />
