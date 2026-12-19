<script lang="ts" module>
  import type { IssueRow } from '../lib/issues';
  import { dateText } from '../lib/dates';

  export interface Group {
    key: string;
    label: string | null;
    count: number;
    totals: Record<string, number>;
  }

  export type Row = IssueRow & { group?: string };
</script>

<script lang="ts">
  import type { Snippet } from 'svelte';
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import { labels } from '@tamacat/svelte-ui/labels';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { t, url } from '../lib/boot';
  import { COLUMNS, overdue, rowMarker } from './issue-columns.ts';
  import { loadWidths, minWidth, storeWidths, widthOf, type Widths } from './issue-widths.ts';
  import { projectPath } from '../lib/projects';

  /**
   * The issue list's rows as the server sorted, grouped and paged them (DataTable of the shared components
   * works on rows that are all in the browser). Columns can be resized, rows selected.
   */
  let { rows, columns, groups, groupBy, groupText, sort, onsort, selected, onselect, onmenu, priorities, loading }: {
    rows: readonly Row[];
    /** the columns after the number */
    columns: string[];
    groups: Group[];
    groupBy: string | null;
    groupText: Snippet<[Group]>;
    sort?: { column: string; desc: boolean };
    onsort: (column: string, desc: boolean) => void;
    selected: number[];
    onselect: (ids: number[]) => void;
    /** the context menu of a row is asked for */
    onmenu: (row: Row, x: number, y: number) => void;
    /** Redmine's position_name by priority */
    priorities: Map<number, string | undefined>;
    loading: boolean;
  } = $props();

  const SELECT_WIDTH = 34;
  let widths = $state<Widths>(loadWidths());
  let room = $state(0);

  const ids = $derived(['id', ...columns]);
  const fixed = $derived(ids.reduce((n, id) => (id === 'subject' ? n : n + widthOf(id, widths)), SELECT_WIDTH));
  /** room to spare goes to the subject */
  const width = (id: string) => (id === 'subject' ? Math.max(widthOf(id, widths), Math.floor(room - fixed)) : widthOf(id, widths));
  const total = $derived(ids.reduce((n, id) => n + width(id), SELECT_WIDTH));
  const chosen = $derived(new Set(selected));
  const chosenHere = $derived(rows.filter((r) => chosen.has(r.id)).length);

  /** The rows in their groups, in the order the server gave them. */
  const parts = $derived.by(() => {
    const list: { key: string; group?: Group; rows: Row[] }[] = [];
    for (const r of rows) {
      const last = list[list.length - 1];
      if (last && (!groupBy || last.key === (r.group ?? ''))) last.rows.push(r);
      else list.push({ key: groupBy ? r.group ?? '' : '', group: groupBy ? groups.find((g) => g.key === r.group) : undefined, rows: [r] });
    }
    return list;
  });

  const header = (id: string) => (id === 'id' ? '#' : t(COLUMNS[id].label));

  export const customized = () => Object.keys(widths).length > 0;
  export function resetWidths(): void {
    widths = {};
    storeWidths({});
  }

  function setWidth(id: string, w: number) {
    widths = { ...widths, [id]: Math.max(minWidth(id), Math.round(w)) };
  }

  function startResize(e: PointerEvent, id: string) {
    const handle = e.currentTarget as HTMLElement;
    const x = e.clientX;
    const w = width(id);
    e.preventDefault();
    handle.setPointerCapture(e.pointerId);
    const move = (m: PointerEvent) => setWidth(id, w + m.clientX - x);
    handle.addEventListener('pointermove', move);
    handle.addEventListener('lostpointercapture', () => {
      handle.removeEventListener('pointermove', move);
      storeWidths($state.snapshot(widths));
    }, { once: true });
  }

  function keyResize(e: KeyboardEvent, id: string) {
    if (e.key !== 'ArrowLeft' && e.key !== 'ArrowRight') return;
    e.preventDefault();
    setWidth(id, width(id) + (e.key === 'ArrowRight' ? 10 : -10));
    storeWidths($state.snapshot(widths));
  }

  function context(e: MouseEvent, row: Row) {
    e.preventDefault();
    // the keyboard's menu key gives no point: below the focused element
    const at = (e.target as HTMLElement).getBoundingClientRect();
    onmenu(row, e.clientX || at.left, e.clientY || at.bottom);
  }
</script>

