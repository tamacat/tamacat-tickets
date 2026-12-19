<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { boot, t } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import CalendarMonth, { type Month } from '../app/CalendarMonth.svelte';
  import FilterRows from '../app/FilterRows.svelte';
  import { IssueQuery, type SavedQuery } from '../app/issue-query.svelte.ts';
  import PeriodSelect from '../app/PeriodSelect.svelte';
  import Shell from '../app/Shell.svelte';

  /** The calendar (T-605): Redmine's /issues/calendar and /projects/{id}/issues/calendar. */
  interface CalendarData extends Month {
    year: number;
    query: SavedQuery;
    savedQueries: { id: number; name: string; global: boolean }[];
    errors: Record<string, string>;
  }

  const match = window.location.pathname.substring(boot.contextPath.length).match(/^\/projects\/([^/]+)\/issues\/calendar\/?$/);
  const projectKey = match ? decodeURIComponent(match[1]) : null;
  let year = $state(0);
  let month = $state(0);
  const q = new IssueQuery<CalendarData>('/api/calendar', projectKey, (d) => {
    year = d.year;
    month = d.month;
  });
  const data = $derived(q.data);

  function shift(n: number) {
    const d = new Date(Date.UTC(data!.year, data!.month - 1 + n, 1));
    q.show({ year: d.getUTCFullYear(), month: d.getUTCMonth() + 1 });
  }
</script>

<Shell active={projectKey ? '/projects' : '/issues'} title={data?.query.id ? data.query.name ?? '' : t('calendar.title')} path={data?.project
  ? [{ text: t('nav.projects'), href: '/projects' }, { text: data.project.name, href: projectPath(data.project.identifier) }, { text: t('calendar.title'), href: '#' }]
  : [{ text: t('calendar.title'), href: '/issues/calendar' }]}>
  {#snippet description()}{data?.query.id ? data.query.description ?? '' : ''}{/snippet}
  {#snippet actions()}
    {#if data && data.savedQueries.length > 0}
      <select aria-label={t('issues.savedQueries')} value={String(data.query.id ?? '')} onchange={(e) => q.choose({ year: data!.year, month: data!.month }, Number(e.currentTarget.value) || undefined)}>
        <option value="">{t('calendar.title')}</option>
        {#each data.savedQueries as x (x.id)}<option value={String(x.id)}>{x.name}</option>{/each}
      </select>
    {/if}
  {/snippet}
  {#if !data}
    <Spinner />
  {:else}
    <form class="card" onsubmit={(e) => { e.preventDefault(); q.show({ year, month }); }}>
      <details open={!data.query.id}>
        <summary>{t('issues.filters', { n: q.draft.length })}</summary>
        <FilterRows draft={q.draft} onchange={(f) => (q.draft = f)} options={q.options} inProject={projectKey !== null} />
      </details>
      <div class="row">
        <button type="button" onclick={() => shift(-1)}><Icon name="left" />{t('calendar.previous')}</button>
        <PeriodSelect bind:year bind:month around={data.year} />
        <button type="submit" class="primary">{t('issues.apply')}</button>
        <button type="button" onclick={() => q.choose({ year: data!.year, month: data!.month })}>{t('issues.clear')}</button>
        <button type="button" onclick={() => shift(1)}>{t('calendar.next')}<Icon name="right" /></button>
      </div>
    </form>
    {#if Object.keys(data.errors).length > 0}<Alert tone="bad">{Object.entries(data.errors).map(([f, k]) => `${f}: ${t(k)}`).join(', ')}</Alert>{:else}<CalendarMonth {data} />{/if}
  {/if}
</Shell>

<style>
  form {
    display: flex;
    flex-direction: column;
    gap: 10px;
    padding: 10px 12px;
  }
  summary {
    font-weight: 600;
    cursor: pointer;
  }
  details[open] summary {
    margin-bottom: 8px;
  }
</style>
