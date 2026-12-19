<script lang="ts">
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import { boardPath, crumbs, route, type Board as BoardRow, type LastMessage as Last } from '../app/board-data.ts';
  import type { ProjectRef } from '../app/crumbs.ts';
  import { flash } from '../app/flash.svelte.ts';
  import LastMessage from '../app/LastMessage.svelte';
  import ServerTable from '../app/ServerTable.svelte';
  import Shell from '../app/Shell.svelte';
  import Board from './Board.svelte';

  /** The forums of a project; the forum itself when there is only one (BoardsController#index). */
  type Row = BoardRow & { lastMessage: Last | null };

  let data = $state.raw<{ project: ProjectRef; boards: Row[]; manage: boolean } | null>(null);
  api.get<NonNullable<typeof data>>(`/api/boards?project=${encodeURIComponent(route.project)}`).then((d) => (data = d), (e) => flash('bad', errorText(e)));
</script>

{#snippet name(b: Row)}
  <div style:padding-left="{(b.level ?? 0) * 16}px"><a href={url(boardPath(route.project, b.id))}>{b.name}</a><div class="muted small">{b.description}</div></div>
{/snippet}
{#snippet last(b: Row)}{#if b.lastMessage}<LastMessage m={b.lastMessage} />{/if}{/snippet}

{#if data?.boards.length === 1}
  <Board id={data.boards[0].id} />
{:else}
  <Shell active="/projects" title={t('board.plural')} path={crumbs(data?.project)}>
    {#snippet actions()}{#if data?.manage}<a class="button" href={url(`${projectPath(route.project)}/settings/boards`)}>{t('settings.title')}</a>{/if}{/snippet}
    {#if !data}
      <Spinner />
    {:else}
      <div class="card">
        <ServerTable rows={data.boards} empty={t('common.noData')} columns={[
          { id: 'name', header: t('board.board'), cell: name, rowHeader: true },
          { id: 'topics', header: t('board.topics'), text: (b) => String(b.topicsCount), end: true },
          { id: 'messages', header: t('board.messages'), text: (b) => String(b.messagesCount), end: true },
          { id: 'last', header: t('board.lastMessage'), cell: last },
        ]} />
      </div>
    {/if}
  </Shell>
{/if}

<style>
  .card {
    overflow: hidden;
  }
</style>
