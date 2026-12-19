<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import MultiSelect from '@tamacat/svelte-ui/MultiSelect.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { dateText, monthText } from '../lib/dates';
  import { flash } from '../app/flash.svelte.ts';
  import ServerTable from '../app/ServerTable.svelte';
  import Shell from '../app/Shell.svelte';
  import { base, crumbs, parameters, type ProjectRef } from '../app/timelog-data.ts';

  /** The report of the spent time: hours by criteria and period. */
  interface ReportData {
    project?: ProjectRef;
    criteria: string[];
    columns: string;
    availableCriteria: string[];
    periods: string[];
    rows: { values: (number | null)[]; period: string; hours: number }[];
    names: Record<string, Record<string, string>>;
    totalHours: number;
    totalHoursText: string;
    minutes: boolean;
  }

  interface Line {
    values: (number | null)[];
    byPeriod: Map<string, number>;
    total: number;
  }

  const q = new URLSearchParams(window.location.search);
  let data = $state.raw<ReportData | null>(null);
  let criteria = $state.raw(q.getAll('criteria[]'));
  let columns = $state(q.get('columns') || 'month');

  const query = parameters();
  if (!query.get('columns')) query.set('columns', 'month');
  api.get<ReportData>(`/api/time_entries/report?${query}`).then((d) => (data = d), (e) => flash('bad', errorText(e)));

  function apply(ev: SubmitEvent) {
    ev.preventDefault();
    const p = new URLSearchParams(window.location.search);
    p.delete('criteria[]');
    criteria.forEach((c) => p.append('criteria[]', c));
    p.set('columns', columns);
    window.location.href = url(`${base}/report?${p}`);
  }

  const label = (c: string) => t(`timelog.criteria.${c}`);
  const name = (c: string, v: number | null) => (v === null ? t('timelog.none') : data?.names[c]?.[String(v)] ?? `#${v}`);

  function hours(h: number): string {
    if (!data?.minutes) return h.toFixed(2);
    const m = Math.round(h * 60);
    return `${Math.floor(m / 60)}:${String(m % 60).padStart(2, '0')}`;
  }

  /** one line per combination of the criteria values, hours by period */
  const lines = $derived.by(() => {
    const found = new Map<string, Line>();
    for (const row of data?.rows ?? []) {
      const key = JSON.stringify(row.values);
      const line = found.get(key) ?? { values: row.values, byPeriod: new Map<string, number>(), total: 0 };
      line.byPeriod.set(row.period, (line.byPeriod.get(row.period) ?? 0) + row.hours);
      line.total += row.hours;
      found.set(key, line);
    }
    const text = (l: Line) => l.values.map((v, i) => name(data!.criteria[i], v)).join('\u0000');
    return [...found.values()].sort((a, b) => text(a).localeCompare(text(b)));
  });
  /** The server's "2026-12-01", "2026-12", "2026-49" (a week) or "2026". */
  function periodText(p: string): string {
    if (data?.columns === 'day') return dateText(p);
    if (data?.columns !== 'month') return p;
    const [year, month] = p.split('-').map(Number);
    return monthText(year!, month!);
  }
  const periodTotal = (p: string) => lines.reduce((s, l) => s + (l.byPeriod.get(p) ?? 0), 0);
</script>

<Shell active="/projects" title={t('timelog.report')} path={crumbs(data?.project, [{ text: t('timelog.report'), href: '#' }])}>
  {#snippet description()}{data ? t('timelog.totalHours', { hours: data.totalHoursText }) : ''}{/snippet}
  {#snippet actions()}<a class="button" href={url(`${base}${window.location.search}`)}>{t('timelog.entries')}</a>{/snippet}
  {#if !data}
    <Spinner />
  {:else}
    <div class="card">
      <form class="row" onsubmit={apply}>
        <Field label={t('timelog.addCriteria')} group>
          <MultiSelect label={t('timelog.addCriteria')} placeholder={t('issues.choose')} values={criteria} options={data.availableCriteria.map((c) => ({ value: c, label: label(c) }))} onchange={(v) => (criteria = v.slice(0, 3))} />
        </Field>
        <Field label={t('timelog.details')}><select bind:value={columns}>{#each ['year', 'month', 'week', 'day'] as c (c)}<option value={c}>{t(`timelog.columns.${c}`)}</option>{/each}</select></Field>
        <button type="submit" class="primary">{t('common.apply')}</button>
      </form>
      {#if data.criteria.length === 0}
        <div class="none muted">{t('timelog.chooseCriteria')}</div>
      {:else}
        <ServerTable rows={lines} empty={t('timelog.noEntries')} columns={[
          ...data.criteria.map((c, i) => ({ id: c, header: label(c), text: (l: Line) => name(c, l.values[i]) })),
          ...data.periods.map((p) => ({ id: `p-${p}`, header: periodText(p), end: true, text: (l: Line) => (l.byPeriod.get(p) ? hours(l.byPeriod.get(p)!) : '') })),
          { id: 'total', header: t('timelog.total'), end: true, text: (l: Line) => hours(l.total) },
        ]}>
          {#snippet foot()}
            <tr class="total"><th scope="row" colspan={data!.criteria.length}>{t('timelog.total')}</th>{#each data!.periods as p (p)}<td>{periodTotal(p) ? hours(periodTotal(p)) : ''}</td>{/each}<td>{hours(data!.totalHours)}</td></tr>
          {/snippet}
        </ServerTable>
      {/if}
    </div>
  {/if}
</Shell>

<style>
  .card {
    overflow: hidden;
  }
  form {
    align-items: end;
    padding: 12px 16px;
  }
  .none {
    padding: 8px 16px 20px;
  }
  .total > * {
    font-weight: 600;
  }
  .total td {
    text-align: end;
  }
</style>
