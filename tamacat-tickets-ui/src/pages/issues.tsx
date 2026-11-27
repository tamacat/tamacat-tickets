import { type ReactNode, useEffect, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import ExpandableSection from '@cloudscape-design/components/expandable-section';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Link from '@cloudscape-design/components/link';
import Multiselect from '@cloudscape-design/components/multiselect';
import Pagination from '@cloudscape-design/components/pagination';
import Select, { type SelectProps } from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Table, { type TableProps } from '@cloudscape-design/components/table';

import { api, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { mount } from '../lib/mount';
import { projectPath } from '../lib/projects';
import { Shell, useFlash } from '../shell/Shell';

interface Ref {
  id: number;
  name: string;
}

interface IssueRow {
  id: number;
  project: Ref & { identifier: string };
  tracker: Ref;
  status: Ref & { closed: boolean };
  priority: Ref;
  subject: string;
  isPrivate: boolean;
  assignedTo: Ref | null;
  author: Ref | null;
  fixedVersion: Ref | null;
  category: Ref | null;
  startDate: string | null;
  dueDate: string | null;
  doneRatio: number | null;
  estimatedHours: number | null;
  parentId: number | null;
  createdOn: string | null;
  updatedOn: string | null;
  closedOn: string | null;
}

interface Filter {
  field: string;
  operator: string;
  values: string[];
}

interface Sort {
  column: string;
  desc: boolean;
}

interface ListResponse {
  project?: { id: number; identifier: string; name: string };
  query: { id?: number; name?: string; filters: Filter[]; sort: Sort[]; columns: string[] };
  savedQueries: { id: number; name: string; global: boolean }[];
  total: number;
  page: number;
  perPage: number;
  perPageOptions: number[];
  issues: IssueRow[];
}

interface Options {
  statuses: (Ref & { closed: boolean })[];
  trackers: Ref[];
  priorities: Ref[];
  versions: Ref[];
  categories: Ref[];
  assignees: (Ref & { group: boolean })[];
}

// ---- filters (Redmine's operators by filter type) ------------------------------------------

type FieldType = 'status' | 'list' | 'list_optional' | 'text' | 'date' | 'date_past' | 'number';

const OPERATORS: Record<FieldType, string[]> = {
  status: ['o', '=', '!', 'c', '*'],
  list: ['=', '!'],
  list_optional: ['=', '!', '!*', '*'],
  text: ['~', '*~', '!~', '^', '$', '!*', '*'],
  date: ['=', '>=', '<=', '><', '<t+', '>t+', '><t+', 't+', 'nd', 't', 'ld', 'nw', 'w', 'lw', 'l2w', 'nm', 'm', 'lm', 'y',
    '>t-', '<t-', '><t-', 't-', '!*', '*'],
  date_past: ['=', '>=', '<=', '><', '>t-', '<t-', '><t-', 't-', 't', 'ld', 'w', 'lw', 'l2w', 'm', 'lm', 'y', '!*', '*'],
  number: ['=', '>=', '<=', '><', '!*', '*'],
};

/** operators without a value */
const NO_VALUE = new Set(['o', 'c', '*', '!*', 't', 'ld', 'nd', 'w', 'lw', 'l2w', 'nw', 'm', 'lm', 'nm', 'y']);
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

const FIELDS: FieldDef[] = [
  { id: 'status_id', type: 'status', label: 'field.status', options: (o) => refs(o.statuses) },
  { id: 'tracker_id', type: 'list', label: 'field.tracker', options: (o) => refs(o.trackers) },
  { id: 'priority_id', type: 'list', label: 'field.priority', options: (o) => refs(o.priorities) },
  { id: 'author_id', type: 'list', label: 'field.author', options: (o) => users(o, false) },
  { id: 'assigned_to_id', type: 'list_optional', label: 'field.assignedTo', options: (o) => users(o, true) },
  { id: 'fixed_version_id', type: 'list_optional', label: 'field.fixedVersion', options: (o) => refs(o.versions), projectOnly: true },
  { id: 'category_id', type: 'list_optional', label: 'field.category', options: (o) => refs(o.categories), projectOnly: true },
  { id: 'subject', type: 'text', label: 'field.subject' },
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
];

const fieldDef = (id: string) => FIELDS.find((f) => f.id === id);

// ---- columns ------------------------------------------------------------------------------

const date = (s: string | null) => s ?? '';
const time = (s: string | null) => (s ? new Date(s).toLocaleString(boot.locale) : '');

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
function IssuesPage() {
  const projectKey = projectOfLocation();
  const [data, setData] = useState<ListResponse | null>(null);
  const [options, setOptions] = useState<Options | null>(null);
  const [loading, setLoading] = useState(true);
  const [draft, setDraft] = useState<Filter[]>([]);
  const [flash, push] = useFlash();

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
      .then(setOptions)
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
      ...change,
    };
  };

  const columns = (data?.query.columns ?? []).filter((c) => COLUMNS[c]);
  const sorted = data?.query.sort[0];
  const columnDefinitions: TableProps.ColumnDefinition<IssueRow>[] = [
    { id: 'id', header: '#', cell: (i) => <Link href={url(`/issues/${i.id}`)}>{i.id}</Link>, sortingField: 'id' },
    ...columns.map((c) => ({ id: c, header: t(COLUMNS[c].label), cell: COLUMNS[c].cell, sortingField: c })),
  ];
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
        loading={loading}
        loadingText={t('common.loading')}
        items={data?.issues ?? []}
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
            description={data?.query.name}
            actions={
              <SpaceBetween direction="horizontal" size="xs">
                <Select
                  selectedOption={selectedSaved}
                  options={savedOptions}
                  ariaLabel={t('issues.savedQueries')}
                  onChange={(e) => {
                    const id = e.detail.selectedOption.value;
                    go({ queryId: id ? Number(id) : undefined, filters: id ? undefined : [{ field: 'status_id', operator: 'o', values: [''] }], sort: [], page: 1 });
                  }}
                />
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
            onApply={() => go(current({ queryId: undefined, filters: draft }))}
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
    </Shell>
  );
}

// ---- filter panel ---------------------------------------------------------------------------

function FilterPanel(props: {
  draft: Filter[];
  setDraft: (f: Filter[]) => void;
  options: Options | null;
  inProject: boolean;
  onApply: () => void;
  onClear: () => void;
}) {
  const { draft, setDraft, options } = props;
  const available = FIELDS.filter((f) => (props.inProject || !f.projectOnly) && !draft.some((d) => d.field === f.id));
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
                <span style={{ display: 'inline-block', minWidth: '10rem' }}>{def ? t(def.label) : f.field}</span>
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
            options={available.map((f) => ({ value: f.id, label: t(f.label) }))}
            onChange={(e) => {
              const def = fieldDef(e.detail.selectedOption.value ?? '');
              if (!def) return;
              const op = OPERATORS[def.type][0];
              setDraft([...draft, { field: def.id, operator: op, values: NO_VALUE.has(op) ? [''] : [] }]);
            }}
          />
          <Button variant="primary" onClick={props.onApply}>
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
  if (def?.options && (f.operator === '=' || f.operator === '!')) {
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

mount(<IssuesPage />);
