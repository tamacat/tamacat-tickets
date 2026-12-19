<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { boot, t } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import { addMonths, parse } from '../app/days.ts';
  import FilterRows from '../app/FilterRows.svelte';
  import GanttChart, { DRAW_TYPES, type Chart } from '../app/GanttChart.svelte';
  import { IssueQuery, type SavedQuery } from '../app/issue-query.svelte.ts';
  import PeriodSelect from '../app/PeriodSelect.svelte';
  import Shell from '../app/Shell.svelte';

  /** The Gantt chart (T-606): Redmine's /issues/gantt and /projects/{id}/issues/gantt. */
  interface GanttData extends Chart {
    project?: { id: number; name: string; identifier: string };
    year: number;
    month: number;
    monthsLimit: number;
    maxRows?: number;
    truncated: boolean;
    query: SavedQuery;
    savedQueries: { id: number; name: string; global: boolean }[];
    errors: Record<string, string>;
  }

  const match = window.location.pathname.substring(boot.contextPath.length).match(/^\/projects\/([^/]+)\/issues\/gantt\/?$/);
  const projectKey = match ? decodeURIComponent(match[1]) : null;
  let year = $state(0);
  let month = $state(0);
  let months = $state<number | null>(null);
  let relations = $state(true);
  const q = new IssueQuery<GanttData>('/api/gantt', projectKey, (d) => {
    year = d.year;
    month = d.month;
    months = d.months;
  });
  const data = $derived(q.data);

  /** The window of time shown. */
  const shown = () => ({ year: data!.year, month: data!.month, months: data!.months, zoom: data!.zoom });

  function shift(n: number) {
    const d = addMonths(parse(data!.dateFrom), n);
    q.show({ ...shown(), year: d.getUTCFullYear(), month: d.getUTCMonth() + 1 });
  }
</script>

<Shell active={projectKey ? '/projects' : '/issues'} title={data?.query.id ? data.query.name ?? '' : t('gantt.title')} path={data?.project
  ? [{ text: t('nav.projects'), href: '/projects' }, { text: data.project.name, href: projectPath(data.project.identifier) }, { text: t('gantt.title'), href: '#' }]
  : [{ text: t('gantt.title'), href: '/issues/gantt' }]}>
  {#snippet description()}{data?.query.id ? data.query.description ?? '' : ''}{/snippet}
  {#snippet actions()}
    {#if data && data.savedQueries.length > 0}
      <select aria-label={t('issues.savedQueries')} value={String(data.query.id ?? '')} onchange={(e) => q.choose(shown(), Number(e.currentTarget.value) || undefined)}>
        <option value="">{t('gantt.title')}</option>
        {#each data.savedQueries as x (x.id)}<option value={String(x.id)}>{x.name}</option>{/each}
      </select>
    {/if}
  {/snippet}
  {#if !data}
    <Spinner />
  {:else}
    <form class="card" onsubmit={(e) => { e.preventDefault(); q.show({ year, month, months: months ?? '', zoom: data!.zoom }); }}>
      <details open={!data.query.id}>
        <summary>{t('issues.filters', { n: q.draft.length })}</summary>
        <FilterRows draft={q.draft} onchange={(f) => (q.draft = f)} options={q.options} inProject={projectKey !== null} />
      </details>
      <div class="row">
        <input type="number" min="1" max={data.monthsLimit} bind:value={months} aria-label={t('gantt.months')} />
        {t('gantt.monthsFrom')}
        <PeriodSelect bind:year bind:month around={data.year} />
        <button type="submit" class="primary">{t('issues.apply')}</button>
        <button type="button" onclick={() => q.choose(shown())}>{t('issues.clear')}</button>
        <span class="row end">
          <button type="button" disabled={data.zoom >= 4} onclick={() => q.show({ ...shown(), zoom: data!.zoom + 1 })}>{t('gantt.zoomIn')}</button>
          <button type="button" disabled={data.zoom <= 1} onclick={() => q.show({ ...shown(), zoom: data!.zoom - 1 })}>{t('gantt.zoomOut')}</button>
          <button type="button" onclick={() => shift(-1)}><Icon name="left" />{t('calendar.previous')}</button>
          <button type="button" onclick={() => shift(1)}>{t('calendar.next')}<Icon name="right" /></button>
        </span>
      </div>
      <label class="check"><input type="checkbox" bind:checked={relations} />{t('gantt.relations')}{#each Object.values(DRAW_TYPES) as d (d.label)}<span class="color" style:background={d.color}></span>{t(d.label)}{/each}</label>
    </form>
    {#if Object.keys(data.errors).length > 0}
      <Alert tone="bad">{Object.entries(data.errors).map(([f, k]) => `${f}: ${t(k)}`).join(', ')}</Alert>
    {:else}
      {#if data.truncated}<Alert tone="warn">{t('gantt.truncated', { max: data.maxRows ?? 0 })}</Alert>{/if}
      <GanttChart {data} {relations} />
      <div class="row">
        <button type="button" onclick={() => shift(-data!.months)}><Icon name="left" />{t('gantt.previous')}</button>
        <button type="button" onclick={() => shift(data!.months)}>{t('gantt.next')}<Icon name="right" /></button>
      </div>
    {/if}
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
  input[type='number'] {
    width: 5rem;
  }
  .end {
    margin-left: auto;
  }
  .color {
    width: 14px;
    height: 10px;
    margin-left: 8px;
  }
</style>
