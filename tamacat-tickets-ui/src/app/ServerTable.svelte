<script lang="ts" module>
  import type { Snippet } from 'svelte';

  export interface ServerColumn<T> {
    id: string;
    header: string;
    text?: (row: T) => string;
    cell?: Snippet<[T]>;
    /** what the server sorts by; not sortable without it */
    sort?: string;
    /** the name of the row */
    rowHeader?: boolean;
    /** numbers */
    end?: boolean;
    nowrap?: boolean;
  }
</script>

<script lang="ts" generics="T">
  import Icon from '@tamacat/svelte-ui/Icon.svelte';

  /** Rows as the server sorted and paged them. */
  let { rows, columns, sort, onsort, empty, foot }: {
    rows: readonly T[];
    columns: ServerColumn<T>[];
    sort?: { column: string; desc: boolean };
    onsort?: (column: string, desc: boolean) => void;
    empty: string;
    /** rows after the others */
    foot?: Snippet;
  } = $props();
</script>

<div class="scroll">
  <table>
    <thead>
      <tr>
        {#each columns as c (c.id)}
          {@const on = c.sort !== undefined && sort?.column === c.sort}
          <th scope="col" class:end={c.end} aria-sort={on ? (sort?.desc ? 'descending' : 'ascending') : undefined}>
            {#if c.sort && onsort}<button type="button" class="ghost" onclick={() => onsort(c.sort!, on && !sort?.desc)}>{c.header}{#if on}<Icon name={sort?.desc ? 'down' : 'up'} />{/if}</button>{:else}{c.header}{/if}
          </th>
        {/each}
      </tr>
    </thead>
    <tbody>
      {#each rows as row, i (i)}
        <tr>
          {#each columns as c (c.id)}
            <svelte:element this={c.rowHeader ? 'th' : 'td'} scope={c.rowHeader ? 'row' : undefined} class="cell" class:end={c.end} class:nowrap={c.nowrap}>{#if c.cell}{@render c.cell(row)}{:else}{c.text?.(row)}{/if}</svelte:element>
          {/each}
        </tr>
      {/each}
      {@render foot?.()}
    </tbody>
  </table>
  {#if rows.length === 0}<div class="empty muted">{empty}</div>{/if}
</div>

<style>
  .scroll {
    overflow-x: auto;
  }
  table {
    width: 100%;
    border-collapse: collapse;
  }
  thead th {
    padding: var(--pad) 10px;
    text-align: start;
    white-space: nowrap;
    font-size: var(--fs-s);
    font-weight: 600;
    color: var(--fg-2);
    background: var(--surface-2);
    border-block: 1px solid var(--border);
  }
  thead button {
    margin: -4px -8px;
    padding: 4px 8px;
    gap: 2px;
    font: inherit;
    color: inherit;
  }
  .cell,
  tbody :global(tr > *) {
    padding: var(--pad) 10px;
    text-align: start;
    font-weight: normal;
    vertical-align: top;
    overflow-wrap: anywhere;
    border-bottom: 1px solid var(--border);
  }
  tbody tr:hover {
    background: var(--surface-2);
  }
  .nowrap {
    white-space: nowrap;
  }
  thead .end,
  tbody .end {
    text-align: end;
  }
  .cell :global(a:not(:hover)) {
    text-decoration: none;
  }
  /* buttons do not make a row higher than its text */
  .cell :global(:is(button, a.button)) {
    margin-block: -6px;
  }
  .empty {
    padding: 24px 16px;
    text-align: center;
  }
</style>
