<script lang="ts">
  import Pagination from '@tamacat/svelte-ui/Pagination.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import type { ProjectRef } from '../app/crumbs.ts';
  import { flash } from '../app/flash.svelte.ts';
  import { byline, crumbs, newsPath, route, type NewsItem } from '../app/news-data.ts';
  import Shell from '../app/Shell.svelte';
  import WatchButton from '../app/WatchButton.svelte';
  import WikiText from '../app/WikiText.svelte';

  /** The news of all projects or of one. */
  interface ListData {
    total: number;
    page: number;
    perPage: number;
    items: NewsItem[];
    project: ProjectRef | null;
    manage: boolean;
    watching: boolean;
  }

  const project = route.project ? encodeURIComponent(route.project) : null;
  let data = $state.raw<ListData | null>(null);

  async function load(page: number) {
    try {
      data = await api.get<ListData>(`/api/news?page=${page}${project ? `&project=${project}` : ''}`);
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load(1);

  async function watch(flag: boolean) {
    try {
      await api.post(`/api/news/watch?project=${project}`, { watch: flag });
      await load(data!.page);
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
</script>

<Shell active={project ? '/projects' : '/news'} title={t('news.title')} path={crumbs(data?.project)}>
  {#snippet actions()}
    {#if data && !boot.readOnly}
      {#if data.project}<WatchButton watching={data.watching} onchange={watch} />{/if}
      {#if data.manage}<a class="button primary" href={url(route.project ? `${projectPath(route.project)}/news/new` : '/news/new')}>{t('news.new')}</a>{/if}
    {/if}
  {/snippet}
  {#if !data}
    <Spinner />
  {:else}
    {#each data.items as n (n.id)}
      <article class="card ttkt-pad">
        <div>
          <h2>{data.project ? '' : `${n.project.name}: `}<a href={url(newsPath(n.id))}>{n.title}</a></h2>
          <div class="muted small">{byline(n)}</div>
        </div>
        {#if n.summary}<div>{n.summary}</div>{:else}<WikiText html={n.html ?? ''} />{/if}
      </article>
    {:else}<div class="card ttkt-pad muted">{t('common.noData')}</div>{/each}
    {#if data.total > data.perPage}<Pagination page={data.page - 1} pageSize={data.perPage} total={data.total} onchange={(p) => void load(p + 1)} />{/if}
  {/if}
</Shell>
