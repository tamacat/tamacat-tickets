<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { formatTime, issuePath } from '../lib/issues';
  import { projectPath } from '../lib/projects';
  import { repoName, revisionPath, revisionsPath, type Changeset, type Repo } from '../lib/repository';
  import ChangeTree, { changeTree, type Change } from '../app/ChangeTree.svelte';
  import { param, segments, type ProjectRef } from '../app/crumbs.ts';
  import FindRevision from '../app/FindRevision.svelte';
  import Shell from '../app/Shell.svelte';
  import WikiText from '../app/WikiText.svelte';

  /** A revision (T-607): Redmine's /projects/{id}/repository/{repository}/revisions/{rev} (and .../revision?rev=). */
  interface Data {
    project: ProjectRef;
    repository: Repo;
    repositories: Repo[];
    changeset: Changeset;
    previous?: Changeset;
    next?: Changeset;
    parents: Changeset[];
    children: Changeset[];
    issues: { id: number; tracker: string; subject: string; closed: boolean }[];
    changes?: Change[];
  }

  const rev = segments[4] === 'revisions' ? segments[5] : param('rev') ?? '';
  let data = $state.raw<Data | null>(null);
  let error = $state('');
  const c = $derived(data?.changeset);
  const title = $derived(`${t('repository.revision')} ${c?.formatIdentifier ?? rev}`);
  api.get<Data>(`/api/repository/revision?${new URLSearchParams({ project: segments[1], repository: segments[3], rev })}`).then((d) => (data = d), (e) => (error = errorText(e)));
</script>

{#snippet link(x: Changeset, text?: string)}<a href={url(revisionPath(data!.project.identifier, data!.repository, x.identifier))} title={t('repository.revisionId', { value: x.formatIdentifier })}>{text ?? x.formatIdentifier}</a>{/snippet}
{#snippet links(list: Changeset[])}{#each list as x, i (x.id)}{i > 0 ? ', ' : ''}{@render link(x)}{/each}{/snippet}

<Shell active="/projects" {title} path={data ? [
  { text: t('nav.projects'), href: '/projects' }, { text: data.project.name, href: projectPath(data.project.identifier) },
  { text: t('repository.revisions'), href: revisionsPath(data.project.identifier, data.repository) }, { text: title, href: '#' },
] : []}>
  {#snippet description()}{data && data.repositories.length > 1 ? repoName(data.repository) : ''}{/snippet}
  {#snippet actions()}
    {#if data}
      <span>« {#if data.previous}{@render link(data.previous, t('repository.previous'))}{:else}{t('repository.previous')}{/if} | {#if data.next}{@render link(data.next, t('repository.next'))}{:else}{t('repository.next')}{/if} »</span>
      <FindRevision project={data.project.identifier} repository={data.repository.identifierParam} value={rev} />
    {/if}
  {/snippet}
  {#if error}
    <Alert tone="bad">{error}</Alert>
  {:else if !data || !c}
    <Spinner />
  {:else}
    <div class="card ttkt-pad">
      <dl class="facts">
        <div><dt>{t('repository.author')}</dt><dd>{#if c.user}<a href={url(`/users/${c.user.id}`)}>{c.user.name}</a>{:else}{c.author}{/if}</dd></div>
        <div><dt>{t('repository.date')}</dt><dd>{formatTime(c.committedOn)}</dd></div>
        {#if c.scmid}<div><dt>ID</dt><dd><code>{c.scmid}</code></dd></div>{/if}
        {#if data.parents.length > 0}<div><dt>{t('repository.parent')}</dt><dd>{@render links(data.parents)}</dd></div>{/if}
        {#if data.children.length > 0}<div><dt>{t('repository.child')}</dt><dd>{@render links(data.children)}</dd></div>{/if}
      </dl>
      <WikiText html={c.html ?? ''} />
    </div>
    {#if data.issues.length > 0}
      <Section title={t('repository.relatedIssues')}>
        <ul>{#each data.issues as i (i.id)}<li><a href={url(issuePath(i.id))} class:ttkt-issue-closed={i.closed}>{i.tracker} #{i.id}</a>: {i.subject}</li>{/each}</ul>
      </Section>
    {/if}
    {#if data.changes}
      <Section title={t('repository.changes')}>
        <div class="tree"><ChangeTree node={changeTree(data.changes)} /></div>
        <div class="row muted small">{#each ['A', 'M', 'C', 'R', 'D'] as a (a)}<span><b class="ttkt-change-{a}">{a}</b> {t(`repository.action.${a}`)}</span>{/each}<span>{t('repository.inRedmine')}</span></div>
      </Section>
    {/if}
  {/if}
</Shell>

<style>
  ul {
    margin: 0;
    padding-left: 1.25rem;
  }
  .tree {
    margin-left: -1.2rem;
  }
</style>
