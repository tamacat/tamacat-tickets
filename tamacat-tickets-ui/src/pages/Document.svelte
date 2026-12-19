<script lang="ts">
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { projectPath } from '../lib/projects';
  import { ask } from '../app/ask.svelte.ts';
  import AttachmentList from '../app/AttachmentList.svelte';
  import { uploadAll, type Attachment, type ThumbnailSettings } from '../app/attachments.ts';
  import type { ProjectRef } from '../app/crumbs.ts';
  import { crumbs, route, type Doc, type DocField, type Rights } from '../app/document-data.ts';
  import FileInput from '../app/FileInput.svelte';
  import { flash, flashNextPage } from '../app/flash.svelte.ts';
  import Shell from '../app/Shell.svelte';
  import WikiText from '../app/WikiText.svelte';

  /** A document and its files. */
  interface ShowData {
    document: Doc;
    project: ProjectRef;
    fields: DocField[];
    attachments: Attachment[];
    thumbnails: ThumbnailSettings;
    rights: Rights;
    addFiles: boolean;
  }

  const id = route.id;
  const writable = !boot.readOnly;
  let data = $state.raw<ShowData | null>(null);
  let files = $state.raw<File[]>([]);
  let busy = $state(false);
  const d = $derived(data?.document);

  async function load() {
    try {
      data = await api.get<ShowData>(`/api/documents/${id}`);
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load();

  const remove = () => ask({
    title: `${t('common.delete')}: ${d!.title}`,
    text: t('news.confirmDelete'),
    run: async () => {
      const r = await api.del<{ project: string }>(`/api/documents/${id}`);
      flashNextPage(t('common.deleted'));
      window.location.href = url(`${projectPath(r.project)}/documents`);
    },
  });

  async function addFiles() {
    busy = true;
    try {
      const r = await api.post<{ failedUploads: number }>(`/api/documents/${id}/attachments`, { uploads: await uploadAll(files) });
      files = [];
      if (r.failedUploads > 0) flash('bad', t('document.uploadFailed', { count: r.failedUploads }));
      await load();
    } catch (e) {
      flash('bad', errorText(e));
    }
    busy = false;
  }

  function fieldText(f: DocField): string {
    if (f.format === 'bool') return f.value === '1' ? t('common.yes') : f.value === '0' ? t('common.no') : '';
    return f.value ?? '';
  }
</script>

<Shell active="/projects" title={d?.title ?? t('document.document')} path={crumbs(data?.project, ...(d ? [{ text: d.title, href: '#' }] : []))}>
  {#snippet description()}{d ? `${d.category} · ${formatTime(d.createdOn)}` : ''}{/snippet}
  {#snippet actions()}
    {#if data && writable}
      {#if data.rights.edit}<a class="button" href={url(`/documents/${id}/edit`)}>{t('common.edit')}</a>{/if}
      {#if data.rights.delete}<button type="button" onclick={remove}>{t('common.delete')}</button>{/if}
    {/if}
  {/snippet}
  {#if !data || !d}
    <Spinner />
  {:else}
    <div class="card ttkt-pad">
      {#if data.fields.length > 0}<dl class="facts">{#each data.fields as f (f.id)}<div><dt>{f.name}</dt><dd>{fieldText(f) || '-'}</dd></div>{/each}</dl>{/if}
      <WikiText html={d.html ?? ''} />
    </div>
    <Section title={t('wiki.files')}>
      {#if data.attachments.length === 0}<span class="muted">{t('common.noData')}</span>{/if}
      <AttachmentList files={data.attachments} thumbnails={data.thumbnails} ondeleted={data.rights.delete && writable ? load : undefined} />
      {#if data.addFiles && writable}
        <FileInput {files} label={t('document.newFile')} onchange={(f) => (files = f)} />
        {#if files.length > 0}<div><button type="button" class="primary" disabled={busy} onclick={addFiles}>{t('common.add')}</button></div>{/if}
      {/if}
    </Section>
  {/if}
</Shell>
