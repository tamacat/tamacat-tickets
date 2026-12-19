<script lang="ts">
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { projectPath } from '../lib/projects';
  import { ask } from '../app/ask.svelte.ts';
  import { attachmentPath, downloadPath, type Attachment } from '../app/attachments.ts';
  import { param, projectCrumbs, segments, type ProjectRef } from '../app/crumbs.ts';
  import { flash } from '../app/flash.svelte.ts';
  import ServerTable from '../app/ServerTable.svelte';
  import Shell from '../app/Shell.svelte';
  import { humanSize } from '../app/values.ts';

  /** Files (T-604) of the project and of its versions: Redmine's /projects/{id}/files. */
  interface FileRow extends Attachment {
    downloads: number;
    digestType: string;
    digest: string | null;
  }

  interface IndexData {
    project: ProjectRef;
    containers: { type: 'Project' | 'Version'; id: number; version: string | null; files: FileRow[] }[];
    sort: string;
    manage: boolean;
  }

  const project = segments[1];
  let data = $state.raw<IndexData | null>(null);
  const sort = $derived({ column: data?.sort.split(':')[0] ?? '', desc: !!data?.sort.endsWith(':desc') });
  const manage = $derived(!!data?.manage && !boot.readOnly);

  async function load(by: string) {
    try {
      data = await api.get<IndexData>(`/api/files?project=${encodeURIComponent(project)}&sort=${encodeURIComponent(by)}`);
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load(param('sort') ?? 'filename');

  /** sort_header_tag: the file name ascends first, the others descend first. */
  function onsort(column: string, desc: boolean) {
    const by = (column === sort.column ? desc : column !== 'filename') ? `${column}:desc` : column;
    window.history.replaceState(null, '', `?sort=${by}`);
    void load(by);
  }

  const remove = (f: FileRow) => ask({
    title: t('attachment.delete'),
    text: t('attachment.confirmDelete', { name: f.filename }),
    run: async () => {
      await api.del(`/api/attachments/${f.id}`);
      await load(data!.sort);
    },
  });
</script>

{#snippet name(f: FileRow)}<a href={attachmentPath(f)} title={f.description}>{f.filename}</a>{/snippet}
{#snippet digest(f: FileRow)}<code class="small">{f.digestType}: {f.digest ?? ''}</code>{/snippet}
{#snippet buttons(f: FileRow)}
  <span class="row end">
    <a class="button icon" href={downloadPath(f)} aria-label="{t('attachment.download')}: {f.filename}" title={t('attachment.download')}><Icon name="download" /></a>
    {#if manage}<button type="button" class="ghost icon" aria-label="{t('common.delete')}: {f.filename}" title={t('common.delete')} onclick={() => remove(f)}><Icon name="close" /></button>{/if}
  </span>
{/snippet}

<Shell active="/projects" title={t('file.plural')} path={projectCrumbs(data?.project, t('file.plural'), 'files')}>
  {#snippet actions()}{#if manage}<a class="button primary" href={url(`${projectPath(project)}/files/new`)}>{t('file.new')}</a>{/if}{/snippet}
  {#if !data}
    <Spinner />
  {:else}
    {#each data.containers as c (`${c.type}-${c.id}`)}
      <div class="card">
        {#if c.type === 'Version'}<h2><a href={url(`/versions/${c.id}`)}>{c.version}</a></h2>{/if}
        <ServerTable rows={c.files} empty={t('common.noData')} {sort} {onsort} columns={[
          { id: 'filename', header: t('file.filename'), sort: 'filename', cell: name, rowHeader: true },
          { id: 'created_on', header: t('file.date'), sort: 'created_on', text: (f) => formatTime(f.createdOn), nowrap: true },
          { id: 'size', header: t('file.size'), sort: 'size', text: (f) => humanSize(f.filesize), nowrap: true, end: true },
          { id: 'downloads', header: t('file.downloads'), sort: 'downloads', text: (f) => String(f.downloads), end: true },
          { id: 'digest', header: t('file.digest'), cell: digest },
          { id: 'buttons', header: '', cell: buttons, nowrap: true },
        ]} />
      </div>
    {:else}<div class="card ttkt-pad muted">{t('common.noData')}</div>{/each}
  {/if}
</Shell>

<style>
  .card {
    overflow: hidden;
  }
  h2 {
    padding: 10px 16px;
  }
  .end {
    flex-wrap: nowrap;
    justify-content: flex-end;
  }
</style>
