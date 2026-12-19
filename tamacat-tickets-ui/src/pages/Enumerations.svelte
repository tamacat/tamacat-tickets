<script lang="ts">
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { act, confirmDelete, label, moveTo, tick, writable } from '../app/admin.ts';
  import AdminShell from '../app/AdminShell.svelte';
  import type { Enumeration } from '../app/enumeration.ts';
  import { flash } from '../app/flash.svelte.ts';
  import MoveButtons from '../app/MoveButtons.svelte';
  import Reassign from '../app/Reassign.svelte';
  import ServerTable from '../app/ServerTable.svelte';

  /** Enumerations: priorities, time entry activities, document categories (Redmine: /enumerations). */
  let types = $state.raw<Record<string, Enumeration[]>>();
  let deleting = $state.raw<{ e: Enumeration; count: number; others: Enumeration[] } | null>(null);
  const load = () => act(async () => {
    types = (await api.get<{ types: Record<string, Enumeration[]> }>('/api/admin/enumerations')).types;
  });
  void load();

  const destroy = async (e: Enumeration, to?: string) => {
    await api.del(`/api/admin/enumerations/${e.id}${to ? `?reassign_to_id=${encodeURIComponent(to)}` : ''}`);
    deleting = null;
    flash('ok', t('admin.deleted'));
    await load();
  };

  const remove = (e: Enumeration) => act(async () => {
    const r = await api.get<{ objectsCount: number; others: Enumeration[] }>(`/api/admin/enumerations/${e.id}`);
    if (r.objectsCount > 0) deleting = { e, count: r.objectsCount, others: r.others.filter((o) => o.active) };
    else confirmDelete(e.name, () => destroy(e));
  });
</script>

{#snippet nameCell(e: Enumeration)}<a href={url(`/enumerations/${e.id}/edit`)}>{e.name}</a>{/snippet}
{#snippet sortCell(e: Enumeration)}<MoveButtons position={e.position ?? 0} count={types![e.type].length} onmove={(p) => void moveTo(`/api/admin/enumerations/${e.id}`, 'enumeration', p, load)} />{/snippet}
{#snippet actionsCell(e: Enumeration)}<button type="button" class="ghost" disabled={!writable} onclick={() => remove(e)}>{t('common.delete')}</button>{/snippet}

<AdminShell title={t('admin.enumerations')} path={[{ text: t('admin.enumerations'), href: '/enumerations' }]}>
  {#if !types}
    <Spinner />
  {:else}
    {#each Object.entries(types) as [type, list] (type)}
      <Section title={t(`admin.enum.${type}`)} count={list.length}>
        {#snippet actions()}{#if writable}<a class="button" href={url(`/enumerations/new?type=${type}`)}>{t('admin.enumerationNew')}</a>{/if}{/snippet}
        <ServerTable rows={list} empty={t('admin.none')} columns={[
          { id: 'name', header: label('name'), cell: nameCell, rowHeader: true },
          { id: 'default', header: label('is_default'), text: (e) => tick(e.isDefault) },
          { id: 'active', header: label('active'), text: (e) => tick(e.active) },
          { id: 'sort', header: t('admin.sort'), cell: sortCell },
          { id: 'actions', header: '', cell: actionsCell, end: true },
        ]} />
      </Section>
    {/each}
  {/if}
</AdminShell>
{#if deleting}
  {@const { e, count, others } = deleting}
  <Reassign name={e.name} help={t('admin.enumerationInUse', { count })} {others} onclose={() => (deleting = null)} onconfirm={(to) => act(() => destroy(e, to))} />
{/if}
