<script lang="ts">
  import { tick } from 'svelte';
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Badge from '@tamacat/svelte-ui/Badge.svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Pagination from '@tamacat/svelte-ui/Pagination.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText, fieldError } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { ask } from '../app/ask.svelte.ts';
  import { uploadAll } from '../app/attachments.ts';
  import { boardPath, crumbs, route, topicPath, type Message, type TopicData } from '../app/board-data.ts';
  import { param } from '../app/crumbs.ts';
  import FileInput from '../app/FileInput.svelte';
  import { flash, flashNextPage } from '../app/flash.svelte.ts';
  import { problem } from '../app/form.ts';
  import MessageContent from '../app/MessageContent.svelte';
  import Shell from '../app/Shell.svelte';
  import TextEditor from '../app/TextEditor.svelte';
  import WatchButton from '../app/WatchButton.svelte';
  import Watchers from '../app/Watchers.svelte';

  /** A topic with its replies. */
  const { board, topic: id } = route;
  const writable = !boot.readOnly;
  let data = $state.raw<TopicData | null>(null);
  let page = param('page');
  let subject = $state('');
  let content = $state('');
  let files = $state.raw<File[]>([]);
  let error = $state.raw<unknown>(null);
  let busy = $state(false);
  let form = $state<HTMLElement>();
  const tp = $derived(data?.topic);

  async function load() {
    const reply = param('r');
    try {
      const d = await api.get<TopicData>(`/api/boards/${board}/topics/${id}${page ? `?page=${page}` : reply ? `?r=${reply}` : ''}`);
      subject ||= `RE: ${d.topic.subject}`;
      // the address of a reply: that of its topic
      if (d.topic.id !== id) window.history.replaceState(null, '', url(topicPath(board, d.topic.id, id)));
      data = d;
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load().then(tick).then(() => document.getElementById(window.location.hash.substring(1))?.scrollIntoView());

  async function change(what: Promise<unknown>) {
    try {
      await what;
      await load();
    } catch (e) {
      flash('bad', errorText(e));
    }
  }

  const remove = (m: Message) => ask({
    title: `${t('common.delete')}: ${m.subject}`,
    text: t('news.confirmDelete'),
    run: async () => {
      const r = await api.del<{ topic: number | null }>(`/api/boards/${board}/topics/${m.id}`);
      flashNextPage(t('common.deleted'));
      window.location.href = url(r.topic ? topicPath(board, r.topic) : boardPath(data!.project.identifier, board));
    },
  });

  async function quote(m: Message) {
    try {
      ({ subject, content } = await api.get<{ subject: string; content: string }>(`/api/boards/${board}/topics/${m.id}/quote`));
      form?.scrollIntoView();
    } catch (e) {
      flash('bad', errorText(e));
    }
  }

  async function reply(ev: SubmitEvent) {
    ev.preventDefault();
    if (busy) return;
    busy = true;
    error = null;
    try {
      const r = await api.post<{ id: number; topic: number }>(`/api/boards/${board}/topics/${tp!.id}/replies`, { reply: { subject, content, uploads: await uploadAll(files) } });
      flashNextPage(t('common.created'));
      window.location.href = url(topicPath(board, r.topic, r.id));
    } catch (e) {
      error = e;
      busy = false;
    }
  }
</script>

<Shell active="/projects" title={tp?.subject ?? t('board.board')} path={crumbs(data?.project, ...(data ? [{ text: data.board.name, href: boardPath(data.project.identifier, board) }, { text: data.topic.subject, href: '#' }] : []))}>
  {#snippet heading()}<span class="row">{tp?.subject ?? ''}{#if tp?.locked}<Badge>{t('board.locked')}</Badge>{/if}</span>{/snippet}
  {#snippet description()}{tp ? t('news.addedBy', { author: tp.author ?? '', time: formatTime(tp.createdOn) }) : ''}{/snippet}
  {#snippet actions()}
    {#if data && tp && writable}
      {#if data.rights.watch}<WatchButton watching={data.watching} onchange={(watch) => void change(api.post(`/api/boards/${board}/topics/${tp!.id}/watch`, { watch }))} />{/if}
      {#if data.rights.reply}<button type="button" onclick={() => void quote(tp!)}>{t('board.quote')}</button>{/if}
      {#if tp.editable}<a class="button" href={url(`/boards/${board}/topics/${tp.id}/edit`)}>{t('common.edit')}</a>{/if}
      {#if tp.destroyable}<button type="button" onclick={() => remove(tp!)}>{t('common.delete')}</button>{/if}
    {/if}
  {/snippet}
  {#if !data || !tp}
    <Spinner />
  {:else}
    <div class:ttkt-side={data.watchers}>
      <div class="stack">
        <div class="card ttkt-pad"><MessageContent m={tp} {data} onchanged={load} /></div>
        {#if data.replyCount > 0}
          <Section title={t('board.replies')} count={data.replyCount}>
            {#each data.replies as m (m.id)}
              <article id="message-{m.id}">
                <div class="row">
                  <a href={url(topicPath(board, tp.id, m.id))}>{m.subject}</a>
                  <span class="muted small">{t('news.addedBy', { author: m.author ?? '', time: formatTime(m.createdOn) })}</span>
                  {#if writable}
                    {#if data.rights.reply}<button type="button" class="ghost" onclick={() => void quote(m)}>{t('board.quote')}</button>{/if}
                    {#if m.editable}<a class="button ghost" href={url(`/boards/${board}/topics/${m.id}/edit`)}>{t('common.edit')}</a>{/if}
                    {#if m.destroyable}<button type="button" class="ghost" onclick={() => remove(m)}>{t('common.delete')}</button>{/if}
                  {/if}
                </div>
                <MessageContent {m} {data} onchanged={load} />
              </article>
            {/each}
            {#if data.replyCount > data.perPage}<Pagination page={data.page - 1} pageSize={data.perPage} total={data.replyCount} onchange={(p) => { page = String(p + 1); void load(); }} />{/if}
          </Section>
        {/if}
        {#if data.rights.reply && writable}
          <div bind:this={form}>
            <Section title={t('board.reply')}>
              <form class="stack" novalidate onsubmit={reply}>
                <Field label={t('board.subject')} error={fieldError(error, 'subject')}><input bind:value={subject} /></Field>
                <Field label={t('board.content')} group error={fieldError(error, 'content') ?? fieldError(error, 'base')}><TextEditor value={content} rows={10} label={t('board.content')} project={data.project.identifier} onchange={(v) => (content = v)} /></Field>
                <Field label={t('wiki.files')} group><FileInput {files} label={t('wiki.files')} onchange={(f) => (files = f)} /></Field>
                {#if error}<Alert tone="bad">{problem(error, 'board.invalid')}</Alert>{/if}
                <div><button type="submit" class="primary" disabled={busy}>{t('board.submit')}</button></div>
              </form>
            </Section>
          </div>
        {/if}
      </div>
      {#if data.watchers}
        <Watchers watchers={data.watchers} candidates={data.watcherCandidates ?? []}
          onadd={data.rights.addWatchers && writable ? (ids) => change(api.post(`/api/boards/${board}/topics/${tp!.id}/watchers`, { user_ids: ids })) : undefined}
          onremove={data.rights.deleteWatchers && writable ? (user) => change(api.del(`/api/boards/${board}/topics/${tp!.id}/watchers/${user}`)) : undefined} />
      {/if}
    </div>
  {/if}
</Shell>

<style>
  article {
    padding-bottom: 8px;
    border-bottom: 1px solid var(--border);
  }
</style>