{#snippet cell(c: string, i: Row)}
  {#if c === 'project'}<a href={url(projectPath(i.project.identifier))}>{i.project.name}</a>
  {:else if c === 'subject'}<a href={url(`/issues/${i.id}`)}>{i.subject}</a>
  {:else if c === 'parent'}{#if i.parentId}<a href={url(`/issues/${i.parentId}`)}>#{i.parentId}</a>{/if}
  {:else if c === 'due_date' && overdue(i)}<span class="ttkt-overdue">{dateText(i.dueDate)}</span>
  {:else}{COLUMNS[c].text(i)}{/if}
{/snippet}

<div class="scroll" class:busy={loading && rows.length > 0} bind:clientWidth={room}>
  <table style:width="{total}px">
    <colgroup>
      <col style:width="{SELECT_WIDTH}px" />
      {#each ids as id (id)}<col style:width="{width(id)}px" />{/each}
    </colgroup>
    <thead>
      <tr>
        <td><label class="pick"><input type="checkbox" aria-label={t('bulk.selectAll')} disabled={rows.length === 0} checked={chosenHere > 0 && chosenHere === rows.length}
          indeterminate={chosenHere > 0 && chosenHere < rows.length} onchange={(e) => onselect(e.currentTarget.checked ? rows.map((r) => r.id) : [])} /></label></td>
        {#each ids as id (id)}
          {@const on = sort?.column === id}
          <th scope="col" aria-sort={on ? (sort?.desc ? 'descending' : 'ascending') : 'none'}>
            <button type="button" class="ghost sort" onclick={() => onsort(id, on && !sort?.desc)}><span>{header(id)}</span>{#if on}<Icon name={sort?.desc ? 'down' : 'up'} />{/if}</button>
            <!-- a separator that can be moved is a widget (WAI-ARIA window splitter) -->
            <!-- svelte-ignore a11y_no_noninteractive_tabindex, a11y_no_noninteractive_element_interactions -->
            <span class="resizer" role="separator" aria-orientation="vertical" aria-label={labels.resize.replace('{name}', header(id))} aria-valuenow={width(id)} tabindex="0"
              onpointerdown={(e) => startResize(e, id)} onkeydown={(e) => keyResize(e, id)}></span>
          </th>
        {/each}
      </tr>
    </thead>
    {#each parts as p, n (n)}
      <tbody>
        {#if p.group}<tr class="group"><th scope="rowgroup" colspan={ids.length + 1}>{@render groupText(p.group)}</th></tr>{/if}
        {#each p.rows as i (i.id)}
          <tr class:chosen={chosen.has(i.id)} oncontextmenu={(e) => context(e, i)}>
            <td class="nopad"><label class="pick"><input type="checkbox" aria-label="#{i.id}" checked={chosen.has(i.id)}
              onchange={(e) => onselect(e.currentTarget.checked ? [...selected, i.id] : selected.filter((x) => x !== i.id))} /></label></td>
            <td><span class={rowMarker(i, priorities)}><a href={url(`/issues/${i.id}`)}>{i.id}</a></span></td>
            {#each columns as c (c)}<svelte:element this={c === 'subject' ? 'th' : 'td'} scope={c === 'subject' ? 'row' : undefined}>{@render cell(c, i)}</svelte:element>{/each}
          </tr>
        {/each}
      </tbody>
    {/each}
  </table>
  {#if rows.length === 0}<div class="empty muted">{#if loading}<Spinner />{:else}{t('issues.none')}{/if}</div>{/if}
</div>

<style>
  .scroll {
    overflow-x: auto;
  }
  .busy {
    opacity: 0.6;
  }
  table {
    table-layout: fixed;
    border-collapse: separate;
    border-spacing: 0;
  }
  thead :is(th, td) {
    position: relative;
    padding: 0;
    background: var(--surface-2);
    border-block: 1px solid var(--border);
  }
  .sort {
    width: 100%;
    gap: 2px;
    padding: var(--pad) 10px;
    font-size: var(--fs-s);
    font-weight: 600;
    color: var(--fg-2);
  }
  .sort span {
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .resizer {
    position: absolute;
    top: 0;
    right: 0;
    width: 9px;
    height: 100%;
    cursor: col-resize;
    touch-action: none;
  }
  .resizer::after {
    content: '';
    position: absolute;
    inset: 25% 0 25% auto;
    width: 1px;
    background: var(--border-strong);
  }
  .resizer:hover::after {
    inset: 0 0 0 auto;
    width: 2px;
    background: var(--accent);
  }
  tbody :is(th, td) {
    padding: var(--pad) 10px;
    text-align: start;
    font-weight: normal;
    vertical-align: top;
    overflow-wrap: anywhere;
    border-bottom: 1px solid var(--border);
  }
  tbody tr:hover > * {
    background-color: var(--surface-2);
  }
  tbody tr.chosen > * {
    background-color: var(--accent-bg);
  }
  tbody .group th {
    font-weight: 600;
    background: var(--surface-2);
  }
  tbody .nopad {
    padding: 0;
  }
  /* the whole cell is the target */
  .pick {
    display: flex;
    padding: calc(var(--pad) + 3px) 10px;
    cursor: pointer;
  }
  a:not(:hover) {
    text-decoration: none;
  }
  .empty {
    padding: 32px 16px;
    text-align: center;
  }
</style>
