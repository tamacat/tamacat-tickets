<script lang="ts">
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';
  import Tabs from '@tamacat/svelte-ui/Tabs.svelte';

  import { api } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { act, confirmDelete, label, moveTo, tick, writable } from '../app/admin.ts';
  import AdminShell from '../app/AdminShell.svelte';
  import { param } from '../app/crumbs.ts';
  import { formatLabel, typeLabel, type CustomFieldRow } from '../app/custom-field-data.ts';
  import { flash } from '../app/flash.svelte.ts';
  import MoveButtons from '../app/MoveButtons.svelte';
  import ServerTable from '../app/ServerTable.svelte';

  /** Custom fields by type (Redmine: /custom_fields). */
  let d = $state.raw<{ types: string[]; customFields: CustomFieldRow[] }>();
  let tab = $state(param('tab') ?? 'IssueCustomField');
  const list = $derived((d?.customFields ?? []).filter((f) => f.type === tab));
  const load = () => act(async () => {
    d = await api.get('/api/admin/custom_fields');
  });
  void load();

  const remove = (f: CustomFieldRow) => confirmDelete(f.name ?? '', async () => {
    await api.del(`/api/admin/custom_fields/${f.id}`);
    flash('ok', t('admin.deleted'));
    await load();
  });
</script>

{#snippet nameCell(f: CustomFieldRow)}<a href={url(`/custom_fields/${f.id}/edit`)}>{f.name}</a>{/snippet}
{#snippet sortCell(f: CustomFieldRow)}<MoveButtons position={f.position ?? 0} count={list.length} onmove={(p) => void moveTo(`/api/admin/custom_fields/${f.id}`, 'custom_field', p, load)} />{/snippet}
{#snippet actionsCell(f: CustomFieldRow)}
  {#if writable}<a class="button ghost" href={url(`/custom_fields/new?type=${f.type}&copy=${f.id}`)}>{t('admin.copy')}</a><button type="button" class="ghost" onclick={() => remove(f)}>{t('common.delete')}</button>{/if}
{/snippet}

<AdminShell title={t('admin.customFields')} path={[{ text: t('admin.customFields'), href: '/custom_fields' }]}>
  {#snippet actions()}{#if writable}<a class="button primary" href={url(`/custom_fields/new?type=${tab}`)}>{t('admin.customFieldNew')}</a>{/if}{/snippet}
  {#if !d}
    <Spinner />
  {:else}
    <div class="card ttkt-list">
      <div class="scroll"><Tabs tabs={d.types.map((type) => ({ id: type, label: typeLabel(type) }))} active={tab} onchange={(id) => { tab = id; window.history.replaceState(null, '', `?tab=${id}`); }} /></div>
      <ServerTable rows={list} empty={t('admin.none')} columns={[
        { id: 'name', header: label('name'), cell: nameCell, rowHeader: true },
        { id: 'format', header: label('field_format'), text: (f) => formatLabel(f.fieldFormat) },
        { id: 'required', header: label('is_required'), text: (f) => tick(f.isRequired) },
        ...(tab === 'IssueCustomField' ? [
          { id: 'forAll', header: label('is_for_all'), text: (f: CustomFieldRow) => tick(f.isForAll) },
          { id: 'used', header: t('admin.usedBy'), text: (f: CustomFieldRow) => (f.isForAll ? '' : t('admin.projectCount', { count: f.projectIds.length })) },
        ] : []),
        { id: 'sort', header: t('admin.sort'), cell: sortCell },
        { id: 'actions', header: '', cell: actionsCell, nowrap: true, end: true },
      ]} />
    </div>
  {/if}
</AdminShell>

<style>
  .scroll {
    overflow-x: auto;
    white-space: nowrap;
  }
</style>
