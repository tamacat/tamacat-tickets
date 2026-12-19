<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Badge from '@tamacat/svelte-ui/Badge.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import AttachmentList from '../app/AttachmentList.svelte';
  import { uploadAll } from '../app/attachments.ts';
  import { param } from '../app/crumbs.ts';
  import DeleteWikiPage from '../app/DeleteWikiPage.svelte';
  import FileInput from '../app/FileInput.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import Shell from '../app/Shell.svelte';
  import { apiPath, crumbs, pageCrumb, route, wikiPath, type PageData } from '../app/wiki-data.ts';
  import WikiText from '../app/WikiText.svelte';
  import WikiEdit from './WikiEdit.svelte';

  /** A page of the wiki; one that does not exist yet shows the form to write it. */
  const version = param('version');
  let data = $state.raw<PageData | null>(null);
  let deleting = $state(false);
  let files = $state.raw<File[]>([]);
  let busy = $state(false);
  const p = $derived(data?.page);
  const c = $derived(data?.content);

  async function load() {
    try {
      const d = await api.get<PageData>(apiPath('page', route.title, { version }));
      if (d.redirected || (route.title !== '' && d.page.title !== route.title)) window.history.replaceState(null, '', url(wikiPath(d.page.title, undefined, { version })));
      data = d;
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load();

  async function protect() {
    try {
      await api.post(apiPath('protect', p!.title), { protected: !p!.protected });
      await load();
    } catch (e) {
      flash('bad', errorText(e));
    }
  }

  async function addFiles() {
    busy = true;
    try {
      const r = await api.post<{ failedUploads: number }>(apiPath('attachments', p!.title), { uploads: await uploadAll(files) });
      if (r.failedUploads > 0) flash('warn', t('wiki.filesFailed', { count: r.failedUploads }));
      files = [];
      await load();
    } catch (e) {
      flash('bad', errorText(e));
    }
    busy = false;
  }
</script>

{#if data?.newPage}
  <WikiEdit initial={data} />
{:else}
  <Shell active="/projects" title={p?.prettyTitle ?? t('wiki.title')} path={crumbs(data?.project, ...(data?.ancestors ?? []).map(pageCrumb), ...(p ? [pageCrumb(p)] : []))}>
    {#snippet description()}
      {#if p}<span class="row"><a href={url(wikiPath(undefined, 'index'))}>{t('wiki.indexByTitle')}</a><a href={url(wikiPath(undefined, 'date_index'))}>{t('wiki.indexByDate')}</a>{#if p.protected}<Badge>{t('wiki.protected')}</Badge>{/if}</span>{/if}
    {/snippet}
    {#snippet actions()}
      {#if data && p && c}
        {@const r = data.rights}
        {#if c.current}
          {#if r.protect}<button type="button" onclick={protect}>{t(p.protected ? 'wiki.unlock' : 'wiki.lock')}</button>{/if}
          {#if r.rename}<a class="button" href={url(wikiPath(p.title, 'rename'))}>{t('wiki.rename')}</a>{/if}
          {#if r.delete}<button type="button" onclick={() => (deleting = true)}>{t('wiki.delete')}</button>{/if}
        {/if}
        {#if r.viewEdits}<a class="button" href={url(wikiPath(p.title, 'history'))}>{t('wiki.history')}</a>{/if}
        {#if r.edit}<a class="button primary" href={url(c.current ? wikiPath(p.title, 'edit') : wikiPath(p.title, 'edit', { version: c.version }))}>{t(c.current ? 'wiki.edit' : 'wiki.revert')}</a>{/if}
      {/if}
    {/snippet}
    {#if !data || !p || !c}
      <Spinner />
    {:else}
      {#if !c.current}
        <Alert>
          <div>{t('wiki.versionOf', { version: c.version, author: c.author ?? '-', time: formatTime(c.updatedOn) })}{c.comments ? ` - ${c.comments}` : ''}</div>
          <div class="row">
            {#if c.previous !== null}
              <a href={url(wikiPath(p.title, undefined, { version: c.previous }))}>{t('wiki.previous')}</a>
              <a href={url(wikiPath(p.title, 'diff', { version: c.version }))}>{t('wiki.diff')}</a>
            {/if}
            {#if c.next !== null}<a href={url(wikiPath(p.title, undefined, { version: c.next }))}>{t('wiki.next')}</a>{/if}
            <a href={url(wikiPath(p.title))}>{t('wiki.current')}</a>
          </div>
        </Alert>
      {/if}
      <div class="card ttkt-pad"><WikiText html={data.html ?? ''} /></div>
      <Section title={t('wiki.files')}>
        {#if (data.attachments ?? []).length === 0}<span class="muted">{t('wiki.noFiles')}</span>{/if}
        <AttachmentList files={data.attachments ?? []} thumbnails={data.thumbnails} ondeleted={data.rights.deleteAttachments ? load : undefined} />
        {#if c.current && data.rights.edit}
          <FileInput {files} label={t('wiki.addFiles')} onchange={(f) => (files = f)} />
          {#if files.length > 0}<div><button type="button" class="primary" disabled={busy} onclick={addFiles}>{t('wiki.addFiles')}</button></div>{/if}
        {/if}
      </Section>
    {/if}
  </Shell>
  {#if deleting && data}<DeleteWikiPage {data} onclose={() => (deleting = false)} />{/if}
{/if}
