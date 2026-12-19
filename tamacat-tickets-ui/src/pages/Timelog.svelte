<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import Pagination from '@tamacat/svelte-ui/Pagination.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { dateText } from '../lib/dates';
  import { issuePath } from '../lib/issues';
  import { projectPath } from '../lib/projects';
  import { ask } from '../app/ask.svelte.ts';
  import CsvExport from '../app/CsvExport.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import ServerTable from '../app/ServerTable.svelte';
  import Shell from '../app/Shell.svelte';
  import { base, crumbs, parameters, type Entry, type ProjectRef, type Ref } from '../app/timelog-data.ts';

  /** The time entries (Redmine: /time_entries, /projects/{identifier}/time_entries). */
  interface ListData {
    project?: ProjectRef;
    query: { sort: { column: string; desc: boolean }[]; columns: string[] };
    total: number;
    totalHoursText: string;
    page: number;
    perPage: number;
    canLog: boolean;
    canImport?: boolean;
    activities: Ref[];
    entries: Entry[];
  }

  const q = new URLSearchParams(window.location.search);
  let data = $state.raw<ListData | null>(null);
  let csv = $state(false);
  let from = $state(q.get('from') ?? '');
  let to = $state(q.get('to') ?? '');
  let userId = $state(q.get('user_id') ?? '');
  let activity = $state(q.get('activity_id') ?? '');

  async function load() {
    try {
      data = await api.get<ListData>(`/api/time_entries?${parameters()}`);
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load();

  /** Loads the page again with changed parameters, the others stay; {@code own}: the filters are those of the form only. */
  function go(change: Record<string, string>, own = false) {
    const p = new URLSearchParams(window.location.search);
    p.delete('page');
    if (own) [...p.keys()].filter((k) => /^(f|op|v)\[/.test(k)).forEach((k) => p.delete(k));
    for (const [k, v] of Object.entries(change)) {
      if (v) p.set(k, v);
      else p.delete(k);
    }
    window.location.href = url(`${base}?${p}`);
  }

  const remove = (e: Entry) => ask({
    title: t('common.delete'),
    text: t('timelog.confirmDelete'),
    run: async () => {
      await api.del(`/api/time_entries/${e.id}`);
      await load();
    },
  });
</script>

{#snippet projectCell(e: Entry)}<a href={url(projectPath(e.project.identifier))}>{e.project.name}</a>{/snippet}
{#snippet issueCell(e: Entry)}{#if e.issue}<a href={url(issuePath(e.issue.id))}>{e.issue.tracker ? `${e.issue.tracker} ` : ''}#{e.issue.id}{e.issue.subject ? `: ${e.issue.subject}` : ''}</a>{/if}{/snippet}
{#snippet actionsCell(e: Entry)}
  {#if e.editable}
    <span class="row actions"><a class="button ghost" href={url(`/time_entries/${e.id}/edit`)}>{t('common.edit')}</a><button type="button" class="ghost" onclick={() => remove(e)}>{t('common.delete')}</button></span>
  {/if}
{/snippet}

<Shell active="/projects" title={t('timelog.title')} path={crumbs(data?.project)}>
  {#snippet description()}{data ? t('timelog.totalHours', { hours: data.totalHoursText }) : ''}{/snippet}
  {#snippet actions()}
    {#if data}
      <a class="button" href={url(`${base}/report${window.location.search}`)}>{t('timelog.report')}</a>
      <button type="button" onclick={() => (csv = true)}><Icon name="download" />CSV</button>
      {#if data.canImport && !boot.readOnly}<a class="button" href={url(`/time_entries/imports/new${data.project ? `?project_id=${encodeURIComponent(data.project.identifier)}` : ''}`)}>{t('import.button')}</a>{/if}
      {#if data.canLog}<a class="button primary" href={url(`${base}/new`)}>{t('timelog.log')}</a>{/if}
    {/if}
  {/snippet}
  {#if !data}
    <Spinner />
  {:else}
    <div class="card">
      <form onsubmit={(e) => { e.preventDefault(); go({ from, to, user_id: userId, activity_id: activity }, true); }}>
        <div class="grid-3">
          <Field label={t('timelog.from')}><input type="date" bind:value={from} /></Field>
          <Field label={t('timelog.to')}><input type="date" bind:value={to} /></Field>
          <Field label={t('field.user')}>
            <select bind:value={userId}>
              <option value="">{t('timelog.allUsers')}</option><option value="me">{t('timelog.me')}</option>
              {#if userId !== '' && userId !== 'me'}<option value={userId}>#{userId}</option>{/if}
            </select>
          </Field>
          <Field label={t('timelog.activity')}><select bind:value={activity}><option value="">{t('timelog.allActivities')}</option>{#each data.activities as a (a.id)}<option value={String(a.id)}>{a.name}</option>{/each}</select></Field>
        </div>
        <div class="row">
          <button type="submit">{t('common.apply')}</button>
          <a class="button" href={url(base)}>{t('common.clear')}</a>
        </div>
      </form>
      <div class="row spread bar">
        <h2>{t('timelog.entries')} <span class="muted">{data.total}</span></h2>
        {#if data.total > data.perPage}<Pagination page={data.page - 1} pageSize={data.perPage} total={data.total} onchange={(p) => go({ page: String(p + 1) })} />{/if}
      </div>
      <ServerTable rows={data.entries} empty={t('timelog.noEntries')} sort={data.query.sort[0]} onsort={(c, desc) => go({ sort: desc ? `${c}:desc` : c })} columns={[
        ...(data.project ? [] : [{ id: 'project', header: t('field.project'), sort: 'project', cell: projectCell }]),
        { id: 'spent_on', header: t('timelog.date'), sort: 'spent_on', text: (e) => dateText(e.spentOn), nowrap: true },
        { id: 'user', header: t('field.user'), sort: 'user', text: (e) => e.user.name, nowrap: true },
        { id: 'activity', header: t('timelog.activity'), sort: 'activity', text: (e) => e.activity.name, nowrap: true },
        { id: 'issue', header: t('timelog.issue'), sort: 'issue', cell: issueCell },
        { id: 'comments', header: t('timelog.comments'), text: (e) => e.comments ?? '' },
        { id: 'hours', header: t('timelog.hours'), sort: 'hours', text: (e) => e.hoursText, end: true, nowrap: true },
        { id: 'actions', header: '', cell: actionsCell },
      ]} />
    </div>
  {/if}
</Shell>
{#if csv && data}<CsvExport path="/api/time_entries/csv" params={parameters()} columns={data.query.columns} onclose={() => (csv = false)} />{/if}

<style>
  .card {
    overflow: hidden;
  }
  form {
    display: flex;
    flex-direction: column;
    gap: 10px;
    padding: 12px 16px;
    border-bottom: 1px solid var(--border);
  }
  .bar {
    padding: 8px 16px;
  }
  .actions {
    flex-wrap: nowrap;
    justify-content: flex-end;
  }
</style>
