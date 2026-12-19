<script lang="ts">
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { ask } from '../app/ask.svelte.ts';
  import { param, type ProjectRef } from '../app/crumbs.ts';
  import { flash } from '../app/flash.svelte.ts';
  import ServerTable from '../app/ServerTable.svelte';
  import Shell from '../app/Shell.svelte';
  import { apiPath, crumbs, pageCrumb, route, wikiPath, type PageRow, type Rights } from '../app/wiki-data.ts';

  /** The versions of a page. */
  interface Version {
    version: number;
    author: string | null;
    comments: string | null;
    updatedOn: string | null;
  }

  interface HistoryData {
    project: ProjectRef;
    page: PageRow;
    versions: Version[];
    total: number;
    limit: number;
    rights: Rights;
  }

  const offset = Number(param('offset') ?? '0') || 0;
  let data = $state.raw<HistoryData | null>(null);
  let to = $state<number>();
  let from = $state<number>();
  const p = $derived(data?.page);

  async function load() {
    try {
      const d = await api.get<HistoryData>(apiPath('history', route.title, { offset }));
      to = d.versions[0]?.version;
      from = d.versions[1]?.version;
      data = d;
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load();

  const remove = (v: Version) => ask({
    title: t('wiki.delete'),
    text: t('wiki.confirmDeleteVersion', { version: v.version }),
    run: async () => {
      await api.del(apiPath('version', p!.title, { version: v.version }));
      if (data!.total <= 1) window.location.href = url(wikiPath(undefined, 'index'));
      else await load();
    },
  });
</script>

{#snippet versionCell(v: Version)}<a href={url(wikiPath(p!.title, undefined, { version: v.version }))}>{v.version}</a>{/snippet}
{#snippet toCell(v: Version)}<input type="radio" name="to" aria-label="{t('wiki.diffTo')} {v.version}" value={v.version} bind:group={to} />{/snippet}
{#snippet fromCell(v: Version)}<input type="radio" name="from" aria-label="{t('wiki.diffFrom')} {v.version}" value={v.version} bind:group={from} />{/snippet}
{#snippet actionsCell(v: Version)}
  <span class="row end">
    {#if data!.rights.edit && v.version !== p!.version}<a class="button ghost" href={url(wikiPath(p!.title, 'edit', { version: v.version }))}>{t('wiki.revert')}</a>{/if}
    {#if data!.rights.delete}<button type="button" class="ghost" onclick={() => remove(v)}>{t('wiki.delete')}</button>{/if}
  </span>
{/snippet}

<Shell active="/projects" title={t('wiki.historyOf', { title: p?.prettyTitle ?? '' })} path={crumbs(data?.project, ...(p ? [pageCrumb(p), { text: t('wiki.history'), href: '#' }] : []))}>
  {#snippet actions()}
    {#if p}<button type="button" class="primary" disabled={!to || !from || to === from} onclick={() => (window.location.href = url(wikiPath(p!.title, 'diff', { version: to, version_from: from })))}>{t('wiki.viewDiff')}</button>{/if}
  {/snippet}
  {#if !data || !p}
    <Spinner />
  {:else}
    <div class="card">
      <ServerTable rows={data.versions} empty={t('common.noData')} columns={[
        { id: 'version', header: '#', cell: versionCell },
        { id: 'to', header: t('wiki.diffTo'), cell: toCell },
        { id: 'from', header: t('wiki.diffFrom'), cell: fromCell },
        { id: 'updated', header: t('field.updatedOn'), text: (v) => formatTime(v.updatedOn), nowrap: true },
        { id: 'author', header: t('field.author'), text: (v) => v.author ?? '', nowrap: true },
        { id: 'comments', header: t('wiki.comments'), text: (v) => v.comments ?? '' },
        { id: 'actions', header: '', cell: actionsCell, nowrap: true },
      ]} />
    </div>
    <div class="row">
      {#if offset > 0}<a href={url(wikiPath(p.title, 'history', { offset: Math.max(0, offset - data.limit) }))}>{t('wiki.newer')}</a>{/if}
      {#if offset + data.limit < data.total}<a href={url(wikiPath(p.title, 'history', { offset: offset + data.limit }))}>{t('wiki.older')}</a>{/if}
    </div>
  {/if}
</Shell>

<style>
  .card {
    overflow: hidden;
  }
  .end {
    justify-content: flex-end;
  }
</style>
