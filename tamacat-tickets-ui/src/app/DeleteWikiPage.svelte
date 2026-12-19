<script lang="ts">
  import { untrack } from 'svelte';
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Modal from '@tamacat/svelte-ui/Modal.svelte';

  import { api, ApiError, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import ParentPage from './ParentPage.svelte';
  import { apiPath, wikiPath, type PageData } from './wiki-data.ts';

  /** Deleting a page: with pages below, Redmine asks what becomes of them. */
  let { data, onclose }: { data: PageData; onclose: () => void } = $props();

  // shown also when the server knows of pages that were added since
  let children = $state(untrack(() => (data.children ?? []).length > 0));
  let todo = $state('nullify');
  let target = $state('');
  let error = $state('');

  async function run() {
    error = '';
    try {
      await api.del(apiPath('page', data.page.title, children ? { todo, reassign_to_id: todo === 'reassign' ? target : null } : {}));
      window.location.href = url(wikiPath(undefined, 'index'));
    } catch (e) {
      if (e instanceof ApiError && e.key === 'error.wiki.children') children = true;
      else error = errorText(e);
    }
  }
</script>

<Modal title={t('wiki.deleteTitle', { title: data.page.prettyTitle })} confirmLabel={t('wiki.delete')} danger canConfirm={!children || todo !== 'reassign' || target !== ''} onconfirm={run} {onclose}>
  {#if error}<Alert tone="bad">{error}</Alert>{/if}
  {#if !children}
    <p>{t('wiki.confirmDelete')}</p>
  {:else}
    <p>{t('wiki.hasChildren')}</p>
    {#each [['nullify', 'wiki.todoNullify'], ['destroy', 'wiki.todoDestroy'], ['reassign', 'wiki.todoReassign']] as [value, label] (value)}
      <label class="check"><input type="radio" name="todo" {value} bind:group={todo} />{t(label)}</label>
    {/each}
    {#if todo === 'reassign'}<ParentPage bind:value={target} candidates={data.parentCandidates.filter((c) => c.id !== data.page.id)} none={false} label={t('wiki.parent')} />{/if}
  {/if}
</Modal>
