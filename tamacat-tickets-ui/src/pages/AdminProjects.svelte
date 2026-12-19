<script lang="ts">
  import Badge from '@tamacat/svelte-ui/Badge.svelte';

  import { api } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import { act, writable } from '../app/admin.ts';
  import AdminShell from '../app/AdminShell.svelte';
  import { ask } from '../app/ask.svelte.ts';
  import { param } from '../app/crumbs.ts';
  import DeleteProject from '../app/DeleteProject.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import ServerTable from '../app/ServerTable.svelte';

  /** Redmine: /admin/projects (ProjectAdminQuery): by status (active by default) and name; archive, unarchive, delete. */
  interface Row {
    id: number;
    name: string;
    identifier: string;
    isPublic: boolean;
    createdOn: string | null;
    status: number;
    parentId: number | null;
    depth: number;
  }

  const STATUSES: Record<string, string> = { '': 'admin.project.statusAll', 1: 'project.active', 5: 'project.closed', 9: 'admin.project.archived', 10: 'admin.project.scheduled' };
  let status = $state(param('status') ?? '1');
  let name = $state(param('name') ?? '');
  let rows = $state.raw<Row[]>();
  let deleting = $state.raw<Row | null>(null);
  let timer: number | undefined;

  const load = () => act(async () => {
    rows = (await api.get<{ projects: Row[] }>(`/api/admin/projects?${new URLSearchParams({ status, name })}`)).projects;
  });
  void load();

  const change = (row: Row, what: 'archive' | 'unarchive') => act(async () => {
    await api.post(`/api/projects/${row.id}/${what}`, {});
    flash('ok', t('common.saved'));
    await load();
  });

  /** The subprojects deleted with a project: those listed under it. */
  function descendants(row: Row): string[] {
    const after = rows!.slice(rows!.indexOf(row) + 1);
    const end = after.findIndex((r) => r.depth <= row.depth);
    return (end < 0 ? after : after.slice(0, end)).map((r) => r.name);
  }
</script>

{#snippet nameCell(p: Row)}<span style:padding-left="{p.depth * 20}px">{#if p.status === 1 || p.status === 5}<a href={url(projectPath(p.identifier))}>{p.name}</a>{:else}{p.name}{/if}</span>{/snippet}
{#snippet statusCell(p: Row)}<Badge tone={p.status === 1 ? 'ok' : p.status === 10 ? 'bad' : 'muted'}>{STATUSES[p.status] ? t(STATUSES[p.status]) : p.status}</Badge>{/snippet}
{#snippet actionsCell(p: Row)}
  {#if p.status !== 10}
    {#if p.status === 9}<button type="button" class="ghost" disabled={!writable} onclick={() => change(p, 'unarchive')}>{t('admin.project.unarchive')}</button>
    {:else}<button type="button" class="ghost" disabled={!writable} onclick={() => ask({ title: `${t('admin.project.archive')}: ${p.name}`, text: t('admin.project.archiveConfirm'), label: t('admin.project.archive'), run: () => change(p, 'archive') })}>{t('admin.project.archive')}</button>{/if}
    <button type="button" class="ghost" disabled={!writable} onclick={() => (deleting = p)}>{t('common.delete')}</button>
  {/if}
{/snippet}

<AdminShell title={t('admin.projects')} count={rows?.length} path={[{ text: t('admin.projects'), href: '/admin/projects' }]}>
  {#snippet actions()}{#if writable}<a class="button primary" href={url('/projects/new')}>{t('project.new')}</a>{/if}{/snippet}
  <div class="card ttkt-list">
    <div class="ttkt-pad">
      <div class="row">
        <select aria-label={t('field.status')} bind:value={status} onchange={load}>{#each ['', '1', '5', '9', '10'] as s (s)}<option value={s}>{t(STATUSES[s])}</option>{/each}</select>
        <input type="search" placeholder={t('projects.filter')} aria-label={t('projects.filter')} bind:value={name} oninput={() => { window.clearTimeout(timer); timer = window.setTimeout(load, 300); }} />
      </div>
    </div>
    <ServerTable rows={rows ?? []} empty={t(rows ? 'projects.none' : 'common.loading')} columns={[
      { id: 'name', header: t('field.name'), cell: nameCell, rowHeader: true },
      { id: 'identifier', header: t('field.identifier'), text: (p) => p.identifier },
      { id: 'public', header: t('field.public'), text: (p) => t(p.isPublic ? 'common.yes' : 'common.no') },
      { id: 'created', header: t('field.createdOn'), text: (p) => (p.createdOn ? new Date(p.createdOn).toLocaleDateString(boot.locale) : ''), nowrap: true },
      { id: 'status', header: t('field.status'), cell: statusCell },
      { id: 'actions', header: '', cell: actionsCell, nowrap: true, end: true },
    ]} />
  </div>
</AdminShell>
{#if deleting}
  <DeleteProject project={deleting} subprojects={descendants(deleting)} onclose={() => (deleting = null)} ondeleted={() => { deleting = null; flash('ok', t('project.deleteScheduled')); void load(); }} />
{/if}
