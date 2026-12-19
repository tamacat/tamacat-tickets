<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Modal from '@tamacat/svelte-ui/Modal.svelte';

  import { api, fieldError } from '../lib/api';
  import { t } from '../lib/boot';
  import type { ContextMenuData } from './bulk.ts';
  import { formError } from './form.ts';

  /** Deletes the issues, asking what to do with their spent time (Redmine's issues/destroy). */
  let { menu, onclose, ondeleted }: { menu: ContextMenuData; onclose: () => void; ondeleted: () => void } = $props();

  let todo = $state('destroy');
  let reassign = $state('');
  let error = $state.raw<unknown>(null);
  const todos = $derived(['destroy', 'nullify', ...(menu.projectId !== null ? ['reassign'] : [])]);
  const TEXTS: Record<string, string> = { destroy: 'bulk.todoDestroy', nullify: 'bulk.todoNullify', reassign: 'bulk.todoReassign' };

  async function submit() {
    error = null;
    try {
      await api.post('/api/issues/destroy', {
        ids: menu.ids,
        ...(menu.hours > 0 ? { todo, reassign_to_id: todo === 'reassign' ? reassign : undefined } : {}),
      });
    } catch (e) {
      error = e;
      return;
    }
    ondeleted();
  }
</script>

<Modal title={t(menu.ids.length > 1 ? 'bulk.deletePlural' : 'bulk.delete')} confirmLabel={t('common.delete')} danger {onclose} onconfirm={submit}>
  <div>{t('bulk.confirmDelete')}</div>
  {#if menu.descendants > 0}<div>{t('bulk.descendants', { n: menu.descendants })}</div>{/if}
  {#if menu.hours > 0}
    <Field label={t('bulk.hours', { hours: menu.hours.toFixed(2) })} group error={fieldError(error, 'reassign_to_id') ?? fieldError(error, 'issue_id')}>
      {#each todos as x (x)}<label class="check"><input type="radio" name="todo" bind:group={todo} value={x} />{t(TEXTS[x])}</label>{/each}
      {#if todo === 'reassign'}<input bind:value={reassign} inputmode="numeric" aria-label={t('bulk.todoReassign')} />{/if}
    </Field>
  {/if}
  {#if formError(error, 'reassign_to_id', 'issue_id')}<div class="error" role="alert">{formError(error, 'reassign_to_id', 'issue_id')}</div>{/if}
</Modal>

<style>
  .error {
    color: var(--bad);
  }
</style>
