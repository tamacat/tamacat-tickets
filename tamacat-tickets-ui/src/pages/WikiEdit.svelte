<script lang="ts">
  import { untrack } from 'svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, ApiError, errorText, fieldError } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { uploadAll } from '../app/attachments.ts';
  import { param } from '../app/crumbs.ts';
  import FileInput from '../app/FileInput.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import FormEnd from '../app/FormEnd.svelte';
  import ParentPage from '../app/ParentPage.svelte';
  import Shell from '../app/Shell.svelte';
  import TextEditor from '../app/TextEditor.svelte';
  import { apiPath, crumbs, identifier, pageCrumb, route, wikiBase, wikiPath, type PageData } from '../app/wiki-data.ts';

  /** Writing a page; an older version as the text is how one is restored. */
  let { initial }: { /** a page that does not exist yet */ initial?: PageData } = $props();

  let data = $state.raw<PageData | null>(null);
  let text = $state('');
  let comments = $state('');
  let parent = $state('');
  let removed = $state<number[]>([]);
  let files = $state.raw<File[]>([]);
  let error = $state.raw<unknown>(null);
  let saving = $state(false);
  const p = $derived(data?.page);
  const canMove = $derived(!!data && (data.newPage || data.rights.rename));

  function show(d: PageData) {
    text = d.text;
    const above = param('parent')?.toLowerCase();
    parent = String((d.newPage ? d.parentCandidates.find((x) => x.title.toLowerCase() === above)?.id : d.page.parentId) ?? '');
    data = d;
  }

  const first = untrack(() => initial);
  if (first) show(first);
  else {
    api.get<PageData>(apiPath('page', route.title, { version: param('version') })).then((d) => {
      if (d.newPage || d.rights.edit) show(d);
      else flash('bad', t('error.forbidden'));
    }, (e) => flash('bad', errorText(e)));
  }

  async function save(ev: SubmitEvent) {
    ev.preventDefault();
    if (saving || !data) return;
    saving = true;
    error = null;
    const page: Record<string, unknown> = { text, comments };
    // changed by someone else in the meantime: the server refuses it
    if (!data.newPage && data.content && data.page.version !== null) page.version = String(data.page.version);
    if (canMove) page.parent_id = parent;
    if (removed.length > 0) page.deleted_attachment_ids = removed.map(String);
    try {
      if (files.length > 0) page.uploads = await uploadAll(files);
      const r = await api.put<{ title: string }>(apiPath('page', data.page.title), { page });
      window.location.href = url(wikiPath(r.title));
    } catch (e) {
      error = e instanceof ApiError && e.status === 409 ? new ApiError(409, 'error.wiki.stale') : e;
      saving = false;
    }
  }
</script>

<Shell active="/projects" title={p?.prettyTitle ?? t('wiki.title')} path={crumbs(data?.project, ...(p ? [pageCrumb(p)] : []))}>
  {#if !data || !p}
    <Spinner />
  {:else}
    <form class="card ttkt-pad" novalidate onsubmit={save}>
      <Field label={t('wiki.text')} group error={fieldError(error, 'text')}><TextEditor value={text} rows={20} label={t('wiki.text')} project={identifier} onchange={(v) => (text = v)} /></Field>
      {#if canMove && data.parentCandidates.length > 0}
        <Field label={t('wiki.parent')} error={fieldError(error, 'parent_title')}><ParentPage bind:value={parent} candidates={data.parentCandidates} /></Field>
      {/if}
      <Field label={t('wiki.comments')} error={fieldError(error, 'comments')}><input bind:value={comments} /></Field>
      {#if (data.attachments ?? []).length > 0 && data.rights.deleteAttachments}
        <Field label={t('wiki.deleteFiles')} group>
          {#each data.attachments ?? [] as a (a.id)}<label class="check"><input type="checkbox" value={a.id} bind:group={removed} />{a.filename}</label>{/each}
        </Field>
      {/if}
      <Field label={t('wiki.files')} group><FileInput {files} label={t('wiki.files')} onchange={(f) => (files = f)} /></Field>
      <FormEnd {error} invalid="wiki.invalid" {saving} label={t('common.save')} cancel={data.newPage ? wikiBase : wikiPath(p.title)} />
    </form>
  {/if}
</Shell>
