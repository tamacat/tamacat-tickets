import { type ReactNode, useEffect, useRef, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import ExpandableSection from '@cloudscape-design/components/expandable-section';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Link from '@cloudscape-design/components/link';
import Modal from '@cloudscape-design/components/modal';
import Multiselect from '@cloudscape-design/components/multiselect';
import RadioGroup from '@cloudscape-design/components/radio-group';
import Pagination from '@cloudscape-design/components/pagination';
import Select, { type SelectProps } from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Table, { type TableProps } from '@cloudscape-design/components/table';

import { api, ApiError, errorText, fieldError } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { mount } from '../lib/mount';
import { formatTime, type IssueRow } from '../lib/issues';
import { projectPath } from '../lib/projects';
import { BulkActions, ContextMenuPopup, DeleteIssuesModal, runAction, useContextMenu } from '../lib/bulk';
import { useColumnWidths } from '../lib/column-widths';
import { CsvExportModal } from '../lib/csv';
import { priorityLevel } from '../lib/theme';
import { type Filter, FilterRows, type Options, refs, setCurrentOptions } from '../lib/filters';
import { Shell, useFlash } from '../shell/Shell';

interface Sort {
  column: string;
  desc: boolean;
}

type Row = IssueRow & { group?: string };

interface Group {
  key: string;
  label: string | null;
  count: number;
  totals: Record<string, number>;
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

// ---- columns ------------------------------------------------------------------------------

const date = (s: string | null) => s ?? '';
const time = formatTime;

/** Today in the browser's zone (YYYY-MM-DD), for the overdue due dates. */
function today(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

/** Redmine's "overdue": open and the due date passed. */
const overdue = (i: IssueRow) => !i.status.closed && !!i.dueDate && i.dueDate < today();

/**
 * The marker of a row's colors (shell.css colors the row that has it, while the display setting is on):
 * closed, or the level of the priority (Redmine's tr.issue.closed / .priority-highest ...).
 */
function rowMarker(i: IssueRow, priorities: Map<number, string | undefined>): string {
  const classes = ['ttkt-row'];
  if (i.status.closed) classes.push('ttkt-row-closed');
  else {
    const level = priorityLevel(priorities.get(i.priority.id));
    if (level) classes.push(`ttkt-row-${level}`);
    if (overdue(i)) classes.push('ttkt-row-overdue');
  }
  return classes.join(' ');
}

const COLUMNS: Record<string, { label: string; cell: (i: IssueRow) => ReactNode }> = {
  project: { label: 'field.project', cell: (i) => <Link href={url(projectPath(i.project.identifier))}>{i.project.name}</Link> },
  tracker: { label: 'field.tracker', cell: (i) => i.tracker.name },
  parent: { label: 'field.parent', cell: (i) => (i.parentId ? <Link href={url(`/issues/${i.parentId}`)}>#{i.parentId}</Link> : '') },
  status: { label: 'field.status', cell: (i) => i.status.name },
  priority: { label: 'field.priority', cell: (i) => i.priority.name },
  subject: { label: 'field.subject', cell: (i) => <Link href={url(`/issues/${i.id}`)}>{i.subject}</Link> },
  author: { label: 'field.author', cell: (i) => i.author?.name ?? '' },
  assigned_to: { label: 'field.assignedTo', cell: (i) => i.assignedTo?.name ?? '' },
  updated_on: { label: 'field.updatedOn', cell: (i) => time(i.updatedOn) },
  category: { label: 'field.category', cell: (i) => i.category?.name ?? '' },
  fixed_version: { label: 'field.fixedVersion', cell: (i) => i.fixedVersion?.name ?? '' },
  start_date: { label: 'field.startDate', cell: (i) => date(i.startDate) },
  due_date: { label: 'field.dueDate', cell: (i) => (overdue(i) ? <span className="ttkt-overdue">{date(i.dueDate)}</span> : date(i.dueDate)) },
  estimated_hours: { label: 'field.estimatedHours', cell: (i) => (i.estimatedHours == null ? '' : i.estimatedHours.toFixed(2)) },
  done_ratio: { label: 'field.doneRatio', cell: (i) => (i.doneRatio == null ? '' : `${i.doneRatio}%`) },
  is_private: { label: 'field.private', cell: (i) => (i.isPrivate ? t('common.yes') : t('common.no')) },
  created_on: { label: 'field.createdOn', cell: (i) => time(i.createdOn) },
  closed_on: { label: 'field.closedOn', cell: (i) => time(i.closedOn) },
};

// ---- URL (Redmine's parameters, so that the page can be bookmarked and shared) -------------

interface State {
  queryId?: number;
  filters?: Filter[];
  sort: Sort[];
  page: number;
  perPage?: number;
  groupBy?: string | null;
  totals?: string[];
}

function toSearch(s: State): string {
  const p = new URLSearchParams();
  if (s.filters) {
    p.append('set_filter', '1');
    if (s.filters.length === 0) p.append('f[]', '');
    for (const f of s.filters) {
      p.append('f[]', f.field);
      p.append(`op[${f.field}]`, f.operator);
      for (const v of f.values) p.append(`v[${f.field}][]`, v);
    }
  } else if (s.queryId) {
    p.append('query_id', String(s.queryId));
  }
  if (s.sort.length) p.append('sort', s.sort.map((c) => (c.desc ? `${c.column}:desc` : c.column)).join(','));
  if (s.groupBy !== undefined) p.append('group_by', s.groupBy ?? '');
  if (s.totals !== undefined) {
    p.append('t[]', '');
    s.totals.forEach((x) => p.append('t[]', x));
  }
  if (s.page > 1) p.append('page', String(s.page));
  if (s.perPage) p.append('per_page', String(s.perPage));
  return p.toString();
}

/** /projects/{identifier}/issues or /issues */
function projectOfLocation(): string | null {
  const m = window.location.pathname.substring(boot.contextPath.length).match(/^\/projects\/([^/]+)\/issues\/?$/);
  return m ? decodeURIComponent(m[1]) : null;
}

/** The issue list (Redmine: /issues, /projects/{identifier}/issues). */
/** The issue list of the project (or all projects). */
function project0(key: string | null): string {
  return key ? `${projectPath(key)}/issues` : '/issues';
}

function IssuesPage() {
  const projectKey = projectOfLocation();
  const [data, setData] = useState<ListResponse | null>(null);
  const [options, setOptions] = useState<Options | null>(null);
  const [loading, setLoading] = useState(true);
  const [draft, setDraft] = useState<Filter[]>([]);
  const [flash, push] = useFlash();
  const [csvOpen, setCsvOpen] = useState(false);

  const load = (search: string) => {
    const p = new URLSearchParams(search);
    if (projectKey) p.set('project', projectKey);
    setLoading(true);
    api
      .get<ListResponse>(`/api/issues?${p.toString()}`)
      .then((r) => {
        setData(r);
        setDraft(r.query.filters);
      })
      .catch((e) => push('error', errorText(e)))
      .finally(() => setLoading(false));
  };

  useEffect(() => {
    load(window.location.search);
    api
      .get<Options>(`/api/issues/options${projectKey ? `?project=${encodeURIComponent(projectKey)}` : ''}`)
      .then((o) => {
        setCurrentOptions(o);
        setOptions(o);
      })
      .catch((e) => push('error', errorText(e)));
    const onPop = () => load(window.location.search);
    window.addEventListener('popstate', onPop);
    return () => window.removeEventListener('popstate', onPop);
  }, []);

  const go = (s: State) => {
    const search = toSearch(s);
    window.history.pushState(null, '', window.location.pathname + (search ? `?${search}` : ''));
    load(search);
  };

  /** the current list, changed by one setting (keeps the saved query unless the filters change) */
  const current = (change: Partial<State>): State => {
    const filtered = data?.query.id === undefined;
    return {
      queryId: data?.query.id,
      filters: filtered ? data?.query.filters : undefined,
      sort: data?.query.sort ?? [],
      page: 1,
      perPage: data && data.perPage !== data.perPageOptions[0] ? data.perPage : undefined,
      groupBy: filtered ? data?.query.groupBy ?? null : undefined,
      totals: filtered ? data?.query.totals : undefined,
      ...change,
    };
  };
  const [saving, setSaving] = useState<'new' | 'edit' | null>(null);
  // bulk operations (T-206): the selected issues, their context menu, a right-click menu, deleting
  const [selected, setSelected] = useState<Row[]>([]);
  const [menu, menuLoading, reloadMenu] = useContextMenu(selected.map((i) => i.id));
  const [popup, setPopup] = useState<{ x: number; y: number } | null>(null);
  const [deleting, setDeleting] = useState(false);
  useEffect(() => setSelected([]), [data]);
  const reloadList = () => load(window.location.search);
  const onAction = (id: string) => {
    if (!menu) return;
    runAction(
      id,
      menu,
      (message, ok) => {
        push(ok ? 'success' : 'error', message);
        if (ok) reloadList();
        else reloadMenu();
      },
      () => setDeleting(true),
    );
  };
  const listPath = project0(projectKey);

  const removeQuery = () => {
    if (!data?.query.id || !window.confirm(t('query.confirmDelete'))) return;
    api
      .del(`/api/queries/${data.query.id}`)
      .then(() => go({ sort: [], page: 1, filters: [{ field: 'status_id', operator: 'o', values: [''] }] }))
      .catch((e) => push('error', errorText(e)));
  };

  const columns = (data?.query.columns ?? []).filter((c) => COLUMNS[c]);
  const room = useRef<HTMLDivElement>(null);
  const columnWidths = useColumnWidths(['id', ...columns], room);
  const sorted = data?.query.sort[0];
  const totalText = (totals: Record<string, number>) =>
    Object.entries(totals)
      .map(([k, v]) => `${totalLabel(k, options)}: ${k.startsWith('cf_') && Number.isInteger(v) ? v : v.toFixed(2)}`)
      .join('  ');
  // group header rows (Redmine's "group" rows): the label, the count and the totals of the group
  const groupHeader = (g: Group) => (
    <Box variant="strong">
      {groupLabel(g, data?.query.groupBy ?? null)} <Box variant="small" display="inline">({g.count}) {totalText(g.totals)}</Box>
    </Box>
  );
  const headerColumn = columns.includes('subject') ? 'subject' : 'id';
  const priorityNames = new Map((options?.priorities ?? []).map((p) => [p.id, p.positionName]));
  const columnDefinitions: TableProps.ColumnDefinition<Row | GroupRow>[] = [
    {
      id: 'id',
      header: '#',
      cell: (i) =>
        'groupRow' in i ? (
          headerColumn === 'id' ? groupHeader(i.groupRow) : ''
        ) : (
          <span className={rowMarker(i, priorityNames)}>
            <Link href={url(`/issues/${i.id}`)}>{i.id}</Link>
          </span>
        ),
      sortingField: 'id',
      ...columnWidths.sizeOf('id'),
    },
    ...columns.map((c) => ({
      id: c,
      header: t(COLUMNS[c].label),
      cell: (i: Row | GroupRow) => ('groupRow' in i ? (c === headerColumn ? groupHeader(i.groupRow) : '') : COLUMNS[c].cell(i)),
      sortingField: c,
      ...columnWidths.sizeOf(c),
    })),
  ];
  const items: (Row | GroupRow)[] = [];
  let lastGroup: string | undefined;
  for (const i of data?.issues ?? []) {
    if (data?.query.groupBy && i.group !== lastGroup) {
      const g = data.groups.find((x) => x.key === i.group);
      if (g) items.push({ groupRow: g, id: -items.length - 1 });
      lastGroup = i.group;
    }
    items.push(i);
  }
  const pages = data ? Math.max(1, Math.ceil(data.total / data.perPage)) : 1;
  const project = data?.project;

  const breadcrumbs = project
    ? [
        { text: t('nav.projects'), href: '/projects' },
        { text: project.name, href: projectPath(project.identifier) },
        { text: t('nav.issues'), href: `${projectPath(project.identifier)}/issues` },
      ]
    : [{ text: t('nav.issues'), href: '/issues' }];

  const savedOptions: SelectProps.Option[] = [
    { value: '', label: t('issues.noSavedQuery') },
    ...(data?.savedQueries ?? []).map((q) => ({ value: String(q.id), label: q.name, tags: q.global ? [t('issues.global')] : undefined })),
  ];
  const selectedSaved = savedOptions.find((o) => o.value === String(data?.query.id ?? '')) ?? savedOptions[0];

  return (
    <Shell active={project ? '/projects' : '/issues'} flash={flash} breadcrumbs={breadcrumbs} contentType="table">
      <div ref={room} />
      <Table
        key={columnWidths.tableKey}
        variant="full-page"
        resizableColumns
        wrapLines
        onColumnWidthsChange={(e) => columnWidths.onChange(e.detail.widths)}
        selectionType="multi"
        selectedItems={selected}
        onSelectionChange={(e) => setSelected(e.detail.selectedItems.filter((i): i is Row => !('groupRow' in i)))}
        isItemDisabled={(i) => 'groupRow' in i}
        onRowContextMenu={(e) => {
          const item = e.detail.item;
          if ('groupRow' in item) return;
          e.preventDefault();
          if (!selected.some((s) => s.id === item.id)) setSelected([item]);
          setPopup({ x: e.detail.clientX, y: e.detail.clientY });
        }}
        ariaLabels={{
          selectionGroupLabel: t('bulk.selection'),
          allItemsSelectionLabel: () => t('bulk.selectAll'),
          itemSelectionLabel: (_s, i) => ('groupRow' in i ? '' : `#${i.id}`),
        }}
        loading={loading}
        loadingText={t('common.loading')}
        items={items}
        trackBy="id"
        columnDefinitions={columnDefinitions}
        sortingColumn={sorted ? { sortingField: sorted.column } : undefined}
        sortingDescending={sorted?.desc}
        onSortingChange={(e) => {
          const column = e.detail.sortingColumn.sortingField ?? 'id';
          const rest = (data?.query.sort ?? []).filter((s) => s.column !== column);
          go(current({ sort: [{ column, desc: e.detail.isDescending ?? false }, ...rest].slice(0, 3) }));
        }}
        header={
          <Header
            variant="awsui-h1-sticky"
            counter={data ? `(${data.total})` : undefined}
            description={
              data && (data.query.name || Object.keys(data.totals).length > 0)
                ? [data.query.name, Object.keys(data.totals).length ? `${t('query.totals')}: ${totalText(data.totals)}` : '']
                    .filter(Boolean)
                    .join(' — ')
                : undefined
            }
            actions={
              <SpaceBetween direction="horizontal" size="xs">
                <BulkActions menu={menu} loading={menuLoading} listPath={listPath} onItem={onAction} />
                {project && data?.canAddIssues && !boot.readOnly && (
                  <Button variant="primary" href={url(`${projectPath(project.identifier)}/issues/new`)}>
                    {t('issue.new')}
                  </Button>
                )}
                <Select
                  selectedOption={selectedSaved}
                  options={savedOptions}
                  ariaLabel={t('issues.savedQueries')}
                  onChange={(e) => {
                    const id = e.detail.selectedOption.value;
                    go({ queryId: id ? Number(id) : undefined, filters: id ? undefined : [{ field: 'status_id', operator: 'o', values: [''] }], sort: [], page: 1 });
                  }}
                />
                {data?.query.id && data.query.editable && (
                  <>
                    <Button onClick={() => setSaving('edit')}>{t('query.edit')}</Button>
                    <Button onClick={removeQuery}>{t('query.delete')}</Button>
                  </>
                )}
                {data?.canSaveQuery && !boot.readOnly && <Button onClick={() => setSaving('new')}>{t('query.saveAs')}</Button>}
                {data && <Button iconName="download" onClick={() => setCsvOpen(true)}>CSV</Button>}
                {data?.canImportIssues && !boot.readOnly && (
                  <Button iconName="upload" href={url(project ? `${projectPath(project.identifier)}/issues/imports/new` : '/issues/imports/new')}>
                    {t('import.button')}
                  </Button>
                )}
                {columnWidths.customized && <Button onClick={columnWidths.reset}>{t('issues.resetWidths')}</Button>}
                <Select
                  selectedOption={{ value: String(data?.perPage ?? 25), label: t('issues.perPage', { n: data?.perPage ?? 25 }) }}
                  options={(data?.perPageOptions ?? [25, 50, 100]).map((n) => ({ value: String(n), label: t('issues.perPage', { n }) }))}
                  ariaLabel={t('issues.perPageLabel')}
                  onChange={(e) => go(current({ perPage: Number(e.detail.selectedOption.value) }))}
                />
              </SpaceBetween>
            }
          >
            {t('nav.issues')}
          </Header>
        }
        filter={
          <FilterPanel
            draft={draft}
            setDraft={setDraft}
            options={options}
            inProject={!!projectKey}
            groupBy={data?.query.groupBy ?? null}
            totals={data?.query.totals ?? []}
            availableTotals={data?.availableTotals ?? []}
            onApply={(groupBy, totals) => go(current({ queryId: undefined, filters: draft, groupBy, totals }))}
            onClear={() => go({ sort: [], page: 1, filters: [{ field: 'status_id', operator: 'o', values: [''] }] })}
          />
        }
        pagination={
          <Pagination
            currentPageIndex={data?.page ?? 1}
            pagesCount={pages}
            onChange={(e) => go({ ...current({}), page: e.detail.currentPageIndex })}
            ariaLabels={{ nextPageLabel: t('issues.nextPage'), previousPageLabel: t('issues.previousPage'), pageLabel: (n) => String(n) }}
          />
        }
        empty={<Box textAlign="center" color="text-body-secondary">{t('issues.none')}</Box>}
      />
      {popup && (
        <ContextMenuPopup x={popup.x} y={popup.y} menu={menu} listPath={listPath} onItem={onAction} onClose={() => setPopup(null)} />
      )}
      {deleting && menu && (
        <DeleteIssuesModal
          menu={menu}
          onClose={() => setDeleting(false)}
          onDeleted={() => {
            setDeleting(false);
            push('success', t('bulk.deleted'));
            reloadList();
          }}
        />
      )}
      {saving && data && options && (
        <SaveQueryModal
          mode={saving}
          queryId={saving === 'edit' ? data.query.id : undefined}
          project={projectKey}
          state={{ filters: draft, sort: data.query.sort, groupBy: data.query.groupBy, totals: data.query.totals, columns: data.query.columns }}
          options={options}
          onClose={() => setSaving(null)}
          onSaved={(id) => {
            setSaving(null);
            push('success', t('query.saved'));
            go({ queryId: id, sort: [], page: 1 });
          }}
        />
      )}
      {data && (
        <CsvExportModal
          visible={csvOpen}
          onDismiss={() => setCsvOpen(false)}
          path="/api/issues/csv"
          params={(() => {
            const p = new URLSearchParams(window.location.search);
            if (projectKey) p.set('project', projectKey);
            return p;
          })()}
          columns={data.query.columns}
          blocks
        />
      )}
    </Shell>
  );
}

// ---- filter panel ---------------------------------------------------------------------------

function FilterPanel(props: {
  draft: Filter[];
  setDraft: (f: Filter[]) => void;
  options: Options | null;
  inProject: boolean;
  groupBy: string | null;
  totals: string[];
  availableTotals: string[];
  onApply: (groupBy: string | null, totals: string[]) => void;
  onClear: () => void;
}) {
  const { draft, setDraft, options } = props;
  const [groupBy, setGroupBy] = useState<string | null>(props.groupBy);
  const [totals, setTotals] = useState<string[]>(props.totals);
  useEffect(() => setGroupBy(props.groupBy), [props.groupBy]);
  useEffect(() => setTotals(props.totals), [props.totals.join(',')]);
  const groupOptions: SelectProps.Option[] = [
    { value: '', label: t('query.noGroup') },
    ...(options?.groupable ?? []).filter((g) => COLUMNS[g]).map((g) => ({ value: g, label: t(COLUMNS[g].label) })),
  ];
  const totalOptions = props.availableTotals.map((x) => ({ value: x, label: totalLabel(x, options) }));

  return (
    <ExpandableSection headerText={t('issues.filters', { n: draft.length })} defaultExpanded>
      <SpaceBetween size="s">
        <FilterRows draft={draft} setDraft={setDraft} options={options} inProject={props.inProject} />
        <SpaceBetween direction="horizontal" size="xs">
          <Select
            selectedOption={groupOptions.find((o) => o.value === (groupBy ?? '')) ?? groupOptions[0]}
            options={groupOptions}
            ariaLabel={t('query.groupBy')}
            onChange={(e) => setGroupBy(e.detail.selectedOption.value || null)}
          />
          <div style={{ minWidth: '14rem' }}>
            <Multiselect
              selectedOptions={totalOptions.filter((o) => totals.includes(o.value))}
              options={totalOptions}
              placeholder={t('query.totals')}
              ariaLabel={t('query.totals')}
              tokenLimit={2}
              onChange={(e) => setTotals(e.detail.selectedOptions.map((o) => o.value ?? ''))}
            />
          </div>
          <Button variant="primary" onClick={() => props.onApply(groupBy, totals)}>
            {t('issues.apply')}
          </Button>
          <Button onClick={props.onClear}>{t('issues.clear')}</Button>
        </SpaceBetween>
      </SpaceBetween>
    </ExpandableSection>
  );
}

// ---- groups, totals and the saved query form (T-205) ---------------------------------------

type GroupRow = { groupRow: Group; id: number };

function totalLabel(name: string, o: Options | null): string {
  if (name.startsWith('cf_')) return o?.customFields.find((c) => c.id === name)?.name ?? name;
  return t(`query.${name}`);
}

function groupLabel(g: Group, groupBy: string | null): string {
  if (g.label === null) return t('query.none');
  if (groupBy === 'is_private') return g.label === '1' ? t('common.yes') : t('common.no');
  if (groupBy === 'done_ratio') return `${g.label}%`;
  return g.label;
}

function SaveQueryModal(props: {
  mode: 'new' | 'edit';
  queryId?: number;
  project: string | null;
  state: { filters: Filter[]; sort: Sort[]; groupBy: string | null; totals: string[]; columns: string[] };
  options: Options;
  onClose: () => void;
  onSaved: (id: number) => void;
}) {
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [visibility, setVisibility] = useState('0');
  const [roleIds, setRoleIds] = useState<string[]>([]);
  const [forAll, setForAll] = useState(!props.project);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const [filters, setFilters] = useState<Filter[]>(props.state.filters);
  const [projectId, setProjectId] = useState<number | null>(null);

  useEffect(() => {
    if (props.mode !== 'edit' || !props.queryId) return;
    api
      .get<{ name: string; description: string | null; visibility: number; roleIds: number[]; projectId: number | null; filters: Filter[] }>(
        `/api/queries/${props.queryId}`,
      )
      .then((q) => {
        setName(q.name);
        setDescription(q.description ?? '');
        setVisibility(String(q.visibility));
        setRoleIds(q.roleIds.map(String));
        setForAll(q.projectId === null);
        setProjectId(q.projectId);
        setFilters(props.state.filters.length ? props.state.filters : q.filters);
      })
      .catch((e) => setError(e));
  }, []);

  const save = () => {
    setBusy(true);
    setError(null);
    const op: Record<string, string> = {};
    const v: Record<string, string[]> = {};
    filters.forEach((f) => {
      op[f.field] = f.operator;
      v[f.field] = f.values;
    });
    const body = {
      project: props.project,
      f: filters.map((f) => f.field),
      op,
      v,
      c: props.state.columns,
      t: props.state.totals,
      group_by: props.state.groupBy ?? '',
      sort: props.state.sort.map((s) => (s.desc ? `${s.column}:desc` : s.column)).join(','),
      query_is_for_all: forAll && (props.mode === 'new' ? !!props.project : projectId !== null) ? '1' : null,
      query: { name, description, visibility, role_ids: roleIds },
    };
    const req =
      props.mode === 'edit' && props.queryId
        ? api.put<{ id: number }>(`/api/queries/${props.queryId}`, body)
        : api.post<{ id: number }>('/api/queries', body);
    req
      .then((r) => props.onSaved(r.id))
      .catch((e) => {
        setError(e);
        setBusy(false);
      });
  };

  const roles = refs(props.options.roles);
  return (
    <Modal
      visible
      onDismiss={props.onClose}
      header={props.mode === 'edit' ? t('query.edit') : t('query.saveAs')}
      footer={
        <Box float="right">
          <SpaceBetween direction="horizontal" size="xs">
            <Button variant="link" onClick={props.onClose}>
              {t('common.cancel')}
            </Button>
            <Button variant="primary" loading={busy} onClick={save}>
              {t('query.save')}
            </Button>
          </SpaceBetween>
        </Box>
      }
    >
      <Form errorText={error instanceof ApiError && Object.keys(error.fields).length > 0 ? t('query.invalid') : error ? errorText(error) : null}>
        <SpaceBetween size="m">
          <FormField label={`${t('query.name')} *`} errorText={fieldError(error, 'name')}>
            <Input value={name} onChange={(e) => setName(e.detail.value)} />
          </FormField>
          <FormField label={t('field.description')} errorText={fieldError(error, 'description')}>
            <Input value={description} onChange={(e) => setDescription(e.detail.value)} />
          </FormField>
          {props.options.canPublish && (
            <FormField label={t('query.visibility')} errorText={fieldError(error, 'role_ids')}>
              <RadioGroup
                value={visibility}
                onChange={(e) => setVisibility(e.detail.value)}
                items={['0', '1', '2'].map((x) => ({ value: x, label: t(`query.visibility.${x}`) }))}
              />
              {visibility === '1' && (
                <Multiselect
                  selectedOptions={roles.filter((o) => roleIds.includes(o.value ?? ''))}
                  options={roles}
                  placeholder={t('issues.choose')}
                  onChange={(e) => setRoleIds(e.detail.selectedOptions.map((o) => o.value ?? ''))}
                />
              )}
            </FormField>
          )}
          {(props.mode === 'new' ? !!props.project : projectId !== null) && (
            <Checkbox checked={forAll} onChange={(e) => setForAll(e.detail.checked)}>
              {t('query.forAll')}
            </Checkbox>
          )}
        </SpaceBetween>
      </Form>
    </Modal>
  );
}

mount(<IssuesPage />);
