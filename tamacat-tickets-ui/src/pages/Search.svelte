<script lang="ts">
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import Pagination from '@tamacat/svelte-ui/Pagination.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { formatTime, issuePath } from '../lib/issues';
  import { projectPath } from '../lib/projects';
  import { flash } from '../app/flash.svelte.ts';
  import { focus } from '../app/form.ts';
  import { formOf, highlight, paramsOf, titleAndHref, truncate, type SearchData } from '../app/search-data.ts';
  import Shell from '../app/Shell.svelte';

  /** The search (Redmine: /search, /projects/{identifier}/search). */
  const match = window.location.pathname.substring(boot.contextPath.length).match(/^\/projects\/([^/]+)\/search\/?$/);
  const projectKey = match ? decodeURIComponent(match[1]) : null;

  let form = $state(formOf(new URLSearchParams(window.location.search), projectKey));
  let data = $state.raw<SearchData | null>(null);
  let loading = $state(false);
  let asked = 0;

  async function load() {
    const n = ++asked;
    const p = new URLSearchParams(window.location.search);
    form = formOf(p, projectKey);
    if (projectKey) p.set('project', projectKey);
    loading = true;
    try {
      const d = await api.get<SearchData>(`/api/search?${p}`);
      if (n !== asked) return;
      if (d.redirect) {
        window.location.href = url(issuePath(d.redirect));
        return;
      }
      data = d;
    } catch (e) {
      if (n !== asked) return;
      flash('bad', errorText(e));
    }
    loading = false;
  }
  void load();

  function go(p: URLSearchParams) {
    window.history.pushState(null, '', `${window.location.pathname}?${p}`);
    void load();
  }

  const scopeLabel = (s: string) => (s === '' ? data?.project?.name ?? '' : t(`search.scope.${s}`, { project: data?.project?.name ?? '' }));
  const byType = $derived(Object.entries(data?.countByType ?? {}).filter(([, c]) => c > 0).sort((a, b) => b[1] - a[1]));

  /** Redmine's issues_filter_path: the issue list with the question as a filter. */
  const issuesHref = $derived.by(() => {
    const field = form.titlesOnly ? 'subject' : 'any_searchable';
    const p = new URLSearchParams();
    p.set('set_filter', '1');
    p.append('f[]', 'status_id');
    p.set('op[status_id]', form.openIssues ? 'o' : '*');
    p.append('f[]', field);
    p.set(`op[${field}]`, form.allWords ? '~' : '*~');
    p.append(`v[${field}][]`, data?.question ?? form.q);
    let path = '/issues';
    if (form.scope === 'my_projects' || form.scope === 'bookmarks') {
      p.append('f[]', 'project_id');
      p.set('op[project_id]', '=');
      p.append('v[project_id][]', form.scope === 'my_projects' ? 'mine' : 'bookmarks');
    } else if (projectKey && form.scope !== 'all') {
      p.append('f[]', 'subproject_id');
      p.set('op[subproject_id]', form.scope === 'subprojects' ? '*' : '!*');
      path = `${projectPath(projectKey)}/issues`;
    }
    p.set('sort', 'updated_on:desc');
    return url(`${path}?${p}`);
  });
</script>

<svelte:window onpopstate={() => void load()} />

{#snippet marked(text: string)}{#each highlight(text, data?.tokens ?? []) as p, i (i)}{#if p.token !== undefined}<span class="ttkt-highlight ttkt-token-{p.token}">{p.text}</span>{:else}{p.text}{/if}{/each}{/snippet}

<Shell active="/search" title={t('search.title')} path={projectKey
  ? [{ text: t('nav.projects'), href: '/projects' }, { text: data?.project?.name ?? projectKey, href: projectPath(projectKey) }, { text: t('search.title'), href: `${projectPath(projectKey)}/search` }]
  : [{ text: t('search.title'), href: '/search' }]}>
  <form class="card stack" onsubmit={(e) => { e.preventDefault(); go(paramsOf(form)); }}>
    <div class="row">
      <input class="question" type="search" bind:value={form.q} placeholder={t('search.placeholder')} aria-label={t('search.placeholder')} {@attach focus} />
      {#if data && data.scopes.length > 1}<select aria-label={t('search.scope.all')} bind:value={form.scope}>{#each data.scopes as s (s)}<option value={s}>{scopeLabel(s)}</option>{/each}</select>{/if}
      <button type="submit" class="primary"><Icon name="search" />{t('search.submit')}</button>
      <label class="check"><input type="checkbox" bind:checked={form.allWords} />{t('search.allWords')}</label>
      <label class="check"><input type="checkbox" bind:checked={form.titlesOnly} />{t('search.titlesOnly')}</label>
    </div>
    <div class="row">{#each data?.objectTypes ?? [] as type (type)}<label class="check"><input type="checkbox" bind:group={form.types} value={type} />{t(`search.type.${type}`)}</label>{/each}</div>
    <details>
      <summary>{t('search.options')}</summary>
      <label class="check"><input type="checkbox" bind:checked={form.openIssues} />{t('search.openIssues')}</label>
      {#each ['0', '1', 'only'] as v (v)}<label class="check"><input type="radio" name="attachments" bind:group={form.attachments} value={v} />{t(`search.attachments.${v}`)}</label>{/each}
    </details>
  </form>

  {#if loading}<Spinner />{/if}
  {#if data && data.tokens.length > 0}
    <Section title={t('search.results', { count: data.count })}>
      {#snippet actions()}{#if (data!.countByType.issues ?? 0) > 0 && form.attachments === '0'}<a class="button" href={issuesHref}><Icon name="filter" />{t('search.applyIssuesFilter')}</a>{/if}{/snippet}
      {#if data.scope.length > 1 && byType.length > 0}
        <div class="row">{#each byType as [type, count] (type)}<button type="button" onclick={() => go(paramsOf({ ...form, q: data!.question, types: [type] }))}>{t(`search.type.${type}`)} ({count})</button>{/each}</div>
      {/if}
      <div class="ttkt-events">
        {#each data.results as h (`${h.kind}-${h.id}`)}
          {@const [title, href] = titleAndHref(h)}
          <div class="ttkt-event">
            <div class="ttkt-event-title">
              <span class="ttkt-event-icon ttkt-type-{h.type}" aria-hidden="true"></span>
              {#if data.project?.identifier !== h.project.identifier}<strong>{h.project.name}</strong>{/if}
              <a href={url(href)}>{@render marked(truncate(title, 255))}</a>
            </div>
            <div class="ttkt-event-body"><span class="ttkt-event-description">{@render marked(h.description)}</span> <span class="muted small">{formatTime(h.datetime)}</span></div>
          </div>
        {:else}<span class="muted">{t('search.noResults')}</span>{/each}
      </div>
      {#if data.count > data.perPage}
        <div><Pagination page={data.page - 1} pageSize={data.perPage} total={data.count} onchange={(p) => go(paramsOf({ ...form, q: data!.question }, p + 1))} /></div>
      {/if}
    </Section>
  {/if}
</Shell>

<style>
  form {
    padding: 12px 16px;
  }
  .question {
    width: min(26rem, 100%);
  }
  summary {
    cursor: pointer;
  }
  details[open] summary {
    margin-bottom: 6px;
  }
</style>
