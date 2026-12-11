import { type ReactNode, useEffect, useState } from 'react';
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
import { formatTime, type IssueRow, type Ref } from '../lib/issues';
import { projectPath } from '../lib/projects';
import { BulkActions, ContextMenuPopup, DeleteIssuesModal, runAction, useContextMenu } from '../lib/bulk';
import { CsvExportModal } from '../lib/csv';
import { Shell, useFlash } from '../shell/Shell';

interface Filter {
  field: string;
  operator: string;
  values: string[];
}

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

interface CustomFieldFilter {
  id: string;
  name: string;
  type: string;
  format: string;
  values: { id: string; name: string }[];
}

interface Options {
  statuses: (Ref & { closed: boolean })[];
  trackers: Ref[];
  priorities: Ref[];
  versions: Ref[];
  categories: Ref[];
  assignees: (Ref & { group: boolean })[];
  customFields: CustomFieldFilter[];
  groups: Ref[];
  roles: Ref[];
  projects: Ref[];
  groupable: string[];
  canPublish: boolean;
}

// ---- filters (Redmine's operators by filter type) ------------------------------------------

type FieldType =
  | 'status'
  | 'list'
  | 'list_history'
  | 'list_optional'
  | 'list_optional_history'
  | 'text'
  | 'string'
  | 'date'
  | 'date_past'
  | 'number'
  | 'relation'
  | 'tree'
  | 'search';

const OPERATORS: Record<FieldType, string[]> = {
  status: ['o', '=', '!', 'ev', '!ev', 'cf', 'c', '*'],
  list: ['=', '!'],
  list_history: ['=', '!', 'ev', '!ev', 'cf'],
  list_optional: ['=', '!', '!*', '*'],
  list_optional_history: ['=', '!', 'ev', '!ev', 'cf', '!*', '*'],
  string: ['~', '*~', '=', '!~', '!', '^', '$', '!*', '*'],
  relation: ['=', '!', '=p', '=!p', '!p', '*o', '!o', '!*', '*'],
  tree: ['=', '~', '!*', '*'],
  text: ['~', '*~', '!~', '^', '$', '!*', '*'],
  date: ['=', '>=', '<=', '><', '<t+', '>t+', '><t+', 't+', 'nd', 't', 'ld', 'nw', 'w', 'lw', 'l2w', 'nm', 'm', 'lm', 'y',
    '>t-', '<t-', '><t-', 't-', '!*', '*'],
  date_past: ['=', '>=', '<=', '><', '>t-', '<t-', '><t-', 't-', 't', 'ld', 'w', 'lw', 'l2w', 'm', 'lm', 'y', '!*', '*'],
  number: ['=', '>=', '<=', '><', '!*', '*'],
  search: ['~', '*~', '!~'],
};

/** operators without a value */
const NO_VALUE = new Set(['o', 'c', '*', '!*', 't', 'ld', 'nd', 'w', 'lw', 'l2w', 'nw', 'm', 'lm', 'nm', 'y', '*o', '!o']);
/** operators with a number of days */
const DAYS = new Set(['>t-', '<t-', '><t-', 't-', '<t+', '>t+', '><t+', 't+']);

interface FieldDef {
  id: string;
  type: FieldType;
  label: string;
  options?: (o: Options) => SelectProps.Option[];
  projectOnly?: boolean;
}

const me = (): SelectProps.Option => ({ value: 'me', label: t('issues.me') });
const refs = (list: Ref[]): SelectProps.Option[] => list.map((r) => ({ value: String(r.id), label: r.name }));
const users = (o: Options, groups: boolean) => [me(), ...refs(o.assignees.filter((a) => groups || !a.group))];

const RELATIONS = ['relates', 'duplicates', 'duplicated', 'blocks', 'blocked', 'precedes', 'follows', 'copied_to', 'copied_from'];

