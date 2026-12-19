<script lang="ts">
  import Modal from '@tamacat/svelte-ui/Modal.svelte';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import { ask } from '../app/ask.svelte.ts';
  import { flash } from '../app/flash.svelte.ts';
  import ServerTable from '../app/ServerTable.svelte';
  import type { Category } from '../app/settings-data.ts';

  /** The issue categories' tab. */
  let { project }: { project: string } = $props();

  let items = $state.raw<Category[] | null>(null);
  /** a category with issues: what becomes of them is asked */
  let deleting = $state.raw<Category | null>(null);
  let todo = $state('nullify');
  let reassign = $state('');
  const others = $derived((items ?? []).filter((x) => x.id !== deleting?.id));

  async function load() {
    try {
      items = (await api.get<{ categories: Category[] }>(`/api/issue_categories?project=${encodeURIComponent(project)}`)).categories;
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load();

  function remove(c: Category) {
    if (c.issueCount > 0) {
      todo = 'nullify';
      reassign = String(items?.find((x) => x.id !== c.id)?.id ?? '');
      deleting = c;
      return;
    }
    ask({
      title: `${t('category.delete')}: ${c.name}`,
      text: t('category.confirmDelete'),
      run: async () => {
        await api.del(`/api/issue_categories/${c.id}`);
        await load();
      },
    });
  }

  async function destroy() {
    const p = new URLSearchParams({ todo, ...(todo === 'reassign' ? { reassign_to_id: reassign } : {}) });
    try {
      await api.del(`/api/issue_categories/${deleting!.id}?${p}`);
      await load();
    } catch (e) {
      flash('bad', errorText(e));
    }
    deleting = null;
  }
</script>

{#snippet actionsCell(c: Category)}
  <span class="row end">
    <a class="button ghost" href={url(`/issue_categories/${c.id}/edit`)}>{t('common.edit')}</a>
    <button type="button" class="ghost" onclick={() => remove(c)}>{t('common.delete')}</button>
  </span>
{/snippet}

<div class="row end"><a class="button primary" href={url(`${projectPath(project)}/issue_categories/new`)}>{t('category.new')}</a></div>
<ServerTable rows={items ?? []} empty={t(items ? 'roadmap.noData' : 'common.loading')} columns={[
  { id: 'name', header: t('category.name'), text: (c) => c.name, rowHeader: true },
  { id: 'assignee', header: t('field.assignedTo'), text: (c) => c.assignedTo?.name ?? '' },
  { id: 'actions', header: '', cell: actionsCell },
]} />

{#if deleting}
  <Modal title="{t('category.delete')}: {deleting.name}" confirmLabel={t('common.delete')} danger onclose={() => (deleting = null)} onconfirm={destroy}>
    <div>{t('category.deleteQuestion', { count: deleting.issueCount })}</div>
    <label class="check"><input type="radio" name="todo" bind:group={todo} value="nullify" />{t('category.nullify')}</label>
    {#if others.length > 0}<label class="check"><input type="radio" name="todo" bind:group={todo} value="reassign" />{t('category.reassign')}</label>{/if}
    {#if todo === 'reassign'}<select bind:value={reassign} aria-label={t('category.reassign')}>{#each others as o (o.id)}<option value={String(o.id)}>{o.name}</option>{/each}</select>{/if}
  </Modal>
{/if}

<style>
  .end {
    justify-content: flex-end;
  }
</style>
