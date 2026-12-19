<script lang="ts" module>
  export interface Ref {
    id: number;
    name: string;
    identifier: string;
  }

  export interface CalIssue {
    id: number;
    tracker: string;
    subject: string;
    project: Ref;
    status: string;
    closed: boolean;
    closedOn: string | null;
    priority: string;
    private: boolean;
    startDate: string | null;
    dueDate: string | null;
    assignedTo: string | null;
  }

  export interface Month {
    project?: Ref;
    month: number;
    start: string;
    end: string;
    today: string;
    firstWday: number;
    nonWorkingDays: number[];
    issues: CalIssue[];
    versions: { id: number; name: string; date: string; project: Ref }[];
  }
</script>

<script lang="ts">
  import { t, url } from '../lib/boot';
  import { dayText } from '../lib/dates';
  import { issuePath } from '../lib/issues';
  import { addDays, cwday, cweek, dayName, formatDate, iso, parse, shortDayName } from './days.ts';

  /** The month with the issues and versions on their days (Redmine's calendar). */
  let { data }: { data: Month } = $props();

  const MARKS = {
    starting: ['▶', 'calendar.starting'],
    ending: ['◀', 'calendar.ending'],
    both: ['◆', 'calendar.startingEnding'],
  } as const;

  const weeks = $derived.by(() => {
    const list: Date[][] = [];
    for (let d = parse(data.start); iso(d) <= data.end; d = addDays(d, 7)) list.push(Array.from({ length: 7 }, (_, i) => addDays(d, i)));
    return list;
  });

  function byDay<T>(list: T[], day: (x: T) => string | null): Map<string | null, T[]> {
    const map = new Map<string | null, T[]>();
    for (const x of list) map.set(day(x), [...(map.get(day(x)) ?? []), x]);
    return map;
  }

  // Calendar#events_on: by due date (issues, then versions), then the issues that start on the day
  const ending = $derived(byDay(data.issues, (i) => i.dueDate));
  const starting = $derived(byDay(data.issues.filter((i) => i.startDate !== i.dueDate), (i) => i.startDate));
  const versions = $derived(byDay(data.versions, (v) => v.date));

  /** Calendar#week_number: the week of the week's Thursday-ish day ((11 - cwday) % 7 days later). */
  const weekNumber = (day: Date) => cweek(addDays(day, (11 - cwday(day)) % 7));
  /** String#truncate(30): 27 characters and "...". */
  const truncate = (s: string) => ([...s].length > 30 ? `${[...s].slice(0, 27).join('')}...` : s);

  /** render_issue_tooltip */
  const tooltip = (i: CalIssue) => [
    `${i.tracker} #${i.id}: ${i.subject}`,
    '',
    `${t('field.project')}: ${i.project.name}`,
    `${t('field.status')}: ${i.status}${i.closed && i.closedOn ? ` (${dayText(i.closedOn)})` : ''}`,
    `${t('field.startDate')}: ${formatDate(i.startDate)}`,
    `${t('field.dueDate')}: ${formatDate(i.dueDate)}`,
    `${t('field.assignedTo')}: ${i.assignedTo ?? ''}`,
    `${t('field.priority')}: ${i.priority}`,
  ].join('\n');
</script>

{#snippet mark(kind: keyof typeof MARKS)}<span class="mark {kind}" role="img" aria-label={t(MARKS[kind][1])}>{MARKS[kind][0]}</span>{/snippet}

{#snippet issue(i: CalIssue, day: string)}
  <div class="event" title={tooltip(i)}>
    {data.project?.id === i.project.id ? '' : `${i.project.name} - `}{@render mark(i.startDate === i.dueDate ? 'both' : i.startDate === day ? 'starting' : 'ending')}
    <a href={url(issuePath(i.id))} class:ttkt-issue-closed={i.closed}>{i.tracker} #{i.id}</a>: {truncate(i.subject)}
  </div>
{/snippet}

<div class="scroll card">
  <table>
    <thead>
      <tr><th scope="col" class="week"><span class="sr-only">{t('calendar.week')}</span></th>{#each { length: 7 } as _, i (i)}<th scope="col">{dayName(data.firstWday + i)}</th>{/each}</tr>
    </thead>
    <tbody>
      {#each weeks as week (iso(week[0]))}
        <tr>
          <th scope="row" class="week muted">{weekNumber(week[0])}</th>
          {#each week as day (iso(day))}
            {@const key = iso(day)}
            <td class:today={key === data.today} class:off={data.nonWorkingDays.includes(cwday(day))} class:other={day.getUTCMonth() + 1 !== data.month} aria-current={key === data.today ? 'date' : undefined}>
              <div class="day">{day.getUTCDate()} <span class="muted small">({shortDayName(cwday(day))})</span></div>
              {#each ending.get(key) ?? [] as i (i.id)}{@render issue(i, key)}{/each}
              {#each versions.get(key) ?? [] as v (v.id)}
                <div class="event" title={formatDate(v.date)}><span aria-hidden="true">📦</span> {data.project?.id === v.project.id ? '' : `${v.project.name} - `}<a href={url(`/versions/${v.id}`)}>{v.name}</a></div>
              {/each}
              {#each starting.get(key) ?? [] as i (i.id)}{@render issue(i, key)}{/each}
            </td>
          {/each}
        </tr>
      {/each}
    </tbody>
  </table>
</div>
<div class="row muted small legend">{#each ['starting', 'ending', 'both'] as const as k (k)}<span>{@render mark(k)} {t(MARKS[k][1])}</span>{/each}</div>

<style>
  .scroll {
    overflow-x: auto;
  }
  table {
    width: 100%;
    min-width: 760px;
    table-layout: fixed;
    border-collapse: collapse;
    font-size: var(--fs-s);
  }
  th,
  td {
    padding: 4px 6px;
    vertical-align: top;
    border: 1px solid var(--border);
  }
  thead th {
    background: var(--surface-2);
  }
  td {
    height: 6rem;
    overflow-wrap: anywhere;
  }
  .week {
    width: 2.6rem;
    font-weight: normal;
  }
  .day {
    text-align: end;
  }
  .off {
    background: var(--surface-2);
  }
  .today {
    background: var(--warn-bg);
  }
  .today .day {
    font-weight: 700;
  }
  .other > * {
    opacity: 0.6;
  }
  .event {
    margin-top: 2px;
  }
  .mark {
    margin-right: 2px;
    font-size: 0.75em;
    color: var(--ok);
  }
  .ending {
    color: var(--bad);
  }
  .both {
    color: var(--warn);
  }
  .legend {
    gap: 6px 20px;
  }
</style>
