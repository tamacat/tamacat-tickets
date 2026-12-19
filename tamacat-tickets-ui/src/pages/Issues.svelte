<script lang="ts">
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import Modal from '@tamacat/svelte-ui/Modal.svelte';
  import MultiSelect from '@tamacat/svelte-ui/MultiSelect.svelte';
  import Pagination from '@tamacat/svelte-ui/Pagination.svelte';

  import { api, errorText } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { dateText } from '../lib/dates';
  import { projectPath } from '../lib/projects';
  import { loadMenu, runAction, type ContextMenuData } from '../app/bulk.ts';
  import CsvExport from '../app/CsvExport.svelte';
  import DeleteIssues from '../app/DeleteIssues.svelte';
  import FilterRows from '../app/FilterRows.svelte';
  import { fieldDef, filterParams, setCurrentOptions, type Filter, type Options } from '../app/filters.ts';
  import { flash } from '../app/flash.svelte.ts';
  import { COLUMNS } from '../app/issue-columns.ts';
  import IssueMenu from '../app/IssueMenu.svelte';
  import IssueTable, { type Group, type Row } from '../app/IssueTable.svelte';
  import SaveQuery from '../app/SaveQuery.svelte';
  import Shell from '../app/Shell.svelte';

  /** The issue list (Redmine: /issues, /projects/{identifier}/issues). */
  interface Sort {
    column: string;
    desc: boolean;
  }

  interface ListResponse {
    project?: { id: number; identifier: string; name: string };
    canAddIssues?: boolean;
    canImportIssues?: boolean;
    query: {
      id?: number;
      name?: string;
      editable?: boolean;
      filters: Filter[];
      sort: Sort[];
      columns: string[];
      groupBy: string | null;
      totals: string[];
    };
    savedQueries: { id: number; name: string; global: boolean }[];
    total: number;
    page: number;
    perPage: number;
    perPageOptions: number[];
    issues: Row[];
    groups: Group[];
    totals: Record<string, number>;
    availableTotals: string[];
    canSaveQuery: boolean;
  }

  /** What the URL says (Redmine's parameters, so that the page can be bookmarked and shared). */
  interface View {
    queryId?: number;
    filters?: Filter[];
    sort: Sort[];
    page: number;
    perPage?: number;
    groupBy?: string | null;
    totals?: string[];
  }

  const OPEN: Filter[] = [{ field: 'status_id', operator: 'o', values: [''] }];
  const match = window.location.pathname.substring(boot.contextPath.length).match(/^\/projects\/([^/]+)\/issues\/?$/);
  const projectKey = match ? decodeURIComponent(match[1]) : null;
  const listPath = projectKey ? `${projectPath(projectKey)}/issues` : '/issues';

  let data = $state.raw<ListResponse | null>(null);
  let options = $state.raw<Options | null>(null);
  let loading = $state(true);
  // the filter panel: applied with its button
  let draft = $state.raw<Filter[]>([]);
  let groupBy = $state('');
  let totals = $state.raw<string[]>([]);
  // bulk operations (T-206): the selected issues and what they allow
  let selected = $state.raw<number[]>([]);
  let menu = $state.raw<ContextMenuData | null>(null);
  let at = $state.raw<{ x: number; y: number } | null>(null);
  let dialog = $state<'csv' | 'new' | 'edit' | 'remove' | 'delete' | null>(null);
  let table = $state<IssueTable>();
  let asked = 0;

  async function load(search: string) {
    const n = ++asked;
    const p = new URLSearchParams(search);
    if (projectKey) p.set('project', projectKey);
    loading = true;
    try {
      const r = await api.get<ListResponse>(`/api/issues?${p.toString()}`);
      if (n !== asked) return;
      data = r;
      draft = r.query.filters;
      groupBy = r.query.groupBy ?? '';
      totals = r.query.totals;
      select([]);
    } catch (e) {
      if (n !== asked) return;
      flash('bad', errorText(e));
    }
    loading = false;
  }
  const reload = () => load(window.location.search);
  void reload();
  api.get<Options>(`/api/issues/options${projectKey ? `?project=${encodeURIComponent(projectKey)}` : ''}`).then((o) => {
    setCurrentOptions(o);
    options = o;
  }, (e) => flash('bad', errorText(e)));

  function toSearch(v: View): string {
    const p = new URLSearchParams();
    if (v.filters) filterParams(p, v.filters);
    else if (v.queryId) p.append('query_id', String(v.queryId));
    if (v.sort.length) p.append('sort', v.sort.map((c) => (c.desc ? `${c.column}:desc` : c.column)).join(','));
    if (v.groupBy !== undefined) p.append('group_by', v.groupBy ?? '');
    if (v.totals !== undefined) {
      p.append('t[]', '');
      v.totals.forEach((x) => p.append('t[]', x));
    }
    if (v.page > 1) p.append('page', String(v.page));
    if (v.perPage) p.append('per_page', String(v.perPage));
    return p.toString();
  }

  function go(v: View) {
    const search = toSearch(v);
    window.history.pushState(null, '', window.location.pathname + (search ? `?${search}` : ''));
    void load(search);
  }

  /** The current list, changed by one setting (keeps the saved query unless the filters change). */
  function current(change: Partial<View>): View {
    const q = data?.query;
    const own = q?.id === undefined;
    return {
      queryId: q?.id,
      filters: own ? q?.filters : undefined,
      sort: q?.sort ?? [],
      page: 1,
      perPage: data && data.perPage !== data.perPageOptions[0] ? data.perPage : undefined,
      groupBy: own ? q?.groupBy ?? null : undefined,
      totals: own ? q?.totals : undefined,
      ...change,
    };
  }

  const clear = () => go({ sort: [], page: 1, filters: OPEN });
  const sortBy = (column: string, desc: boolean) =>
    go(current({ sort: [{ column, desc }, ...(data?.query.sort ?? []).filter((s) => s.column !== column)].slice(0, 3) }));

  function select(ids: number[]) {
    selected = ids;
    menu = null;
    at = null;
  }

  /** Opens the menu of the selected issues at a point, and reads what they allow. */
  async function openMenu(x: number, y: number) {
    const ids = selected;
    at = { x, y };
    menu = null;
    try {
      const m = await loadMenu(ids);
      if (ids === selected) menu = m;
    } catch (e) {
      at = null;
      flash('bad', errorText(e));
    }
  }

  function onRowMenu(row: Row, x: number, y: number) {
    if (!selected.includes(row.id)) select([row.id]);
    void openMenu(x, y);
  }

  function onAction(id: string) {
    if (!menu) return;
    runAction(id, menu, (message, ok) => {
      flash(ok ? 'ok' : 'bad', message);
      if (ok) void reload();
    }, () => (dialog = 'delete'));
  }

  async function removeQuery() {
    try {
      await api.del(`/api/queries/${data?.query.id}`);
      clear();
    } catch (e) {
      flash('bad', errorText(e));
    }
    dialog = null;
  }

  function totalLabel(name: string): string {
    return name.startsWith('cf_') ? options?.customFields.find((c) => c.id === name)?.name ?? name : t(`query.${name}`);
  }
  const totalText = (values: Record<string, number>) =>
    Object.entries(values).map(([k, v]) => `${totalLabel(k)}: ${k.startsWith('cf_') && Number.isInteger(v) ? v : v.toFixed(2)}`).join('  ');

  const isDate = (column: string | null | undefined) => !!column && ['date', 'date_past'].includes(fieldDef(column)?.type ?? '');

  function groupLabel(g: Group): string {
    if (g.label === null) return t('query.none');
    const by = data?.query.groupBy;
    return by === 'is_private' ? t(g.label === '1' ? 'common.yes' : 'common.no') : by === 'done_ratio' ? `${g.label}%` : /^\d{4}-\d\d-\d\d$/.test(g.label) && isDate(by) ? dateText(g.label) : g.label;
  }

  const project = $derived(data?.project);
  const priorities = $derived(new Map((options?.priorities ?? []).map((p) => [p.id, p.positionName])));
  const note = $derived([data?.query.name, data && Object.keys(data.totals).length > 0 ? `${t('query.totals')}: ${totalText(data.totals)}` : ''].filter(Boolean).join(' — '));

  function csvParams(): URLSearchParams {
    const p = new URLSearchParams(window.location.search);
    if (projectKey) p.set('project', projectKey);
    return p;
  }
