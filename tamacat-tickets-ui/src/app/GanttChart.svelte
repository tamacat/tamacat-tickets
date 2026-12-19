<script lang="ts" module>
  interface Coords {
    start?: number;
    end?: number;
    barStart?: number;
    barEnd?: number;
    barProgressEnd?: number;
    barLateEnd?: number;
  }

  export interface GanttRow {
    kind: 'project' | 'version' | 'issue';
    id: number;
    level: number;
    name: string;
    identifier: string | null;
    hasChildren: boolean;
    markers: boolean;
    label: string | null;
    coords: Coords;
    classes: string[];
    issue?: {
      tracker: string;
      status: string;
      closed: boolean;
      priority: string;
      doneRatio: number;
      project: { id: number; name: string };
      assignedTo: string | null;
      startDate: string | null;
      dueDate: string | null;
    };
    relations?: Record<string, number[]>;
  }

  export interface Chart {
    months: number;
    zoom: number;
    dateFrom: string;
    dateTo: string;
    today: string;
    nonWorkingDays: number[];
    rows: GanttRow[];
  }

  /** Gantt::DRAW_TYPES */
  export const DRAW_TYPES: Record<string, { color: string; label: string }> = {
    blocks: { color: '#fa5252', label: 'relation.blocks' },
    precedes: { color: '#228be6', label: 'relation.precedes' },
  };
</script>

<script lang="ts">
  import { SvelteSet } from 'svelte/reactivity';

  import { t, url } from '../lib/boot';
  import { dateText, monthText } from '../lib/dates';
  import { issuePath } from '../lib/issues';
  import { projectPath } from '../lib/projects';
  import { addDays, addMonths, cwday, cweek, daysBetween, monthName, parse, shortDayName } from './days.ts';

  /** The Gantt chart (T-606), at the positions the server computed. Read only. */
  let { data, relations }: { data: Chart; relations: boolean } = $props();

  const SUBJECT_WIDTH = 330;
  const HEADER = 18;
  const ROW = 20;

  const collapsed = new SvelteSet<string>();
  const key = (r: GanttRow) => `${r.kind}-${r.id}`;

  /** The rows that are not under collapsed ones (by the tree's levels). */
  const rows = $derived.by(() => {
    const out: GanttRow[] = [];
    let below: number | null = null;
    for (const r of data.rows) {
      if (below !== null && r.level > below) continue;
      out.push(r);
      below = collapsed.has(key(r)) ? r.level : null;
    }
    return out;
  });

  const zoom = $derived(2 ** data.zoom);
  const from = $derived(parse(data.dateFrom));
  const to = $derived(parse(data.dateTo));
  const totalDays = $derived(daysBetween(from, to) + 1);
  const width = $derived(totalDays * zoom);
  const showWeeks = $derived(data.zoom > 1);
  const showDays = $derived(data.zoom > 2);
  const showDayNumbers = $derived(data.zoom > 3);
  const headers = $derived(HEADER * (1 + Number(showWeeks) + Number(showDays) + Number(showDayNumbers)));
  const top = (n: number) => headers + 8 + n * ROW;
  const body = $derived(Math.max(ROW * (rows.length + 2), 206));

  interface Cell {
    left: number;
    width: number;
    text: string;
    title?: string;
  }

  const months = $derived.by(() => {
    const cells: Cell[] = [];
    let left = 0;
    for (let m = 0, f = from; m < data.months; m++, f = addMonths(f, 1)) {
      const w = daysBetween(f, addMonths(f, 1)) * zoom;
      cells.push({ left, width: w, text: monthText(f.getUTCFullYear(), f.getUTCMonth() + 1), title: `${monthName(f.getUTCMonth() + 1)} ${f.getUTCFullYear()}` });
      left += w;
    }
    return cells;
  });

  const weeks = $derived.by(() => {
    const cells: Cell[] = [];
    if (!showWeeks) return cells;
    let day = from;
    let left = 0;
    while (day <= to) {
      const n = Math.min(8 - cwday(day), daysBetween(day, to) + 1);
      // the days before the first Monday have no number
      cells.push({ left, width: n * zoom, text: n * zoom >= 16 && cwday(day) === 1 ? String(cweek(day)) : '' });
      left += n * zoom;
      day = addDays(day, n);
    }
    return cells;
  });

  const days = $derived(showDays ? Array.from({ length: totalDays }, (_, n) => {
    const d = addDays(from, n);
    // day_letter: the first letter of the abbreviated day name
    return { left: n * zoom, number: d.getUTCDate(), letter: [...shortDayName(cwday(d))][0], off: data.nonWorkingDays.includes(cwday(d)) };
  }) : []);

  const todayLeft = $derived(data.today >= data.dateFrom && data.today <= data.dateTo ? Math.floor((daysBetween(from, parse(data.today)) + 1) * zoom) - 1 : null);

  /** The relation arrows: from the end of a bar to the start of the other one. */
  const arrows = $derived.by(() => {
    if (!relations) return [];
    const at = new Map(rows.flatMap((r, n) => (r.kind === 'issue' ? [[r.id, { r, y: top(n) + 6 }] as const] : [])));
    return [...at.values()].flatMap(({ r, y: a }) => Object.entries(r.relations ?? {}).flatMap(([type, ids]) => ids.flatMap((id) => {
      const target = at.get(id);
      if (!target || r.coords.barEnd === undefined || target.r.coords.barStart === undefined) return [];
      const x1 = r.coords.barEnd - 2;
      const x2 = target.r.coords.barStart;
      const b = target.y;
      const points = x2 - 8 >= x1 + 8
        ? `${x1},${a} ${x2 - 8},${a} ${x2 - 8},${b} ${x2},${b}`
        : `${x1},${a} ${x1 + 8},${a} ${x1 + 8},${(a + b) / 2} ${x2 - 8},${(a + b) / 2} ${x2 - 8},${b} ${x2},${b}`;
      return [{ key: `${r.id}-${type}-${id}`, points, head: `${x2},${b} ${x2 - 5},${b - 4} ${x2 - 5},${b + 4}`, color: DRAW_TYPES[type]?.color ?? '#888' }];
    })));
  });

  function toggle(r: GanttRow) {
    if (!collapsed.delete(key(r))) collapsed.add(key(r));
  }

  function tooltip(r: GanttRow): string {
    const i = r.issue!;
    return [
      `${i.tracker} #${r.id}: ${r.name}`,
      '',
      `${t('field.project')}: ${i.project.name}`,
      `${t('field.status')}: ${i.status}`,
      `${t('field.startDate')}: ${dateText(i.startDate)}`,
      `${t('field.dueDate')}: ${dateText(i.dueDate)}`,
      `${t('field.assignedTo')}: ${i.assignedTo ?? ''}`,
      `${t('field.priority')}: ${i.priority}`,
    ].join('\n');
  }
