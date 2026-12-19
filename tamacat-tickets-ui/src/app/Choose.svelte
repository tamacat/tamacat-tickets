<script lang="ts">
  import { t } from '../lib/boot';

  /** Several users or groups of a list that may be long: check boxes, and a filter over the names. */
  let { items, value = $bindable(), label }: {
    items: { id: string; name: string; hint?: string }[];
    value: string[];
    label: string;
  } = $props();

  let filter = $state('');
  const shown = $derived(items.filter((i) => i.name.toLowerCase().includes(filter.trim().toLowerCase())));
</script>

{#if items.length > 10}<input type="search" placeholder={t('select.searchPlaceholder')} aria-label="{label}: {t('select.searchPlaceholder')}" bind:value={filter} />{/if}
<div role="group" aria-label={label}>
  {#each shown as i (i.id)}
    <label class="check"><input type="checkbox" checked={value.includes(i.id)} onchange={(e) => (value = e.currentTarget.checked ? [...value, i.id] : value.filter((v) => v !== i.id))} />{i.name}{#if i.hint}<span class="muted small">{i.hint}</span>{/if}</label>
  {:else}<span class="muted">{t('select.noMatch')}</span>{/each}
</div>

<style>
  div {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 4px;
    max-height: 220px;
    padding: 6px 8px;
    overflow: auto;
    border: 1px solid var(--border);
    border-radius: var(--radius-control);
  }
</style>
