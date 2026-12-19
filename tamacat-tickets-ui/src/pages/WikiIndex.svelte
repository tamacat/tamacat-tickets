<script lang="ts">
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';
  import Tabs from '@tamacat/svelte-ui/Tabs.svelte';

  import { api, errorText } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import type { ProjectRef } from '../app/crumbs.ts';
  import { flash } from '../app/flash.svelte.ts';
  import Shell from '../app/Shell.svelte';
  import { crumbs, identifier, route, wikiPath, type PageRow, type Rights } from '../app/wiki-data.ts';

  /** All pages of the wiki, by title or by date. */
  let data = $state.raw<{ project: ProjectRef; pages: PageRow[]; rights: Rights } | null>(null);
  let title = $state('');
  api.get<NonNullable<typeof data>>(`/api/wiki/${encodeURIComponent(identifier)}/pages`).then((d) => (data = d), (e) => flash('bad', errorText(e)));

  const pages = $derived(data?.pages ?? []);

  /** The pages with their level; one whose parent is not in the wiki is a root (as Redmine's index). */
  const tree = $derived.by(() => {
    const rows: { page: PageRow; level: number }[] = [];
    const add = (list: PageRow[], level: number) => {
      for (const page of list) {
        rows.push({ page, level });
        add(pages.filter((x) => x.parentId === page.id), level + 1);
      }
    };
    add(pages.filter((x) => x.parentId === null || !pages.some((y) => y.id === x.parentId)), 0);
    return rows;
  });

  const days = $derived.by(() => {
    const map = new Map<string, PageRow[]>();
    for (const x of [...pages].sort((a, b) => (b.updatedOn ?? '').localeCompare(a.updatedOn ?? ''))) {
      const day = x.updatedOn ? new Date(x.updatedOn).toLocaleDateString(boot.locale) : '-';
      map.set(day, [...(map.get(day) ?? []), x]);
    }
    return [...map];
  });
</script>

<Shell active="/projects" title={t('wiki.title')} path={crumbs(data?.project)}>
  {#snippet actions()}
    {#if data?.rights.edit}
      <form class="row" onsubmit={(e) => { e.preventDefault(); if (title.trim()) window.location.href = url(wikiPath(title.trim())); }}>
        <input placeholder={t('wiki.pageTitle')} aria-label={t('wiki.pageTitle')} bind:value={title} />
        <button type="submit" class="primary" disabled={!title.trim()}>{t('wiki.newPage')}</button>
      </form>
    {/if}
  {/snippet}
  {#if !data}
    <Spinner />
  {:else}
    <div class="card ttkt-pad">
      <Tabs tabs={[{ id: 'index', label: t('wiki.indexByTitle') }, { id: 'date_index', label: t('wiki.indexByDate') }]} active={route.view} onchange={(id) => (window.location.href = url(wikiPath(undefined, id)))} />
      {#if pages.length === 0}
        <span class="muted">{t('wiki.noPages')}</span>
      {:else if route.view === 'index'}
        <ul>{#each tree as r (r.page.id)}<li style:padding-left="{r.level * 20}px"><a href={url(wikiPath(r.page.title))}>{r.page.prettyTitle}</a></li>{/each}</ul>
      {:else}
        {#each days as [day, list] (day)}
          <div><h3>{day}</h3><ul>{#each list as x (x.id)}<li><a href={url(wikiPath(x.title))}>{x.prettyTitle}</a></li>{/each}</ul></div>
        {/each}
      {/if}
    </div>
  {/if}
</Shell>

<style>
  ul {
    display: flex;
    flex-direction: column;
    gap: 4px;
    margin: 0;
    padding: 0;
    list-style: none;
  }
</style>
