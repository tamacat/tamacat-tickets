import { useEffect, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import ColumnLayout from '@cloudscape-design/components/column-layout';
import Container from '@cloudscape-design/components/container';
import DatePicker from '@cloudscape-design/components/date-picker';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Link from '@cloudscape-design/components/link';
import Multiselect from '@cloudscape-design/components/multiselect';
import Pagination from '@cloudscape-design/components/pagination';
import Select, { type SelectProps } from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import Table from '@cloudscape-design/components/table';

import { api, ApiError, errorText, fieldError } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { issuePath } from '../lib/issues';
import { mount } from '../lib/mount';
import { projectPath } from '../lib/projects';
import { CsvExportModal } from '../lib/csv';
import { Shell, useFlash } from '../shell/Shell';

interface Ref {
  id: number;
  name: string;
}

interface ProjectRef {
  id: number;
  identifier: string;
  name: string;
}

interface Entry {
  id: number;
  project: ProjectRef;
  issue: { id: number; subject: string | null; tracker: string | null } | null;
  user: Ref;
  author: Ref | null;
  activity: Ref;
  hours: number;
  hoursText: string;
  comments: string | null;
  spentOn: string;
  createdOn: string | null;
  editable: boolean;
}

interface ListData {
  project?: ProjectRef;
  query: { filters: { field: string; operator: string; values: string[] }[]; sort: { column: string; desc: boolean }[]; columns: string[] };
  total: number;
  totalHoursText: string;
  page: number;
  perPage: number;
  canLog: boolean;
  canImport?: boolean;
  activities: Ref[];
  entries: Entry[];
}

// ---- routes: Redmine's /time_entries, /projects/{id}/time_entries[/new|/report], /issues/{id}/time_entries/new, /time_entries/{id}/edit

function route(): { view: string; project: string | null; issueId: number | null; id: number | null } {
  const path = window.location.pathname.substring(boot.contextPath.length);
  let m = path.match(/^\/projects\/([^/]+)\/time_entries(?:\/(new|report))?\/?$/);
  if (m) return { view: m[2] ?? 'list', project: decodeURIComponent(m[1]), issueId: null, id: null };
  m = path.match(/^\/issues\/(\d+)\/time_entries\/new$/);
  if (m) return { view: 'new', project: null, issueId: Number(m[1]), id: null };
  m = path.match(/^\/time_entries\/(\d+)\/edit$/);
  if (m) return { view: 'edit', project: null, issueId: null, id: Number(m[1]) };
  m = path.match(/^\/time_entries\/(new|report)$/);
  if (m) return { view: m[1], project: null, issueId: null, id: null };
  return { view: 'list', project: null, issueId: null, id: null };
}

const r = route();
const base = r.project ? `${projectPath(r.project)}/time_entries` : '/time_entries';

function go(path: string): void {
  window.location.href = url(path);
}

function breadcrumbs(project: ProjectRef | undefined | null, extra: { text: string; href: string }[] = []) {
  return [
    ...(project ? [{ text: t('nav.projects'), href: '/projects' }, { text: project.name, href: projectPath(project.identifier) }] : []),
    { text: t('timelog.title'), href: project ? `${projectPath(project.identifier)}/time_entries` : '/time_entries' },
    ...extra,
  ];
}

function Loading() {
  return (
    <Box textAlign="center" padding="xxl">
      <Spinner size="large" />
    </Box>
  );
}

/** The query string of the current filters (Redmine's parameter names). */
function params(): URLSearchParams {
  return new URLSearchParams(window.location.search);
}

// ---- list -------------------------------------------------------------------------------------------

function ListPage() {
  const q = params();
  const [data, setData] = useState<ListData | null>(null);
  const [csvOpen, setCsvOpen] = useState(false);
  const [flash, push] = useFlash();
  const [from, setFrom] = useState(q.get('from') ?? '');
  const [to, setTo] = useState(q.get('to') ?? '');
  const [userId, setUserId] = useState(q.get('user_id') ?? '');
  const [activity, setActivity] = useState(q.get('activity_id') ?? '');

  const load = () => {
    const p = new URLSearchParams(window.location.search);
    if (r.project) p.set('project', r.project);
    api
      .get<ListData>(`/api/time_entries?${p.toString()}`)
      .then(setData)
      .catch((e) => push('error', errorText(e)));
  };
  useEffect(load, []);

  const apply = (extra: Record<string, string> = {}) => {
    const p = new URLSearchParams();
    if (from) p.set('from', from);
    if (to) p.set('to', to);
    if (userId) p.set('user_id', userId);
    if (activity) p.set('activity_id', activity);
    const issue = q.get('issue_id');
    if (issue) p.set('issue_id', issue);
    const sort = q.get('sort');
    if (sort) p.set('sort', sort);
    Object.entries(extra).forEach(([k, v]) => p.set(k, v));
    go(`${base}?${p.toString()}`);
  };

  const remove = (e: Entry) => {
    if (!window.confirm(t('timelog.confirmDelete'))) return;
    api
      .del(`/api/time_entries/${e.id}`)
      .then(load)
      .catch((x) => push('error', errorText(x)));
  };

  const sort = data?.query.sort[0];
  const userOptions: SelectProps.Option[] = [
    { value: '', label: t('timelog.allUsers') },
    { value: 'me', label: t('timelog.me') },
  ];
  const activityOptions: SelectProps.Option[] = [
    { value: '', label: t('timelog.allActivities') },
    ...(data?.activities ?? []).map((a) => ({ value: String(a.id), label: a.name })),
  ];
  const sortable = (col: string) => ({ sortingField: col });

  return (
    <Shell active="/projects" flash={flash} contentType="table" breadcrumbs={breadcrumbs(data?.project)}>
      {!data ? (
        <Loading />
      ) : (
        <SpaceBetween size="l">
          <Container
            header={
              <Header
                variant="h1"
                actions={
                  <SpaceBetween direction="horizontal" size="xs">
                    <Button onClick={() => go(`${base}/report${window.location.search}`)}>{t('timelog.report')}</Button>
                    <Button iconName="download" onClick={() => setCsvOpen(true)}>CSV</Button>
                    {data.canImport && !boot.readOnly && (
                      <Button
                        iconName="upload"
                        href={url(`/time_entries/imports/new${data.project ? `?project_id=${encodeURIComponent(data.project.identifier)}` : ''}`)}
                      >
                        {t('import.button')}
                      </Button>
                    )}
                    {data.canLog && (
                      <Button variant="primary" onClick={() => go(`${base}/new`)}>
                        {t('timelog.log')}
                      </Button>
                    )}
                  </SpaceBetween>
                }
              >
                {t('timelog.title')}
              </Header>
            }
          >
            <ColumnLayout columns={4}>
              <FormField label={t('timelog.from')}>
                <DatePicker value={from} onChange={(e) => setFrom(e.detail.value)} placeholder="YYYY/MM/DD" />
              </FormField>
              <FormField label={t('timelog.to')}>
                <DatePicker value={to} onChange={(e) => setTo(e.detail.value)} placeholder="YYYY/MM/DD" />
              </FormField>
              <FormField label={t('field.user')}>
                <Select
                  selectedOption={userOptions.find((o) => o.value === userId) ?? userOptions[0]}
                  options={userOptions}
                  onChange={(e) => setUserId(e.detail.selectedOption.value ?? '')}
                />
              </FormField>
              <FormField label={t('timelog.activity')}>
                <Select
                  selectedOption={activityOptions.find((o) => o.value === activity) ?? activityOptions[0]}
                  options={activityOptions}
                  onChange={(e) => setActivity(e.detail.selectedOption.value ?? '')}
                />
              </FormField>
            </ColumnLayout>
            <Box margin={{ top: 's' }}>
              <SpaceBetween direction="horizontal" size="xs">
                <Button onClick={() => apply()}>{t('common.apply')}</Button>
                <Button variant="link" onClick={() => go(base)}>
                  {t('common.clear')}
                </Button>
              </SpaceBetween>
            </Box>
          </Container>
          <Table
            header={
              <Header counter={`(${data.total})`} description={t('timelog.totalHours', { hours: data.totalHoursText })}>
                {t('timelog.entries')}
              </Header>
            }
            items={data.entries}
            trackBy="id"
            sortingColumn={sort ? { sortingField: sort.column } : undefined}
            sortingDescending={sort?.desc}
            onSortingChange={(e) =>
              apply({ sort: `${e.detail.sortingColumn.sortingField}${e.detail.isDescending ? ':desc' : ''}`, page: '1' })
            }
            empty={<Box color="text-body-secondary">{t('timelog.noEntries')}</Box>}
            columnDefinitions={[
              ...(data.project
                ? []
                : [
                    {
                      id: 'project',
                      header: t('field.project'),
                      ...sortable('project'),
                      cell: (e: Entry) => <Link href={url(projectPath(e.project.identifier))}>{e.project.name}</Link>,
                    },
                  ]),
              { id: 'spent_on', header: t('timelog.date'), ...sortable('spent_on'), cell: (e: Entry) => e.spentOn },
              { id: 'user', header: t('field.user'), ...sortable('user'), cell: (e: Entry) => e.user.name },
              { id: 'activity', header: t('timelog.activity'), ...sortable('activity'), cell: (e: Entry) => e.activity.name },
              {
                id: 'issue',
                header: t('timelog.issue'),
                ...sortable('issue'),
                cell: (e: Entry) =>
                  e.issue ? (
                    <Link href={url(issuePath(e.issue.id))}>
                      {e.issue.tracker ? `${e.issue.tracker} #${e.issue.id}` : `#${e.issue.id}`}
                      {e.issue.subject ? `: ${e.issue.subject}` : ''}
                    </Link>
                  ) : (
                    ''
                  ),
              },
              { id: 'comments', header: t('timelog.comments'), cell: (e: Entry) => e.comments ?? '' },
              { id: 'hours', header: t('timelog.hours'), ...sortable('hours'), cell: (e: Entry) => e.hoursText },
              {
                id: 'actions',
                header: '',
                cell: (e: Entry) =>
                  e.editable ? (
                    <SpaceBetween direction="horizontal" size="xs">
                      <Link href={url(`/time_entries/${e.id}/edit`)}>{t('common.edit')}</Link>
                      <Link onFollow={() => remove(e)}>{t('common.delete')}</Link>
                    </SpaceBetween>
                  ) : null,
              },
            ]}
            pagination={
              data.total > data.perPage ? (
                <Pagination
                  currentPageIndex={data.page}
                  pagesCount={Math.ceil(data.total / data.perPage)}
                  onChange={(e) => {
                    const p = new URLSearchParams(window.location.search);
                    p.set('page', String(e.detail.currentPageIndex));
                    go(`${base}?${p.toString()}`);
                  }}
                />
              ) : undefined
            }
          />
        </SpaceBetween>
      )}
      {data && (
        <CsvExportModal
          visible={csvOpen}
          onDismiss={() => setCsvOpen(false)}
          path="/api/time_entries/csv"
          params={(() => {
            const p = new URLSearchParams(window.location.search);
            if (r.project) p.set('project', r.project);
            return p;
          })()}
          columns={data.query.columns}
        />
      )}
    </Shell>
  );
}

// ---- form -------------------------------------------------------------------------------------------

interface FormData {
  project?: ProjectRef;
  issue?: { id: number; subject: string; tracker: string };
  timeEntry?: Entry;
  activities: Ref[];
  defaultActivityId: number | null;
  users: Ref[];
  otherUsers: boolean;
  customFields: { id: number; name: string; format: string; required: boolean; possibleValues: string[]; defaultValue: string | null }[];
  projects: ProjectRef[];
  today: string;
}

function EntryForm() {
  const [data, setData] = useState<FormData | null>(null);
  const [project, setProject] = useState<string>(r.project ?? '');
  const [issueId, setIssueId] = useState(r.issueId ? String(r.issueId) : '');
  const [spentOn, setSpentOn] = useState('');
  const [hours, setHours] = useState('');
  const [activityId, setActivityId] = useState('');
  const [userId, setUserId] = useState('');
  const [comments, setComments] = useState('');
  const [custom, setCustom] = useState<Record<string, string>>({});
  const [error, setError] = useState<unknown>(null);
  const [saving, setSaving] = useState(false);
  const [flash, push] = useFlash();

  const load = (projectKey: string, init: boolean) => {
    const p = new URLSearchParams();
    if (r.id) p.set('id', String(r.id));
    else if (r.issueId) p.set('issue_id', String(r.issueId));
    else if (projectKey) p.set('project', projectKey);
    api
      .get<FormData>(`/api/time_entries/form?${p.toString()}`)
      .then((d) => {
        setData(d);
        if (init) {
          const e = d.timeEntry;
          setSpentOn(e ? e.spentOn : d.today);
          setHours(e ? String(e.hours) : '');
          setComments(e?.comments ?? '');
          setUserId(e ? String(e.user.id) : String(boot.user?.id ?? ''));
          if (e?.issue) setIssueId(String(e.issue.id));
          if (d.project) setProject(d.project.identifier);
          const c: Record<string, string> = {};
          d.customFields.forEach((f) => (c[String(f.id)] = f.defaultValue ?? ''));
          setCustom(c);
        }
        setActivityId(init && d.timeEntry ? String(d.timeEntry.activity.id) : d.defaultActivityId ? String(d.defaultActivityId) : '');
      })
      .catch((e) => push('error', errorText(e)));
  };
  useEffect(() => load(project, true), []);

  const save = () => {
    setSaving(true);
    setError(null);
    const entry: Record<string, unknown> = { issue_id: issueId, spent_on: spentOn, hours, activity_id: activityId, comments };
    if (data?.otherUsers) entry.user_id = userId;
    if (Object.keys(custom).length > 0) entry.custom_field_values = custom;
    if (!r.issueId && !r.id) entry.project_id = project;
    const req = r.id
      ? api.put(`/api/time_entries/${r.id}`, { time_entry: entry })
      : api.post('/api/time_entries', { project: r.issueId ? null : project || null, time_entry: entry });
    req
      .then(() => go(data?.project || project ? `${projectPath(data?.project?.identifier ?? project)}/time_entries` : '/time_entries'))
      .catch((e) => {
        setError(e);
        setSaving(false);
      });
  };

  const opts = (list: Ref[]): SelectProps.Option[] => list.map((x) => ({ value: String(x.id), label: x.name }));
  const projectOptions: SelectProps.Option[] = (data?.projects ?? []).map((p) => ({ value: p.identifier, label: p.name }));
  const title = r.id ? t('timelog.edit') : t('timelog.log');
  return (
    <Shell active="/projects" flash={flash} contentType="form" breadcrumbs={breadcrumbs(data?.project, [{ text: title, href: '#' }])}>
      {!data ? (
        <Loading />
      ) : (
        <Form
          header={<Header variant="h1">{title}</Header>}
          errorText={
            error instanceof ApiError && Object.keys(error.fields).length > 0
              ? error.fields.base
                ? t(error.fields.base)
                : t('timelog.invalid')
              : error
                ? errorText(error)
                : null
          }
          actions={
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" onClick={() => window.history.back()}>
                {t('common.cancel')}
              </Button>
              <Button variant="primary" loading={saving} onClick={save}>
                {r.id ? t('common.save') : t('timelog.create')}
              </Button>
            </SpaceBetween>
          }
        >
          <Container>
            <SpaceBetween size="l">
              {!r.issueId && !r.id && (
                <FormField label={t('field.project')} errorText={fieldError(error, 'project_id')}>
                  <Select
                    selectedOption={projectOptions.find((o) => o.value === project) ?? null}
                    options={projectOptions}
                    placeholder={t('timelog.chooseProject')}
                    onChange={(e) => {
                      const v = e.detail.selectedOption.value ?? '';
                      setProject(v);
                      load(v, false);
                    }}
                  />
                </FormField>
              )}
              <FormField
                label={t('timelog.issue')}
                errorText={fieldError(error, 'issue_id')}
                description={data.issue ? `${data.issue.tracker} #${data.issue.id}: ${data.issue.subject}` : undefined}
              >
                <Input value={issueId} placeholder="#" onChange={(e) => setIssueId(e.detail.value)} />
              </FormField>
              {data.otherUsers && (
                <FormField label={t('field.user')} errorText={fieldError(error, 'user_id')}>
                  <Select
                    selectedOption={opts(data.users).find((o) => o.value === userId) ?? null}
                    options={opts(data.users)}
                    onChange={(e) => setUserId(e.detail.selectedOption.value ?? '')}
                  />
                </FormField>
              )}
              <FormField label={t('timelog.date')} errorText={fieldError(error, 'spent_on')}>
                <DatePicker value={spentOn} onChange={(e) => setSpentOn(e.detail.value)} placeholder="YYYY/MM/DD" />
              </FormField>
              <FormField label={t('timelog.hours')} errorText={fieldError(error, 'hours')} description={t('timelog.hoursHelp')}>
                <Input value={hours} onChange={(e) => setHours(e.detail.value)} />
              </FormField>
              <FormField label={t('timelog.comments')} errorText={fieldError(error, 'comments')} stretch>
                <Input value={comments} onChange={(e) => setComments(e.detail.value)} />
              </FormField>
              <FormField label={t('timelog.activity')} errorText={fieldError(error, 'activity_id')}>
                <Select
                  selectedOption={opts(data.activities).find((o) => o.value === activityId) ?? null}
                  options={opts(data.activities)}
                  onChange={(e) => setActivityId(e.detail.selectedOption.value ?? '')}
                />
              </FormField>
              {data.customFields.map((f) => (
                <FormField key={f.id} label={f.name + (f.required ? ' *' : '')} errorText={fieldError(error, `custom_field_values.${f.id}`)}>
                  {f.format === 'list' ? (
                    <Select
                      selectedOption={custom[String(f.id)] ? { value: custom[String(f.id)], label: custom[String(f.id)] } : null}
                      options={[{ value: '', label: '-' }, ...f.possibleValues.map((v) => ({ value: v, label: v }))]}
                      onChange={(e) => setCustom((c) => ({ ...c, [String(f.id)]: e.detail.selectedOption.value ?? '' }))}
                    />
                  ) : (
                    <Input value={custom[String(f.id)] ?? ''} onChange={(e) => setCustom((c) => ({ ...c, [String(f.id)]: e.detail.value }))} />
                  )}
                </FormField>
              ))}
            </SpaceBetween>
          </Container>
        </Form>
      )}
    </Shell>
  );
}

// ---- report -----------------------------------------------------------------------------------------

interface ReportData {
  project?: ProjectRef;
  criteria: string[];
  columns: string;
  availableCriteria: string[];
  periods: string[];
  rows: { values: (number | null)[]; period: string; hours: number }[];
  names: Record<string, Record<string, string>>;
  totalHours: number;
  totalHoursText: string;
  minutes: boolean;
}

function hoursText(h: number, minutes: boolean): string {
  if (!minutes) return h.toFixed(2);
  const m = Math.round(h * 60);
  return `${Math.floor(m / 60)}:${String(m % 60).padStart(2, '0')}`;
}

function ReportPage() {
  const q = params();
  const [data, setData] = useState<ReportData | null>(null);
  const [flash, push] = useFlash();
  const [criteria, setCriteria] = useState<string[]>(q.getAll('criteria[]'));
  const [columns, setColumns] = useState(q.get('columns') ?? 'month');

  useEffect(() => {
    const p = new URLSearchParams(window.location.search);
    if (r.project) p.set('project', r.project);
    if (!p.get('columns')) p.set('columns', 'month');
    api
      .get<ReportData>(`/api/time_entries/report?${p.toString()}`)
      .then(setData)
      .catch((e) => push('error', errorText(e)));
  }, []);

  const apply = (crit: string[], cols: string) => {
    const p = new URLSearchParams(window.location.search);
    p.delete('criteria[]');
    crit.forEach((c) => p.append('criteria[]', c));
    p.set('columns', cols);
    go(`${base}/report?${p.toString()}`);
  };

  const label = (c: string) => t(`timelog.criteria.${c}`);
  const name = (c: string, v: number | null) => (v === null ? t('timelog.none') : data?.names[c]?.[String(v)] ?? `#${v}`);

  // one table row per combination of the criteria values, hours by period
  const lines = new Map<string, { values: (number | null)[]; byPeriod: Map<string, number>; total: number }>();
  (data?.rows ?? []).forEach((row) => {
    const key = JSON.stringify(row.values);
    const line = lines.get(key) ?? { values: row.values, byPeriod: new Map(), total: 0 };
    line.byPeriod.set(row.period, (line.byPeriod.get(row.period) ?? 0) + row.hours);
    line.total += row.hours;
    lines.set(key, line);
  });
  const sorted = [...lines.values()].sort((a, b) =>
    a.values
      .map((v, i) => name(data!.criteria[i], v))
      .join('\u0000')
      .localeCompare(b.values.map((v, i) => name(data!.criteria[i], v)).join('\u0000')),
  );
  const periodTotal = (p: string) => sorted.reduce((s, l) => s + (l.byPeriod.get(p) ?? 0), 0);
  type Line = { values: (number | null)[]; byPeriod: Map<string, number>; total: number; isTotal: boolean };
  const totalLine: Line = { values: [], byPeriod: new Map(), total: 0, isTotal: true };
  const columnOptions: SelectProps.Option[] = ['year', 'month', 'week', 'day'].map((c) => ({ value: c, label: t(`timelog.columns.${c}`) }));

  return (
    <Shell active="/projects" flash={flash} contentType="table" breadcrumbs={breadcrumbs(data?.project, [{ text: t('timelog.report'), href: '#' }])}>
      {!data ? (
        <Loading />
      ) : (
        <SpaceBetween size="l">
          <Container header={<Header variant="h1" description={t('timelog.totalHours', { hours: data.totalHoursText })}>{t('timelog.report')}</Header>}>
            <ColumnLayout columns={2}>
              <FormField label={t('timelog.addCriteria')}>
                <Multiselect
                  selectedOptions={criteria.map((c) => ({ value: c, label: label(c) }))}
                  options={data.availableCriteria.map((c) => ({ value: c, label: label(c) }))}
                  onChange={(e) => setCriteria(e.detail.selectedOptions.map((o) => o.value ?? '').slice(0, 3))}
                  placeholder={t('timelog.addCriteria')}
                />
              </FormField>
              <FormField label={t('timelog.details')}>
                <Select
                  selectedOption={columnOptions.find((o) => o.value === columns) ?? columnOptions[1]}
                  options={columnOptions}
                  onChange={(e) => setColumns(e.detail.selectedOption.value ?? 'month')}
                />
              </FormField>
            </ColumnLayout>
            <Box margin={{ top: 's' }}>
              <SpaceBetween direction="horizontal" size="xs">
                <Button onClick={() => apply(criteria, columns)}>{t('common.apply')}</Button>
                <Button variant="link" onClick={() => go(`${base}?${new URLSearchParams(window.location.search).toString()}`)}>
                  {t('timelog.entries')}
                </Button>
              </SpaceBetween>
            </Box>
          </Container>
          {data.criteria.length === 0 ? (
            <Container>
              <Box color="text-body-secondary">{t('timelog.chooseCriteria')}</Box>
            </Container>
          ) : (
            <Table
              items={[...sorted.map((l) => ({ ...l, isTotal: false })), totalLine]}
              trackBy={(l) => (l.isTotal ? 'total' : JSON.stringify(l.values))}
              wrapLines
              columnDefinitions={[
                ...data.criteria.map((c, i) => ({
                  id: c,
                  header: label(c),
                  cell: (l: Line) => (l.isTotal ? (i === 0 ? <strong>{t('timelog.total')}</strong> : '') : name(c, l.values[i])),
                })),
                ...data.periods.map((p) => ({
                  id: `p-${p}`,
                  header: p,
                  cell: (l: Line) => {
                    const h = l.isTotal ? periodTotal(p) : l.byPeriod.get(p);
                    return h ? hoursText(h, data.minutes) : '';
                  },
                })),
                {
                  id: 'total',
                  header: t('timelog.total'),
                  cell: (l: Line) => <strong>{hoursText(l.isTotal ? data.totalHours : l.total, data.minutes)}</strong>,
                },
              ]}
            />
          )}
        </SpaceBetween>
      )}
    </Shell>
  );
}

function TimelogPage() {
  switch (r.view) {
    case 'new':
    case 'edit':
      return <EntryForm />;
    case 'report':
      return <ReportPage />;
    default:
      return <ListPage />;
  }
}

mount(<TimelogPage />);
