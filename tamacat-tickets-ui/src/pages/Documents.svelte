<script lang="ts">
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { projectPath } from '../lib/projects';
  import { param, type ProjectRef } from '../app/crumbs.ts';
  import { crumbs, groups, route, SORTS, type Doc, type Rights, type SortBy } from '../app/document-data.ts';
  import { flash } from '../app/flash.svelte.ts';
  import Shell from '../app/Shell.svelte';
  import WikiText from '../app/WikiText.svelte';

  /** The documents of a project, in groups. */
  let data = $state.raw<{ project: ProjectRef; documents: Doc[]; rights: Rights } | null>(null);
  const asked = param('sort_by') ?? '';
  let sortBy = $state<SortBy>(asked in SORTS ? (asked as SortBy) : 'category');
  const list = $derived(groups(data?.documents ?? [], sortBy));
  api.get<NonNullable<typeof data>>(`/api/documents?project=${encodeURIComponent(route.project)}`).then((d) => (data = d), (e) => flash('bad', errorText(e)));
</script>

<Shell active="/projects" title={t('document.plural')} path={crumbs(data?.project)}>
  {#snippet actions()}
    <label class="row">{t('document.sortBy')}
      <select bind:value={sortBy} onchange={() => window.history.replaceState(null, '', `?sort_by=${sortBy}`)}>{#each Object.entries(SORTS) as [id, label] (id)}<option value={id}>{t(label)}</option>{/each}</select>
    </label>
    {#if data?.rights.add && !boot.readOnly}<a class="button primary" href={url(`${projectPath(route.project)}/documents/new`)}>{t('document.new')}</a>{/if}
  {/snippet}
  {#if !data}
    <Spinner />
  {:else}
    {#each list as g (g.key)}
      <Section title={g.label}>
        {#each g.items as d (d.id)}
          <article>
            <h3><a href={url(`/documents/${d.id}`)}>{d.title}</a></h3>
            <div class="muted small">{formatTime(d.updatedOn)}</div>
            <WikiText html={d.html ?? ''} />
          </article>
        {/each}
      </Section>
    {:else}<div class="card ttkt-pad muted">{t('common.noData')}</div>{/each}
  {/if}
</Shell>
