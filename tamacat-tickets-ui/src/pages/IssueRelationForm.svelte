<script lang="ts">
  import { api, errorText } from '../lib/api';
  import { t } from '../lib/boot';
  import { focus } from '../app/form.ts';

  /** Adding related issues (Redmine's new-relation form): a type, issue numbers ("12, 13") and a delay for precedes / follows. */
  let { issueId, onsaved }: { issueId: number; onsaved: () => void } = $props();

  const TYPES = ['relates', 'duplicates', 'duplicated', 'blocks', 'blocked', 'precedes', 'follows', 'copied_to', 'copied_from'];
  let open = $state(false);
  let type = $state('relates');
  let to = $state('');
  let delay = $state('');
  let errors = $state.raw<string[]>([]);
  const delayed = $derived(type === 'precedes' || type === 'follows');

  async function save(ev: SubmitEvent) {
    ev.preventDefault();
    try {
      const { results } = await api.post<{ results: { issueTo: string; id: number | null; errors: Record<string, string> }[] }>(
        `/api/issues/${issueId}/relations`, { relation_type: type, issue_to_id: to, delay: delayed ? String(delay ?? '') : null });
      const failed = results.filter((x) => x.id === null);
      errors = failed.map((x) => `${x.issueTo ? `#${x.issueTo.replace(/^#/, '').trim()}: ` : ''}${Object.values(x.errors).map((k) => t(k)).join(', ')}`);
      if (failed.length < results.length) onsaved();
      if (failed.length === 0) {
        to = '';
        open = false;
      }
    } catch (e) {
      errors = [errorText(e)];
    }
  }
</script>

{#if !open}
  <div><button type="button" onclick={() => (open = true)}>{t('relation.add')}</button></div>
{:else}
  <form class="row" onsubmit={save}>
    <select aria-label={t('issue.relatedIssues')} bind:value={type}>{#each TYPES as x (x)}<option value={x}>{t(`relation.${x}`)}</option>{/each}</select>
    <input bind:value={to} placeholder={t('relation.issues')} aria-label={t('relation.issues')} {@attach focus} />
    {#if delayed}<input type="number" bind:value={delay} placeholder={t('relation.delay')} aria-label={t('relation.delay')} />{/if}
    <button type="submit" class="primary">{t('common.add')}</button>
    <button type="button" onclick={() => { open = false; errors = []; }}>{t('common.cancel')}</button>
  </form>
  {#each errors as e, i (i)}<div class="error" role="alert">{e}</div>{/each}
{/if}

<style>
  .error {
    color: var(--bad);
  }
</style>