</script>

{#snippet head(cells: Cell[], line: number)}
  {#each cells as c (c.left)}<div class="head" style:left="{c.left}px" style:top="{line * HEADER}px" style:width="{c.width}px" title={c.title}>{c.text}</div>{/each}
{/snippet}

{#snippet bar(r: GanttRow, n: number, kind: string, end: number)}
  <div class="bar {kind} {r.kind}" class:parent={r.kind !== 'issue' || r.markers} style:top="{top(n) + (r.kind === 'issue' && !r.markers ? 2 : 4)}px" style:left="{r.coords.barStart}px" style:width="{Math.max(end - r.coords.barStart! - 2, 0)}px"></div>
{/snippet}

<div class="chart card" style:height="{headers + body + 18}px">
  <div class="subjects" style:width="{SUBJECT_WIDTH}px">
    <div class="corner" style:height="{headers}px"></div>
    {#each rows as r, n (key(r))}
      {@const indent = 4 + r.level * 20 + (r.hasChildren ? 0 : 18)}
      {@const open = !collapsed.has(key(r))}
      <div class="subject" class:strong={r.kind !== 'issue'} class:late={r.classes.includes('overdue') || r.classes.includes('behind-schedule')} class:ttkt-issue-closed={r.classes.includes('closed')}
        style:top="{top(n)}px" style:left="{indent}px" style:width="{SUBJECT_WIDTH - indent}px" title={r.kind === 'issue' ? r.name : undefined}>
        {#if r.hasChildren}<button type="button" class="ghost fold" aria-expanded={open} aria-label="{t(open ? 'gantt.collapse' : 'gantt.expand')}: {r.name}" onclick={() => toggle(r)}>{open ? '▾' : '▸'}</button>{/if}
        {#if r.kind === 'project'}<span aria-hidden="true">🗂</span> <a href={url(projectPath(r.identifier ?? String(r.id)))}>{r.name}</a>
        {:else if r.kind === 'version'}<span aria-hidden="true">📦</span> <a href={url(`/versions/${r.id}`)}>{r.name}</a>
        {:else}<a href={url(issuePath(r.id))}>{r.issue!.tracker} #{r.id}</a>: {r.name}{/if}
      </div>
    {/each}
  </div>
  <!-- svelte-ignore a11y_no_noninteractive_tabindex (a part that scrolls must be reachable by keyboard) -->
  <div class="scroll" role="region" tabindex="0" aria-label={t('gantt.title')}>
    <div class="area" style:width="{width}px" style:height="{headers + body}px">
      {@render head(months, 0)}
      {@render head(weeks, 1)}
      {#each days as d (d.left)}
        {#if d.off}<div class="off" style:left="{d.left}px" style:top="{headers}px" style:width="{zoom}px" style:height="{body}px"></div>{/if}
        {#if showDayNumbers}<div class="head" style:left="{d.left}px" style:top="{2 * HEADER}px" style:width="{zoom}px">{d.number}</div>{/if}
        <div class="head" style:left="{d.left}px" style:top="{(showDayNumbers ? 3 : 2) * HEADER}px" style:width="{zoom}px">{d.letter}</div>
      {/each}
      {#each rows as r, n (key(r))}
        {@const c = r.coords}
        {#if c.barStart !== undefined && c.barEnd !== undefined}
          {@render bar(r, n, 'todo', c.barEnd)}
          {#if c.barLateEnd !== undefined}{@render bar(r, n, 'delay', c.barLateEnd)}{/if}
          {#if c.barProgressEnd !== undefined}{@render bar(r, n, 'done', c.barProgressEnd)}{/if}
        {/if}
        {#if r.markers}
          {#if c.start !== undefined}<div class="marker" aria-hidden="true" style:top="{top(n) + 1}px" style:left="{c.start - 5}px">◆</div>{/if}
          {#if c.end !== undefined}<div class="marker" aria-hidden="true" style:top="{top(n) + 1}px" style:left="{c.end - 7}px">◆</div>{/if}
        {/if}
        {#if r.label !== null}<div class="label" class:strong={r.kind !== 'issue'} style:top="{top(n)}px" style:left="{(c.barEnd ?? 0) + 8}px">{r.label}</div>{/if}
        {#if r.kind === 'issue' && c.barStart !== undefined && c.barEnd !== undefined}
          <div class="tip" title={tooltip(r)} style:top="{top(n)}px" style:left="{c.barStart}px" style:width="{c.barEnd - c.barStart}px"></div>
        {/if}
      {/each}
      {#if todayLeft !== null}<div class="today" title={dateText(data.today)} style:left="{todayLeft}px" style:top="{headers + 1}px" style:height="{body}px"></div>{/if}
      {#if arrows.length > 0}
        <svg {width} height={headers + body} aria-hidden="true">
          {#each arrows as a (a.key)}<polyline points={a.points} fill="none" stroke={a.color} stroke-width="1.5" /><polygon points={a.head} fill={a.color} />{/each}
        </svg>
      {/if}
    </div>
  </div>
</div>

<style>
  .chart {
    display: flex;
    overflow: hidden;
    font-size: 0.8rem;
  }
  .subjects {
    position: relative;
    flex: none;
    max-width: 45%;
    overflow: hidden;
    border-right: 1px solid var(--border);
  }
  .corner {
    background: var(--surface-2);
    border-bottom: 1px solid var(--border);
  }
  .subject {
    position: absolute;
    height: 20px;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .subject a:not(:hover) {
    text-decoration: none;
  }
  .ttkt-issue-closed a:not(:hover) {
    text-decoration: line-through;
  }
  .late,
  .late a {
    color: var(--bad);
  }
  .strong {
    font-weight: 600;
  }
  .fold {
    width: 18px;
    height: 18px;
    min-height: 0;
    padding: 0;
    justify-content: center;
  }
  .scroll {
    position: relative;
    flex: 1;
    overflow: auto hidden;
  }
  .area {
    position: relative;
  }
  .area > * {
    position: absolute;
  }
  .head {
    height: 18px;
    overflow: hidden;
    line-height: 18px;
    text-align: center;
    background: var(--surface-2);
    border-right: 1px solid var(--border);
    border-bottom: 1px solid var(--border);
  }
  .off {
    background: rgb(127 127 127 / 10%);
  }
  .bar {
    height: 8px;
    background: #ced4da;
  }
  .bar.parent {
    background: #868e96;
  }
  .bar.issue.parent {
    height: 6px;
  }
  .bar.project {
    background: #adb5bd;
  }
  .bar.version {
    background: #a5d8ff;
  }
  .bar.delay {
    background: #ffa8a8;
  }
  .bar.delay.version {
    background: #ff8787;
  }
  .bar.done {
    background: #8ce99a;
  }
  .bar.done.version {
    background: #51cf66;
  }
  .marker {
    width: 10px;
    font-size: 10px;
    line-height: 12px;
    color: var(--fg-3);
  }
  .label {
    white-space: nowrap;
    font-size: 0.75rem;
    color: var(--fg-2);
  }
  .tip {
    height: 12px;
  }
  .today {
    width: 1px;
    border-left: 1px dashed var(--bad);
  }
  svg {
    inset: 0 auto auto 0;
    pointer-events: none;
  }
</style>
