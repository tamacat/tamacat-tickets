<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, ApiError } from '../lib/api';
  import { t } from '../lib/boot';
  import { act, confirmDelete, flag, id, label, writable } from '../app/admin.ts';
  import AdminShell from '../app/AdminShell.svelte';
  import type { CustomFieldRow, FieldValue } from '../app/custom-field-data.ts';
  import { flash } from '../app/flash.svelte.ts';
  import Reassign from '../app/Reassign.svelte';
  import { Saving } from '../app/saving.svelte.ts';
  import ServerTable from '../app/ServerTable.svelte';

  /** The values of a key/value list (Redmine: /custom_fields/{id}/enumerations). */
  const path = `/api/admin/custom_fields/${id}/enumerations`;
  let field = $state.raw<CustomFieldRow>();
  let values = $state<FieldValue[]>([]);
  let name = $state('');
  let deleting = $state.raw<FieldValue | null>(null);
  const adding = new Saving();
  const saving = new Saving();

  async function load() {
    const r = await api.get<{ customField: CustomFieldRow; enumerations: FieldValue[] }>(path);
    values = r.enumerations;
    field = r.customField;
  }
  void act(load);

  const add = () => adding.run(async () => {
    await api.post(path, { custom_field_enumeration: { name } });
    name = '';
    await load();
  });

  const save = () => saving.run(async () => {
    await api.put(path, { custom_field_enumerations: Object.fromEntries(values.map((v) => [String(v.id), { name: v.name, active: flag(v.active), position: String(v.position) }])) });
    flash('ok', t('common.saved'));
    await load();
  });

  async function destroy(v: FieldValue, to?: string) {
    try {
      await api.del(`${path}/${v.id}${to ? `?reassign_to_id=${encodeURIComponent(to)}` : ''}`);
      deleting = null;
      await load();
    } catch (e) {
      if (to || !(e instanceof ApiError) || e.fields.base !== 'error.enumeration.inUse') throw e;
      deleting = v;
    }
  }
</script>

{#snippet nameCell(v: FieldValue)}<input aria-label={label('name')} bind:value={v.name} />{/snippet}
{#snippet activeCell(v: FieldValue)}<input type="checkbox" aria-label={label('active')} bind:checked={v.active} />{/snippet}
{#snippet positionCell(v: FieldValue)}<input type="number" min="1" aria-label={t('admin.sort')} bind:value={v.position} />{/snippet}
{#snippet actionsCell(v: FieldValue)}<button type="button" class="ghost" disabled={!writable} onclick={() => confirmDelete(v.name, () => destroy(v))}>{t('common.delete')}</button>{/snippet}

<AdminShell title="{field?.name ?? ''}: {t('admin.cfEnumerations')}" path={[{ text: t('admin.customFields'), href: '/custom_fields' }, { text: field?.name ?? '', href: `/custom_fields/${id}/edit` }, { text: t('admin.cfEnumerations'), href: '#' }]}>
  {#if !field}
    <Spinner />
  {:else}
    <Section title={t('admin.cfEnumerations')}>
      {#snippet actions()}<button type="button" class="primary" disabled={!writable || saving.busy || values.length === 0} onclick={save}>{t('common.save')}</button>{/snippet}
      <ServerTable rows={values} empty={t('admin.none')} columns={[
        { id: 'name', header: label('name'), cell: nameCell },
        { id: 'active', header: label('active'), cell: activeCell },
        { id: 'position', header: t('admin.sort'), cell: positionCell },
        { id: 'actions', header: '', cell: actionsCell, end: true },
      ]} />
    </Section>
    <form class="card ttkt-pad narrow" novalidate onsubmit={(e) => { e.preventDefault(); void add(); }}>
      <Field label={t('admin.cfEnumerationNew')} error={adding.err('name')}><input bind:value={name} /></Field>
      <div><button type="submit" disabled={!writable || adding.busy}>{t('common.add')}</button></div>
    </form>
  {/if}
</AdminShell>
{#if deleting}
  {@const v = deleting}
  <Reassign name={v.name} help={t('error.enumeration.inUse')} others={values.filter((x) => x.id !== v.id && x.active)} onclose={() => (deleting = null)} onconfirm={(to) => act(() => destroy(v, to))} />
{/if}
