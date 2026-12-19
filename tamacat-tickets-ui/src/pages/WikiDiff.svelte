<script lang="ts">
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { param, type ProjectRef } from '../app/crumbs.ts';
  import { flash } from '../app/flash.svelte.ts';
  import Shell from '../app/Shell.svelte';
  import { apiPath, crumbs, pageCrumb, route, wikiPath, type PageRow } from '../app/wiki-data.ts';

  /** The words that differ between two versions of a page. */
  interface Version {
    version: number;
    author: string | null;
    updatedOn: string | null;
  }

  interface DiffData {
    project: ProjectRef;
    page: PageRow;
    to: Version;
    from: Version;
    html: string;
  }

  let data = $state.raw<DiffData | null>(null);
  const p = $derived(data?.page);
  api.get<DiffData>(apiPath('diff', route.title, { version: param('version'), version_from: param('version_from') })).then((d) => (data = d), (e) => flash('bad', errorText(e)));
</script>

{#snippet version(v: Version)}<a href={url(wikiPath(p!.title, undefined, { version: v.version }))}>{t('wiki.versionN', { version: v.version })}</a> ({v.author ?? '-'}, {formatTime(v.updatedOn)}){/snippet}

<Shell active="/projects" title={p?.prettyTitle ?? t('wiki.title')} path={crumbs(data?.project, ...(p ? [pageCrumb(p), { text: t('wiki.diff'), href: '#' }] : []))}>
  {#snippet description()}{#if data}{@render version(data.from)} → {@render version(data.to)}{/if}{/snippet}
  {#if !data}<Spinner />{:else}<div class="card ttkt-pad"><div class="ttkt-wiki-diff">{@html data.html}</div></div>{/if}
</Shell>
