<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import Menu from '@tamacat/svelte-ui/Menu.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import SimpleTable from '@tamacat/svelte-ui/SimpleTable.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { PROJECT_CLOSED, projectFromLocation, projectPath, type ProjectSummary } from '../lib/projects';
  import { ask } from '../app/ask.svelte.ts';
  import DeleteProject from '../app/DeleteProject.svelte';
  import { flash, flashNextPage } from '../app/flash.svelte.ts';
  import Shell from '../app/Shell.svelte';

  /** A project's overview (Redmine: /projects/{identifier}). */
  interface Overview {
    project: ProjectSummary & { homepage: string | null; createdOn: string | null };
    ancestors: { identifier: string; name: string }[];
    subprojects: ProjectSummary[];
    members: { roleId: number; role: string; principals: { id: number; name: string; group: boolean }[] }[];
    issues: {
      withSubprojects: boolean;
      visible: boolean;
      trackers: { id: number; name: string; open: number; closed: number; total: number }[];
      open: number;
      closed: number;
      total: number;
    };
    wiki: boolean;
    news: boolean;
    boards: boolean;
    documents: boolean;
    files: boolean;
    calendar: boolean;
    gantt: boolean;
    /** T-607: the default repository's identifier param, or "" */
    repository: string;
    latestNews: { id: number; title: string; summary: string; author: string | null; createdOn: string | null; commentsCount: number }[];
    timeEntries: boolean;
    roadmap: boolean;
    settings: boolean;
    closable: boolean;
    archivable: boolean;
    deletable: boolean;
    addSubproject: boolean;
  }

  const identifier = projectFromLocation(boot.contextPath);
  let data = $state.raw<Overview | null>(null);
  let deleting = $state(false);

  async function load() {
    try {
      data = await api.get<Overview>(`/api/projects/${encodeURIComponent(identifier)}`);
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load();

  const p = $derived(data?.project);
  const pages = $derived(data ? ([
    [true, 'activity', 'nav.activity'],
    [data.issues.visible, 'issues', 'nav.issues'],
    [data.news, 'news', 'news.title'],
    [data.documents, 'documents', 'document.plural'],
    [data.files, 'files', 'file.plural'],
    [data.calendar, 'issues/calendar', 'calendar.title'],
    [data.gantt, 'issues/gantt', 'gantt.title'],
    [data.repository !== '', `repository/${encodeURIComponent(data.repository)}/revisions`, 'repository.repository'],
    [data.boards, 'boards', 'board.plural'],
    [data.wiki, 'wiki', 'wiki.title'],
    [data.roadmap, 'roadmap', 'roadmap.title'],
    [data.timeEntries, 'time_entries', 'timelog.title'],
    [data.settings, 'settings', 'settings.title'],
    [true, 'search', 'nav.search'],
  ] as const).filter((x) => x[0]) : []);

  const menu = $derived(!data || boot.readOnly ? [] : [
    ...(data.addSubproject ? [{ id: 'subproject', text: t('project.newSubproject') }] : []),
    ...(data.closable ? [data.project.status === PROJECT_CLOSED ? { id: 'reopen', text: t('project.reopen') } : { id: 'close', text: t('project.close') }] : []),
    ...(data.archivable ? [{ id: 'archive', text: t('admin.project.archive') }] : []),
    ...(data.deletable ? [{ id: 'delete', text: t('project.delete') }] : []),
  ]);

  // ProjectsController#close, #reopen (close_project), #archive (administrators)
  async function lifecycle(what: string) {
    await api.post(`/api/projects/${encodeURIComponent(identifier)}/${what}`, {});
    if (what === 'archive') window.location.href = url('/admin/projects');
    else await load();
  }

  function onMenu(id: string) {
    if (id === 'delete') deleting = true;
    else if (id === 'subproject') window.location.href = url(`/projects/new?parent_id=${p!.id}`);
    else if (id === 'reopen') void lifecycle(id).catch((e) => flash('bad', errorText(e)));
    else {
      const title = t(id === 'close' ? 'project.close' : 'admin.project.archive');
      ask({ title, label: title, danger: false, text: t(id === 'close' ? 'project.closeConfirm' : 'admin.project.archiveConfirm'), run: () => lifecycle(id) });
    }
  }
</script>

<Shell active="/projects" title={p?.name ?? identifier} path={[
  { text: t('nav.projects'), href: '/projects' },
  ...(data?.ancestors ?? []).map((a) => ({ text: a.name, href: projectPath(a.identifier) })),
  ...(p ? [{ text: p.name, href: projectPath(p.identifier) }] : []),
]}>
  {#snippet description()}{identifier}{/snippet}
  {#snippet actions()}
    {#if menu.length > 0}<Menu align="end" items={menu} onselect={onMenu}>{#snippet trigger()}{t('project.actions')}<Icon name="down" />{/snippet}</Menu>{/if}
  {/snippet}

  {#if !data || !p}
    <Spinner />
  {:else}
    <nav class="row" aria-label={p.name}>{#each pages as [, path, key] (path)}<a class="button" href={url(`${projectPath(p.identifier)}/${path}`)}>{t(key)}</a>{/each}</nav>
    {#if p.status === PROJECT_CLOSED}<Alert>{t('project.closedNotice')}</Alert>{/if}
    <Section title={t('project.overview')}>
      {#if p.description}<div class="ttkt-pre">{p.description}</div>{/if}
      <dl class="facts">
        <div><dt>{t('field.homepage')}</dt><dd>{#if p.homepage}<a href={p.homepage} target="_blank" rel="noopener noreferrer">{p.homepage}</a>{:else}-{/if}</dd></div>
        <div><dt>{t('field.public')}</dt><dd>{t(p.isPublic ? 'common.yes' : 'common.no')}</dd></div>
        <div><dt>{t('field.identifier')}</dt><dd>{p.identifier}</dd></div>
      </dl>
    </Section>
    <div class="columns">
      <Section title={t('project.issueTracking')} help={data.issues.visible && data.issues.withSubprojects ? t('project.issuesWithSubprojects') : undefined}>
        {#if data.issues.visible}
          <SimpleTable rows={data.issues.trackers} columns={[
            { id: 'tracker', header: t('field.tracker'), text: (c) => c.name, rowHeader: true },
            { id: 'open', header: t('project.open'), text: (c) => String(c.open) },
            { id: 'closed', header: t('project.closedIssues'), text: (c) => String(c.closed) },
            { id: 'total', header: t('project.total'), text: (c) => String(c.total) },
          ]}>{#snippet empty()}{t('project.noTrackers')}{/snippet}</SimpleTable>
          {#if data.issues.trackers.length > 0}<div class="muted">{t('project.totals', { open: data.issues.open, closed: data.issues.closed, total: data.issues.total })}</div>{/if}
        {:else}<span class="muted">{t('project.noIssueAccess')}</span>{/if}
      </Section>
      <div class="stack">
        <Section title={t('project.members')}>
          <dl class="members">
            {#each data.members as m (m.roleId)}<div><dt>{m.role}</dt><dd>{m.principals.map((x) => x.name).join(', ')}</dd></div>{:else}<span class="muted">{t('project.noMembers')}</span>{/each}
          </dl>
        </Section>
        {#if data.news && data.latestNews.length > 0}
          <Section title={t('news.latest')}>
            {#snippet actions()}<a href={url(`${projectPath(p.identifier)}/news`)}>{t('news.viewAll')}</a>{/snippet}
            {#each data.latestNews as n (n.id)}
              <div>
                <a href={url(`/news/${n.id}`)}>{n.title}</a>
                {#if n.summary}<div>{n.summary}</div>{/if}
                <div class="muted small">{t('news.addedBy', { author: n.author ?? '', time: formatTime(n.createdOn) })}</div>
              </div>
            {/each}
          </Section>
        {/if}
        {#if data.subprojects.length > 0}
          <Section title={t('project.subprojects')}>{#each data.subprojects as s (s.id)}<a href={url(projectPath(s.identifier))}>{s.name}</a>{/each}</Section>
        {/if}
      </div>
    </div>
  {/if}
</Shell>

{#if deleting && p && data}
  <DeleteProject project={p} subprojects={data.subprojects.map((s) => s.name)} onclose={() => (deleting = false)} ondeleted={(admin) => {
    flashNextPage(t('project.deleteScheduled'));
    window.location.href = url(admin ? '/admin/projects' : '/projects');
  }} />
{/if}

<style>
  nav {
    gap: 6px;
  }
  .columns {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(380px, 100%), 1fr));
    gap: 12px;
    align-items: start;
  }
  .members {
    display: flex;
    flex-direction: column;
    gap: 8px;
    margin: 0;
  }
  dt {
    font-size: var(--fs-s);
    color: var(--fg-3);
  }
  dd {
    margin: 0;
  }
</style>
