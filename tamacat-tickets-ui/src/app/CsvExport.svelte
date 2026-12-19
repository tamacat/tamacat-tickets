<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Modal from '@tamacat/svelte-ui/Modal.svelte';

  import { boot, t, url } from '../lib/boot';

  /**
   * The CSV export options (Redmine's "CSV export options" dialog, T-210): the selected columns or all of
   * them, the description and the last notes (issues), the encoding and the field separator.
   */
  let { path, params, columns, blocks = false, limitNotice, onclose }: {
    /** /api/issues/csv or /api/time_entries/csv */
    path: string;
    /** the list's query parameters (filters, sort, project, query_id) */
    params: URLSearchParams;
    /** the columns the list shows */
    columns: string[];
    /** offer the description and the last notes (the issue list) */
    blocks?: boolean;
    /** shown when the export is cut at issues_export_limit */
    limitNotice?: string;
    onclose: () => void;
  } = $props();

  let all = $state('selected');
  let description = $state(false);
  let lastNotes = $state(false);
  let encoding = $state('UTF-8');
  let separator = $state(',');

  function download() {
    const p = new URLSearchParams(params);
    ['page', 'per_page', 'c[]', 'encoding', 'field_separator'].forEach((k) => p.delete(k));
    (all === 'all' ? ['all_inline'] : columns).forEach((c) => p.append('c[]', c));
    if (blocks && description) p.append('c[]', 'description');
    if (blocks && lastNotes) p.append('c[]', 'last_notes');
    p.set('encoding', encoding);
    p.set('field_separator', separator);
    window.location.href = url(`${path}?${p.toString()}`);
    onclose();
  }
</script>

<Modal title={t('csv.title')} confirmLabel={t('csv.export')} {onclose} onconfirm={download}>
  <div class="stack" role="radiogroup" aria-label={t('csv.title')}>
    <label class="check"><input type="radio" name="columns" bind:group={all} value="selected" />{t('csv.selectedColumns')}</label>
    <label class="check"><input type="radio" name="columns" bind:group={all} value="all" />{t('csv.allColumns')}</label>
  </div>
  {#if blocks}
    <div class="row">
      <label class="check"><input type="checkbox" bind:checked={description} />{t('field.description')}</label>
      <label class="check"><input type="checkbox" bind:checked={lastNotes} />{t('csv.lastNotes')}</label>
    </div>
  {/if}
  <Field label={t('csv.encoding')}>
    <select bind:value={encoding}>{#each ['UTF-8', boot.locale === 'ja' ? 'CP932' : 'ISO-8859-1'] as x (x)}<option value={x}>{x}</option>{/each}</select>
  </Field>
  <Field label={t('csv.separator')}>
    <select bind:value={separator}><option value=",">{t('csv.comma')}</option><option value=";">{t('csv.semicolon')}</option></select>
  </Field>
  {#if limitNotice}<div class="warn">{limitNotice}</div>{/if}
</Modal>

<style>
  .stack {
    gap: 4px;
  }
  .warn {
    color: var(--warn);
  }
</style>
