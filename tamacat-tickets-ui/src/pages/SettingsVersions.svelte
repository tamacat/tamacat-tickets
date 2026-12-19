<script lang="ts">
  import Icon from '@tamacat/svelte-ui/Icon.svelte';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { dateText } from '../lib/dates';
  import { projectPath } from '../lib/projects';
  import { ask } from '../app/ask.svelte.ts';
  import { flash } from '../app/flash.svelte.ts';
  import ServerTable from '../app/ServerTable.svelte';
  import type { ProjectRef } from '../app/settings-data.ts';

  /** The "versions" tab. */
  let { project }: { project: string } = $props();

  interface VersionRow {
    version: { id: number; name: string; status: string; sharing: string; description: string | null; effectiveDate: string | null; wikiPageTitle: string | null };
    project: ProjectRef;
    shared: boolean;
    isDefault: boolean;
    wikiLink: boolean;
    wikiTitle: string;
    editable: boolean;
    deletable: boolean;
  }

  const q = new URLSearchParams(window.location.search);
  let status = $state(q.get('version_status') ?? 'open');
  let name = $state(q.get('version_name') ?? '');
  let rows = $state.raw<VersionRow[] | null>(null);

  async function load() {
    try {
      rows = (await api.get<{ versions: VersionRow[] }>(`/api/versions/settings?${new URLSearchParams({ project, version_status: status, version_name: name })}`)).versions;
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load();

  function apply() {
    window.history.replaceState(null, '', `${url(`${projectPath(project)}/settings/versions`)}?${new URLSearchParams({ version_status: status, version_name: name })}`);
    void load();
  }

  async function closeCompleted() {
    try {
      await api.post('/api/versions/close_completed', { project });
      await load();
    } catch (e) {
      flash('bad', errorText(e));
    }
  }

  const remove = (v: VersionRow) => ask({
    title: `${t('common.delete')}: ${v.version.name}`,
    text: t('version.confirmDelete'),
    run: async () => {
      await api.del(`/api/versions/${v.version.id}`);
      await load();
    },
  });
</script>

{#snippet nameCell(v: VersionRow)}<a href={url(`/versions/${v.version.id}`)} title={v.shared ? t('settings.shared') : undefined}>{v.shared ? `${v.project.name} - ${v.version.name}` : v.version.name}</a>{/snippet}
{#snippet defaultCell(v: VersionRow)}{#if v.isDefault}<Icon name="check" /><span class="sr-only">{t('common.yes')}</span>{/if}{/snippet}
{#snippet wikiCell(v: VersionRow)}{#if v.wikiLink}<a href={url(`${projectPath(v.project.identifier)}/wiki/${encodeURIComponent(v.wikiTitle)}`)}>{v.version.wikiPageTitle}</a>{:else}{v.version.wikiPageTitle ?? ''}{/if}{/snippet}
{#snippet actionsCell(v: VersionRow)}
  {#if v.editable}
    <span class="row actions">
      <a class="button ghost" href={url(`/versions/${v.version.id}/edit`)}>{t('common.edit')}</a>
      <button type="button" class="ghost" disabled={!v.deletable} onclick={() => remove(v)}>{t('common.delete')}</button>
    </span>
  {/if}
{/snippet}

<div class="row spread">
  <form class="row" onsubmit={(e) => { e.preventDefault(); apply(); }}>
    <select aria-label={t('settings.statusFilter')} bind:value={status} onchange={apply}>
      <option value="">{t('settings.all')}</option>
      {#each ['open', 'locked', 'closed'] as s (s)}<option value={s}>{t(`version.status.${s}`)}</option>{/each}
    </select>
    <input bind:value={name} placeholder={t('version.name')} aria-label={t('version.name')} />
    <button type="submit">{t('common.apply')}</button>
    <button type="button" onclick={() => { status = 'open'; name = ''; apply(); }}>{t('common.clear')}</button>
  </form>
  <span class="row">
    {#if rows && rows.length > 0}<button type="button" onclick={closeCompleted}>{t('version.closeCompleted')}</button>{/if}
    <a class="button primary" href={url(`${projectPath(project)}/versions/new`)}>{t('version.new')}</a>
  </span>
</div>
<ServerTable rows={rows ?? []} empty={t(rows ? 'roadmap.noData' : 'common.loading')} columns={[
  { id: 'name', header: t('version.name'), cell: nameCell, rowHeader: true },
  { id: 'default', header: t('version.defaultVersion'), cell: defaultCell },
  { id: 'date', header: t('version.effectiveDate'), text: (v) => dateText(v.version.effectiveDate), nowrap: true },
  { id: 'description', header: t('field.description'), text: (v) => v.version.description ?? '' },
  { id: 'status', header: t('field.status'), text: (v) => t(`version.status.${v.version.status}`), nowrap: true },
  { id: 'sharing', header: t('version.sharing'), text: (v) => t(`version.sharing.${v.version.sharing}`) },
  { id: 'wiki', header: t('version.wikiPage'), cell: wikiCell },
  { id: 'actions', header: '', cell: actionsCell },
]} />

<style>
  .actions {
    flex-wrap: nowrap;
    justify-content: flex-end;
  }
</style>
