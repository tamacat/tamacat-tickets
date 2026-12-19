<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Pagination from '@tamacat/svelte-ui/Pagination.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { repoName, revisionPath, revisionsPath, type Changeset, type Repo } from '../lib/repository';
  import { projectCrumbs, segments, type ProjectRef } from '../app/crumbs.ts';
  import FindRevision from '../app/FindRevision.svelte';
  import ServerTable from '../app/ServerTable.svelte';
  import Shell from '../app/Shell.svelte';
  import WikiText from '../app/WikiText.svelte';

  /** The revisions of a repository (T-607): Redmine's /projects/{id}/repository/{repository}/revisions. */
  interface Data {
    project: ProjectRef;
    repository: Repo;
    repositories: Repo[];
    revisions: Changeset[];
    count: number;
    page: number;
    perPage: number;
  }

  let data = $state.raw<Data | null>(null);
  let error = $state('');
  const p = new URLSearchParams(window.location.search);
  p.set('project', segments[1]);
  p.set('repository', segments[3]);
  api.get<Data>(`/api/repository/revisions?${p}`).then((d) => (data = d), (e) => (error = errorText(e)));

  function go(page: number) {
    const q = new URLSearchParams(window.location.search);
    q.set('page', String(page));
    window.location.search = q.toString();
  }

  /** String#truncate(30) of the committer */
  const truncate = (s: string) => (Array.from(s).length > 30 ? `${Array.from(s).slice(0, 27).join('')}...` : s);
</script>

{#snippet revision(c: Changeset)}<a href={url(revisionPath(data!.project.identifier, data!.repository, c.identifier))} title={t('repository.revisionId', { value: c.formatIdentifier })}>{c.formatIdentifier}</a>{/snippet}
{#snippet author(c: Changeset)}{#if c.user}<a href={url(`/users/${c.user.id}`)}>{c.user.name}</a>{:else}{truncate(c.author)}{/if}{/snippet}
{#snippet comments(c: Changeset)}<WikiText html={c.html ?? ''} />{/snippet}

<Shell active="/projects" title={t('repository.revisions')} path={projectCrumbs(data?.project, t('repository.revisions'), '')}>
  {#snippet actions()}
    {#if data}
      {#if data.repositories.length > 1}
        <select aria-label={t('repository.repository')} value={data.repository.identifierParam} onchange={(e) => { const r = data!.repositories.find((x) => x.identifierParam === e.currentTarget.value); if (r) window.location.href = url(revisionsPath(data!.project.identifier, r)); }}>
          {#each data.repositories as r (r.id)}<option value={r.identifierParam}>{repoName(r)}</option>{/each}
        </select>
      {/if}
      <FindRevision project={data.project.identifier} repository={data.repository.identifierParam} />
    {/if}
  {/snippet}
  {#if error}
    <Alert tone="bad">{error}</Alert>
  {:else if !data}
    <Spinner />
  {:else}
    <div class="card">
      <div class="row end"><Pagination page={data.page - 1} pageSize={data.perPage} total={data.count} onchange={(x) => go(x + 1)} /></div>
      <ServerTable rows={data.revisions} empty={t('activity.noData')} columns={[
        { id: 'id', header: '#', cell: revision, nowrap: true },
        { id: 'date', header: t('repository.date'), text: (c) => formatTime(c.committedOn), nowrap: true },
        { id: 'author', header: t('repository.author'), cell: author },
        { id: 'comments', header: t('repository.comments'), cell: comments },
      ]} />
    </div>
    <div class="muted small">{t('repository.inRedmine')}</div>
  {/if}
</Shell>

<style>
  .card {
    overflow: hidden;
  }
  .end {
    justify-content: flex-end;
    padding: 6px 10px;
  }
</style>