const FIELDS: FieldDef[] = [
  { id: 'status_id', type: 'status', label: 'field.status', options: (o) => refs(o.statuses) },
  { id: 'tracker_id', type: 'list_history', label: 'field.tracker', options: (o) => refs(o.trackers) },
  { id: 'priority_id', type: 'list_history', label: 'field.priority', options: (o) => refs(o.priorities) },
  { id: 'author_id', type: 'list', label: 'field.author', options: (o) => users(o, false) },
  { id: 'author.group', type: 'list', label: 'filter.authorGroup', options: (o) => refs(o.groups) },
  { id: 'author.role', type: 'list', label: 'filter.authorRole', options: (o) => refs(o.roles) },
  { id: 'assigned_to_id', type: 'list_optional_history', label: 'field.assignedTo', options: (o) => users(o, true) },
  { id: 'member_of_group', type: 'list_optional', label: 'filter.memberOfGroup', options: (o) => refs(o.groups) },
  { id: 'assigned_to_role', type: 'list_optional', label: 'filter.assignedToRole', options: (o) => refs(o.roles) },
  { id: 'fixed_version_id', type: 'list_optional_history', label: 'field.fixedVersion', options: (o) => refs(o.versions), projectOnly: true },
  { id: 'fixed_version.due_date', type: 'date', label: 'filter.versionDueDate' },
  { id: 'fixed_version.status', type: 'list', label: 'filter.versionStatus', options: () =>
    ['open', 'locked', 'closed'].map((s) => ({ value: s, label: t(`version.status.${s}`) })) },
  { id: 'category_id', type: 'list_optional_history', label: 'field.category', options: (o) => refs(o.categories), projectOnly: true },
  { id: 'subject', type: 'text', label: 'field.subject' },
  { id: 'description', type: 'text', label: 'field.description' },
  { id: 'notes', type: 'text', label: 'filter.notes' },
  { id: 'attachment', type: 'text', label: 'filter.attachment' },
  { id: 'attachment_description', type: 'text', label: 'filter.attachmentDescription' },
  { id: 'any_searchable', type: 'search', label: 'filter.anySearchable' },
  { id: 'last_updated_by', type: 'list', label: 'filter.lastUpdatedBy', options: (o) => users(o, false) },
  { id: 'project.status', type: 'list', label: 'field.projectStatus', options: () => [
    { value: '1', label: t('project.active') },
    { value: '5', label: t('project.closed') },
  ] },
  { id: 'watcher_id', type: 'list', label: 'field.watcher', options: () => [me()] },
  { id: 'updated_by', type: 'list', label: 'field.updatedBy', options: (o) => users(o, false) },
  { id: 'is_private', type: 'list', label: 'field.private', options: () => [
    { value: '1', label: t('common.yes') },
    { value: '0', label: t('common.no') },
  ] },
  { id: 'start_date', type: 'date', label: 'field.startDate' },
  { id: 'due_date', type: 'date', label: 'field.dueDate' },
  { id: 'created_on', type: 'date_past', label: 'field.createdOn' },
  { id: 'updated_on', type: 'date_past', label: 'field.updatedOn' },
  { id: 'closed_on', type: 'date_past', label: 'field.closedOn' },
  { id: 'done_ratio', type: 'number', label: 'field.doneRatio' },
  { id: 'estimated_hours', type: 'number', label: 'field.estimatedHours' },
  { id: 'spent_time', type: 'number', label: 'filter.spentTime' },
  ...RELATIONS.map((r): FieldDef => ({ id: r, type: 'relation', label: `filter.${r}` })),
  { id: 'parent_id', type: 'tree', label: 'filter.parent' },
  { id: 'child_id', type: 'tree', label: 'filter.child' },
  { id: 'issue_id', type: 'number', label: 'filter.issue' },
];

/** The custom field filters of the options, as field definitions (their names are not message keys). */
function customFields(o: Options | null): FieldDef[] {
  return (o?.customFields ?? []).map((cf) => ({
    id: cf.id,
    type: cf.type === 'integer' || cf.type === 'float' ? 'number' : cf.type === 'list_optional' ? 'list_optional' : (cf.type as FieldType),
    label: cf.name,
    options: cf.values.length ? () => cf.values.map((v) => ({ value: v.id, label: v.name })) : undefined,
  }));
}

let currentOptions: Options | null = null;
const fieldDef = (id: string) => FIELDS.find((f) => f.id === id) ?? customFields(currentOptions).find((f) => f.id === id);
/** A field's label: a message key, or a custom field's own name. */
const fieldLabel = (f: FieldDef) => (f.id.startsWith('cf_') ? f.label : t(f.label));

// ---- columns ------------------------------------------------------------------------------