</script>

<svelte:window onpopstate={() => void reload()} />

<Shell active={projectKey ? '/projects' : '/issues'} title={t('nav.issues')} path={project
  ? [{ text: t('nav.projects'), href: '/projects' }, { text: project.name, href: projectPath(project.identifier) }, { text: t('nav.issues'), href: listPath }]
  : [{ text: t('nav.issues'), href: '/issues' }]}>
  {#snippet heading()}{t('nav.issues')}{#if data}{' '}<span class="muted">({data.total})</span>{/if}{/snippet}
  {#snippet description()}{note}{/snippet}
  {#snippet actions()}
    {#if data?.canImportIssues && !boot.readOnly}<a class="button" href={url(project ? `${projectPath(project.identifier)}/issues/imports/new` : '/issues/imports/new')}>{t('import.button')}</a>{/if}
    {#if data}<button type="button" onclick={() => (dialog = 'csv')}><Icon name="download" />CSV</button>{/if}
    {#if project && data?.canAddIssues && !boot.readOnly}<a class="button primary" href={url(`${projectPath(project.identifier)}/issues/new`)}>{t('issue.new')}</a>{/if}
  {/snippet}

  <div class="card list">
    <details open>
      <summary>{t('issues.filters', { n: draft.length })}</summary>
      <form onsubmit={(e) => { e.preventDefault(); go(current({ queryId: undefined, filters: draft, groupBy: groupBy || null, totals })); }}>
        <FilterRows {draft} onchange={(f) => (draft = f)} {options} inProject={projectKey !== null} />
        <div class="row">
          <select aria-label={t('query.groupBy')} bind:value={groupBy}>
            <option value="">{t('query.noGroup')}</option>
            {#each (options?.groupable ?? []).filter((g) => COLUMNS[g]) as g (g)}<option value={g}>{t(COLUMNS[g].label)}</option>{/each}
          </select>
          <MultiSelect label={t('query.totals')} placeholder={t('query.totals')} options={(data?.availableTotals ?? []).map((x) => ({ value: x, label: totalLabel(x) }))} values={totals} onchange={(v) => (totals = v)} />
          <button type="submit" class="primary">{t('issues.apply')}</button>
          <button type="button" onclick={clear}>{t('issues.clear')}</button>
        </div>
      </form>
    </details>
    <div class="row bar">
      <button type="button" disabled={selected.length === 0} aria-haspopup="menu" onclick={(e) => { const b = e.currentTarget.getBoundingClientRect(); void openMenu(b.left, b.bottom + 4); }}>
        {t('bulk.actions')}{selected.length > 0 ? ` (${selected.length})` : ''}<Icon name="down" />
      </button>
      <select aria-label={t('issues.savedQueries')} value={String(data?.query.id ?? '')}
        onchange={(e) => { const id = e.currentTarget.value; if (id) go({ queryId: Number(id), sort: [], page: 1 }); else clear(); }}>
        <option value="">{t('issues.noSavedQuery')}</option>
        {#each data?.savedQueries ?? [] as q (q.id)}<option value={String(q.id)}>{q.name}{q.global ? ` (${t('issues.global')})` : ''}</option>{/each}
      </select>
      {#if data?.query.id && data.query.editable}
        <button type="button" onclick={() => (dialog = 'edit')}>{t('query.edit')}</button>
        <button type="button" onclick={() => (dialog = 'remove')}>{t('query.delete')}</button>
      {/if}
      {#if data?.canSaveQuery && !boot.readOnly}<button type="button" disabled={!options} onclick={() => (dialog = 'new')}>{t('query.saveAs')}</button>{/if}
      {#if table?.customized()}<button type="button" class="ghost" onclick={() => table?.resetWidths()}>{t('issues.resetWidths')}</button>{/if}
      {#if data}
        <span class="row end">
          <select aria-label={t('issues.perPageLabel')} value={data.perPage} onchange={(e) => go(current({ perPage: Number(e.currentTarget.value) }))}>
            {#each data.perPageOptions as n (n)}<option value={n}>{t('issues.perPage', { n })}</option>{/each}
          </select>
          <Pagination page={data.page - 1} pageSize={data.perPage} total={data.total} onchange={(p) => go(current({ page: p + 1 }))} />
        </span>
      {/if}
    </div>
    <IssueTable bind:this={table} rows={data?.issues ?? []} columns={(data?.query.columns ?? ['subject']).filter((c) => COLUMNS[c])} groups={data?.groups ?? []} groupBy={data?.query.groupBy ?? null}
      sort={data?.query.sort[0]} onsort={sortBy} {selected} onselect={select} onmenu={onRowMenu} {priorities} {loading}>
      {#snippet groupText(g)}{groupLabel(g)} <span class="muted small">({g.count}) {totalText(g.totals)}</span>{/snippet}
    </IssueTable>
    {#if data && data.total > data.perPage}
      <div class="row bar"><span class="end"><Pagination page={data.page - 1} pageSize={data.perPage} total={data.total} onchange={(p) => go(current({ page: p + 1 }))} /></span></div>
    {/if}
  </div>
</Shell>

{#if at}<IssueMenu x={at.x} y={at.y} {menu} {listPath} onitem={onAction} onclose={() => (at = null)} />{/if}
{#if dialog === 'delete' && menu}
  <DeleteIssues {menu} onclose={() => (dialog = null)} ondeleted={() => { dialog = null; flash('ok', t('bulk.deleted')); void reload(); }} />
{:else if dialog === 'remove'}
  <Modal title={t('query.delete')} confirmLabel={t('common.delete')} danger onclose={() => (dialog = null)} onconfirm={removeQuery}><p>{t('query.confirmDelete')}</p></Modal>
{:else if dialog === 'csv' && data}
  <CsvExport path="/api/issues/csv" params={csvParams()} columns={data.query.columns} blocks onclose={() => (dialog = null)} />
{:else if (dialog === 'new' || dialog === 'edit') && data && options}
  <SaveQuery queryId={dialog === 'edit' ? data.query.id : undefined} project={projectKey} {options} onclose={() => (dialog = null)}
    query={{ filters: draft, sort: data.query.sort, groupBy: data.query.groupBy, totals: data.query.totals, columns: data.query.columns }}
    onsaved={(id) => { dialog = null; flash('ok', t('query.saved')); go({ queryId: id, sort: [], page: 1 }); }} />
{/if}

<style>
  .list {
    overflow: hidden;
  }
  details {
    padding: 10px 12px;
    border-bottom: 1px solid var(--border);
  }
  summary {
    font-weight: 600;
    cursor: pointer;
  }
  form {
    display: flex;
    flex-direction: column;
    gap: 10px;
    margin-top: 8px;
  }
  .bar {
    padding: 8px 12px;
  }
  .end {
    margin-left: auto;
  }
</style>
