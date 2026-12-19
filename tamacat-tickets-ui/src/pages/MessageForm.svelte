<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText, fieldError } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { uploadAll } from '../app/attachments.ts';
  import { boardOption, boardPath, crumbs, route, topicPath, type BoardData, type Message, type TopicData } from '../app/board-data.ts';
  import FileInput from '../app/FileInput.svelte';
  import { flash, flashNextPage } from '../app/flash.svelte.ts';
  import { focus } from '../app/form.ts';
  import FormEnd from '../app/FormEnd.svelte';
  import Shell from '../app/Shell.svelte';
  import TextEditor from '../app/TextEditor.svelte';

  /** A new topic, or a changed topic or reply. */
  const { board, topic: id } = route;
  let data = $state.raw<BoardData | TopicData | null>(null);
  let message = $state.raw<Message | null>(null);
  let subject = $state('');
  let content = $state('');
  let sticky = $state(false);
  let locked = $state(false);
  let target = $state(String(board));
  let files = $state.raw<File[]>([]);
  let error = $state.raw<unknown>(null);
  let saving = $state(false);

  const topic = $derived(data && 'topic' in data ? data : null);
  const title = $derived(topic ? topic.topic.subject : `${data?.board.name ?? ''} » ${t('board.newMessage')}`);
  /** sticky, locked and the forum are those of a topic */
  const options = $derived(data && (!message || message.parentId === null) && ('topics' in data ? data.rights.edit : data.rights.editMessages));
  const cancel = $derived(id ? topicPath(board, message?.parentId ?? id) : data ? boardPath(data.project.identifier, board) : '/');

  async function load() {
    try {
      if (!id) {
        data = await api.get<BoardData>(`/api/boards/${board}`);
        return;
      }
      const find = (d: TopicData) => (d.topic.id === id ? d.topic : d.replies.find((x) => x.id === id));
      let d = await api.get<TopicData>(`/api/boards/${board}/topics/${id}`);
      // a reply on another page: its own page
      if (!find(d)) d = await api.get<TopicData>(`/api/boards/${board}/topics/${id}?r=${id}`);
      message = find(d) ?? d.topic;
      ({ subject, content, sticky, locked } = message);
      data = d;
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load();

  async function save(ev: SubmitEvent) {
    ev.preventDefault();
    if (saving) return;
    saving = true;
    error = null;
    try {
      const body: Record<string, unknown> = { subject, content, uploads: await uploadAll(files) };
      if (options) Object.assign(body, { sticky, locked }, id ? { board_id: target } : {});
      const r = await (id
        ? api.put<{ id: number; topic: number }>(`/api/boards/${board}/topics/${id}`, { message: body })
        : api.post<{ id: number; topic: number }>(`/api/boards/${board}/topics`, { message: body }));
      flashNextPage(t(id ? 'common.updated' : 'common.created'));
      window.location.href = url(topicPath(id && options ? Number(target) : board, r.topic, r.id !== r.topic ? r.id : undefined));
    } catch (e) {
      error = e;
      saving = false;
    }
  }
</script>

<Shell active="/projects" {title} path={crumbs(data?.project, ...(data ? [{ text: data.board.name, href: boardPath(data.project.identifier, board) }, { text: title, href: '#' }] : []))}>
  {#if !data}
    <Spinner />
  {:else}
    <form class="card ttkt-pad" novalidate onsubmit={save}>
      <Field label="{t('board.subject')} *" error={fieldError(error, 'subject')}><input bind:value={subject} {@attach focus} /></Field>
      {#if options}
        <div class="row">
          <label class="check"><input type="checkbox" bind:checked={sticky} />{t('board.sticky')}</label>
          <label class="check"><input type="checkbox" bind:checked={locked} />{t('board.locked')}</label>
        </div>
        {#if topic?.boards}
          <Field label={t('board.board')} error={fieldError(error, 'board_id')}><select bind:value={target}>{#each topic.boards as b (b.id)}<option value={String(b.id)}>{boardOption(b)}</option>{/each}</select></Field>
        {/if}
      {/if}
      <Field label="{t('board.content')} *" group error={fieldError(error, 'content')}><TextEditor value={content} rows={15} label={t('board.content')} project={data.project.identifier} onchange={(v) => (content = v)} /></Field>
      <Field label={t('wiki.files')} group><FileInput {files} label={t('wiki.files')} onchange={(f) => (files = f)} /></Field>
      <FormEnd {error} invalid="board.invalid" {saving} label={t(id ? 'common.save' : 'common.create')} {cancel} />
    </form>
  {/if}
</Shell>