const date = (s: string | null) => s ?? '';
const time = formatTime;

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
  due_date: { label: 'field.dueDate', cell: (i) => date(i.dueDate) },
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
        currentOptions = o;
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
  const columnDefinitions: TableProps.ColumnDefinition<Row | GroupRow>[] = [
    {
      id: 'id',
      header: '#',
      cell: (i) => ('groupRow' in i ? (headerColumn === 'id' ? groupHeader(i.groupRow) : '') : <Link href={url(`/issues/${i.id}`)}>{i.id}</Link>),
      sortingField: 'id',
    },
    ...columns.map((c) => ({
      id: c,
      header: t(COLUMNS[c].label),
      cell: (i: Row | GroupRow) => ('groupRow' in i ? (c === headerColumn ? groupHeader(i.groupRow) : '') : COLUMNS[c].cell(i)),
      sortingField: c,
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
      <Table
        variant="full-page"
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
  const available = [...FIELDS, ...customFields(options)].filter(
    (f) => (props.inProject || !f.projectOnly) && !draft.some((d) => d.field === f.id),
  );
  const groupOptions: SelectProps.Option[] = [
    { value: '', label: t('query.noGroup') },
    ...(options?.groupable ?? []).filter((g) => COLUMNS[g]).map((g) => ({ value: g, label: t(COLUMNS[g].label) })),
  ];
  const totalOptions = props.availableTotals.map((x) => ({ value: x, label: totalLabel(x, options) }));
  const update = (i: number, f: Partial<Filter>) => setDraft(draft.map((d, j) => (j === i ? { ...d, ...f } : d)));

  return (
    <ExpandableSection headerText={t('issues.filters', { n: draft.length })} defaultExpanded>
      <SpaceBetween size="s">
        {draft.map((f, i) => {
          const def = fieldDef(f.field);
          const ops = def ? OPERATORS[def.type] : [f.operator];
          return (
            <SpaceBetween key={f.field} direction="horizontal" size="xs" alignItems="center">
              <Box variant="awsui-key-label">
                <span style={{ display: 'inline-block', minWidth: '10rem' }}>{def ? fieldLabel(def) : f.field}</span>
              </Box>
              <Select
                selectedOption={{ value: f.operator, label: t(`op.${f.operator}`) }}
                options={ops.map((o) => ({ value: o, label: t(`op.${o}`) }))}
                ariaLabel={t('issues.operator')}
                onChange={(e) => {
                  const op = e.detail.selectedOption.value ?? '=';
                  update(i, { operator: op, values: NO_VALUE.has(op) ? [''] : f.values.filter((v) => v !== '') });
                }}
              />
              <Values filter={f} def={def} options={options} onChange={(values) => update(i, { values })} />
              <Button
                variant="icon"
                iconName="close"
                ariaLabel={t('issues.removeFilter')}
                onClick={() => setDraft(draft.filter((_, j) => j !== i))}
              />
            </SpaceBetween>
          );
        })}
        <SpaceBetween direction="horizontal" size="xs">
          <Select
            selectedOption={null}
            placeholder={t('issues.addFilter')}
            options={available.map((f) => ({ value: f.id, label: fieldLabel(f) }))}
            onChange={(e) => {
              const def = fieldDef(e.detail.selectedOption.value ?? '');
              if (!def) return;
              const op = OPERATORS[def.type][0];
              setDraft([...draft, { field: def.id, operator: op, values: NO_VALUE.has(op) ? [''] : [] }]);
            }}
          />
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

function Values(props: { filter: Filter; def?: FieldDef; options: Options | null; onChange: (v: string[]) => void }) {
  const { filter: f, def, options, onChange } = props;
  if (NO_VALUE.has(f.operator)) return null;
  if (def?.type === 'relation' && ['=p', '=!p', '!p'].includes(f.operator)) {
    const projects = refs(options?.projects ?? []);
    return (
      <div style={{ minWidth: '16rem' }}>
        <Select
          selectedOption={projects.find((o) => o.value === f.values[0]) ?? null}
          options={projects}
          placeholder={t('issues.choose')}
          onChange={(e) => onChange([e.detail.selectedOption.value ?? ''])}
        />
      </div>
    );
  }
  if (def?.options && (f.operator === '=' || f.operator === '!' || f.operator === 'ev' || f.operator === '!ev' || f.operator === 'cf')) {
    const all = options ? def.options(options) : [];
    return (
      <div style={{ minWidth: '16rem' }}>
        <Multiselect
          selectedOptions={all.filter((o) => f.values.includes(o.value ?? ''))}
          options={all}
          placeholder={t('issues.choose')}
          statusType={options ? 'finished' : 'loading'}
          tokenLimit={3}
          onChange={(e) => onChange(e.detail.selectedOptions.map((o) => o.value ?? ''))}
        />
      </div>
    );
  }
  const between = f.operator === '><';
  const days = DAYS.has(f.operator);
  const isDate = !days && (def?.type === 'date' || def?.type === 'date_past');
  const input = (i: number) => (
    <Input
      key={i}
      value={f.values[i] ?? ''}
      type={days || def?.type === 'number' ? 'number' : 'text'}
      placeholder={isDate ? 'YYYY-MM-DD' : undefined}
      ariaLabel={t('issues.value')}
      onChange={(e) => {
        const v = [...f.values];
        v[i] = e.detail.value;
        onChange(v);
      }}
    />
  );
  return (
    <SpaceBetween direction="horizontal" size="xs" alignItems="center">
      {input(0)}
      {between && input(1)}
      {days && <Box>{t('issues.days')}</Box>}
    </SpaceBetween>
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
