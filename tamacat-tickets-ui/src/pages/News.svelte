<script lang="ts">
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { projectPath } from '../lib/projects';
  import { ask } from '../app/ask.svelte.ts';
  import AttachmentList from '../app/AttachmentList.svelte';
  import { flash, flashNextPage } from '../app/flash.svelte.ts';
  import { byline, crumbs, newsPath, route, type Comment, type NewsData } from '../app/news-data.ts';
  import Reaction from '../app/Reaction.svelte';
  import Shell from '../app/Shell.svelte';
  import TextEditor from '../app/TextEditor.svelte';
  import WatchButton from '../app/WatchButton.svelte';
  import WikiText from '../app/WikiText.svelte';

  /** A news with its comments. */
  const id = route.id!;
  let data = $state.raw<NewsData | null>(null);
  let comment = $state('');
  let busy = $state(false);
  const n = $derived(data?.news);
  const manage = $derived(!!data?.rights.manage && !boot.readOnly);

  async function load() {
    try {
      data = await api.get<NewsData>(`/api/news/${id}`);
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load();

  async function watch(flag: boolean) {
    try {
      await api.post(`/api/news/${id}/watch`, { watch: flag });
      await load();
    } catch (e) {
      flash('bad', errorText(e));
    }
  }

  const remove = () => ask({
    title: `${t('common.delete')}: ${n!.title}`,
    text: t('news.confirmDelete'),
    run: async () => {
      const r = await api.del<{ project: string }>(`/api/news/${id}`);
      flashNextPage(t('common.deleted'));
      window.location.href = url(`${projectPath(r.project)}/news`);
    },
  });

  const removeComment = (c: Comment) => ask({
    title: t('common.delete'),
    text: t('news.confirmDeleteComment'),
    run: async () => {
      await api.del(`/api/news/${id}/comments/${c.id}`);
      await load();
    },
  });

  async function addComment(ev: SubmitEvent) {
    ev.preventDefault();
    if (busy || !comment.trim()) return;
    busy = true;
    try {
      await api.post(`/api/news/${id}/comments`, { comment: { comments: comment } });
      comment = '';
      flash('ok', t('news.commentAdded'));
      await load();
    } catch (e) {
      flash('bad', errorText(e));
    }
    busy = false;
  }
</script>

<Shell active="/projects" title={n?.title ?? t('news.title')} path={crumbs(n?.project, ...(n ? [{ text: n.title, href: newsPath(n.id) }] : []))}>
  {#snippet description()}{n ? byline(n) : ''}{/snippet}
  {#snippet actions()}
    {#if data && n}
      {#if data.rights.watch && !boot.readOnly}<WatchButton watching={data.watching} onchange={watch} />{/if}
      {#if manage}<a class="button" href={url(`${newsPath(n.id)}/edit`)}>{t('common.edit')}</a><button type="button" onclick={remove}>{t('common.delete')}</button>{/if}
    {/if}
  {/snippet}
  {#if !data || !n}
    <Spinner />
  {:else}
    <div class="card ttkt-pad">
      {#if n.summary}<strong>{n.summary}</strong>{/if}
      <WikiText html={data.html} />
      {#if data.reaction}<div><Reaction objectType="News" objectId={n.id} reaction={data.reaction} /></div>{/if}
    </div>
    {#if data.attachments.length > 0}
      <Section title={t('wiki.files')}><AttachmentList files={data.attachments} thumbnails={data.thumbnails} ondeleted={manage ? load : undefined} /></Section>
    {/if}
    <Section title={t('news.commentsTitle')} count={data.comments.length}>
      {#each data.comments as c (c.id)}
        <div class="comment">
          <div class="row"><strong>{c.author ?? ''}</strong><span class="muted small">{formatTime(c.createdOn)}</span>{#if manage}<button type="button" class="ghost icon" aria-label={t('common.delete')} title={t('common.delete')} onclick={() => removeComment(c)}><Icon name="close" /></button>{/if}</div>
          <WikiText html={c.html} />
          {#if c.reaction}<Reaction objectType="Comment" objectId={c.id} reaction={c.reaction} />{/if}
        </div>
      {/each}
      {#if data.rights.comment && !boot.readOnly}
        <form class="stack" onsubmit={addComment}>
          <TextEditor value={comment} label={t('news.addComment')} project={n.project.identifier} onchange={(v) => (comment = v)} />
          <div><button type="submit" class="primary" disabled={busy || !comment.trim()}>{t('news.addComment')}</button></div>
        </form>
      {/if}
    </Section>
  {/if}
</Shell>

<style>
  .comment {
    padding-bottom: 8px;
    border-bottom: 1px solid var(--border);
  }
</style>
