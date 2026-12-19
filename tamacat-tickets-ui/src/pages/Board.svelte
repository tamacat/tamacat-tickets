<script lang="ts">
  import { untrack } from 'svelte';
  import Badge from '@tamacat/svelte-ui/Badge.svelte';
  import Pagination from '@tamacat/svelte-ui/Pagination.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { projectPath } from '../lib/projects';
  import { boardPath, crumbs, route, topicPath, type BoardData, type Topic } from '../app/board-data.ts';
  import { flash } from '../app/flash.svelte.ts';
  import LastMessage from '../app/LastMessage.svelte';
  import ServerTable from '../app/ServerTable.svelte';
  import Shell from '../app/Shell.svelte';
  import WatchButton from '../app/WatchButton.svelte';

  /** The topics of a forum. */
  let { id: given }: { id?: number } = $props();
  const id = untrack(() => given) ?? route.board;

  let data = $state.raw<BoardData | null>(null);
  let query = { page: 1, sort: 'updated_on', desc: true };

  async function load(change: Partial<typeof query> = {}) {
    query = { ...query, ...change };
    try {
      data = await api.get<BoardData>(`/api/boards/${id}?page=${query.page}&sort=${query.sort}&desc=${query.desc}`);
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load();

  async function watch(flag: boolean) {
    try {
      await api.post(`/api/boards/${id}/watch`, { watch: flag });
      await load();
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
</script>

{#snippet subject(m: Topic)}
  <span class="row">{#if m.sticky}<Badge tone="accent">{t('board.sticky')}</Badge>{/if}{#if m.locked}<Badge>{t('board.locked')}</Badge>{/if}<a href={url(topicPath(id, m.id))}>{m.subject}</a></span>
{/snippet}
{#snippet last(m: Topic)}{#if m.lastReply}<LastMessage m={m.lastReply} />{/if}{/snippet}

<Shell active="/projects" title={data?.board.name ?? t('board.board')} path={crumbs(data?.project, ...(data ? [{ text: data.board.name, href: boardPath(data.project.identifier, id) }] : []))}>
  {#snippet description()}{data?.board.description ?? ''}{/snippet}
  {#snippet actions()}
    {#if data}
      {#if data.rights.watch && !boot.readOnly}<WatchButton watching={data.watching} onchange={watch} />{/if}
      {#if data.rights.manage}<a class="button" href={url(`${projectPath(data.project.identifier)}/settings/boards`)}>{t('settings.title')}</a>{/if}
      {#if data.rights.add && !boot.readOnly}<a class="button primary" href={url(`/boards/${id}/topics/new`)}>{t('board.newMessage')}</a>{/if}
    {/if}
  {/snippet}
  {#if !data}
    <Spinner />
  {:else}
    <div class="card">
      <div class="row spread bar">
        <h2>{t('board.topics')} <span class="muted">{data.total}</span></h2>
        {#if data.total > data.perPage}<Pagination page={data.page - 1} pageSize={data.perPage} total={data.total} onchange={(p) => void load({ page: p + 1 })} />{/if}
      </div>
      <ServerTable rows={data.topics} empty={t('common.noData')} sort={{ column: data.sort, desc: data.desc }} onsort={(sort, desc) => void load({ page: 1, sort, desc })} columns={[
        { id: 'subject', header: t('board.subject'), cell: subject, rowHeader: true },
        { id: 'author', header: t('field.author'), text: (m) => m.author ?? '', nowrap: true },
        { id: 'created_on', header: t('field.createdOn'), sort: 'created_on', text: (m) => formatTime(m.createdOn), nowrap: true },
        { id: 'replies', header: t('board.replies'), sort: 'replies', text: (m) => String(m.repliesCount), end: true },
        { id: 'updated_on', header: t('board.lastMessage'), sort: 'updated_on', cell: last },
      ]} />
    </div>
  {/if}
</Shell>

<style>
  .card {
    overflow: hidden;
  }
  .bar {
    padding: 8px 16px;
  }
</style>
