<script lang="ts">
  import Icon from '@tamacat/svelte-ui/Icon.svelte';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import { ask } from '../app/ask.svelte.ts';
  import { flash } from '../app/flash.svelte.ts';
  import ServerTable from '../app/ServerTable.svelte';

  /** The forums' tab (T-602). */
  let { project }: { project: string } = $props();

  interface BoardRow {
    id: number;
    name: string;
    description: string;
    parentId: number | null;
    position: number | null;
    level: number;
  }

  let items = $state.raw<BoardRow[] | null>(null);

  async function load() {
    try {
      items = (await api.get<{ boards: BoardRow[] }>(`/api/boards?project=${encodeURIComponent(project)}`)).boards;
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load();

  /** acts_as_positioned among the siblings: up and down swap with the neighbour */
  function neighbour(b: BoardRow, delta: number): BoardRow | undefined {
    const list = (items ?? []).filter((x) => x.parentId === b.parentId);
    return list[list.findIndex((x) => x.id === b.id) + delta];
  }

  async function move(b: BoardRow, delta: number) {
    try {
      await api.put(`/api/boards/${b.id}`, { board: { position: neighbour(b, delta)!.position } });
      await load();
    } catch (e) {
      flash('bad', errorText(e));
    }
  }

  const remove = (b: BoardRow) => ask({
    title: `${t('common.delete')}: ${b.name}`,
    text: t('board.confirmDelete'),
    run: async () => {
      await api.del(`/api/boards/${b.id}`);
      await load();
    },
  });
</script>

{#snippet nameCell(b: BoardRow)}<span style:padding-left="{b.level * 16}px">{b.name}</span>{/snippet}
{#snippet actionsCell(b: BoardRow)}
  <span class="row end">
    <button type="button" class="ghost icon" aria-label="{t('board.moveUp')}: {b.name}" title={t('board.moveUp')} disabled={!neighbour(b, -1)} onclick={() => void move(b, -1)}><Icon name="up" /></button>
    <button type="button" class="ghost icon" aria-label="{t('board.moveDown')}: {b.name}" title={t('board.moveDown')} disabled={!neighbour(b, 1)} onclick={() => void move(b, 1)}><Icon name="down" /></button>
    <a class="button ghost" href={url(`${projectPath(project)}/boards/${b.id}/edit`)}>{t('common.edit')}</a>
    <button type="button" class="ghost" onclick={() => remove(b)}>{t('common.delete')}</button>
  </span>
{/snippet}

<div class="row end"><a class="button primary" href={url(`${projectPath(project)}/boards/new`)}>{t('board.new')}</a></div>
<ServerTable rows={items ?? []} empty={t(items ? 'roadmap.noData' : 'common.loading')} columns={[
  { id: 'name', header: t('board.board'), cell: nameCell, rowHeader: true },
  { id: 'description', header: t('board.description'), text: (b) => b.description },
  { id: 'actions', header: '', cell: actionsCell },
]} />

<style>
  .end {
    justify-content: flex-end;
  }
</style>
