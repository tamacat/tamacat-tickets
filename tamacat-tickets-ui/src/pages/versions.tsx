import { useEffect, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import ColumnLayout from '@cloudscape-design/components/column-layout';
import Container from '@cloudscape-design/components/container';
import DatePicker from '@cloudscape-design/components/date-picker';
import ExpandableSection from '@cloudscape-design/components/expandable-section';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Grid from '@cloudscape-design/components/grid';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import KeyValuePairs from '@cloudscape-design/components/key-value-pairs';
import Link from '@cloudscape-design/components/link';
import Select, { type SelectProps } from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import StatusIndicator from '@cloudscape-design/components/status-indicator';

import { api, ApiError, errorText, fieldError } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { issuePath } from '../lib/issues';
import { mount } from '../lib/mount';
import { projectPath } from '../lib/projects';
import { WikiText } from '../lib/TextEditor';
import { Shell, useFlash } from '../shell/Shell';

interface ProjectRef {
  id: number;
  identifier: string;
  name: string;
}

interface VersionData {
  id: number;
  projectId: number;
  name: string;
  status: string;
  sharing: string;
  description: string | null;
  effectiveDate: string | null;
  wikiPageTitle: string | null;
}

interface Progress {
  total: number;
  open: number;
  closed: number;
  closedPercent: number;
  completedPercent: number;
}

interface IssueItem {
  id: number;
  project: ProjectRef;
  tracker: string;
  subject: string;
  status: string;
  closed: boolean;
  assignedTo: { id: number; name: string } | null;
}

interface Item {
  version: VersionData;
  project: ProjectRef;
  completed: boolean;
  manageable: boolean;
  progress: Progress | null;
  customValues: { name: string; value: string }[];
  wikiPageTitle: string | null;
  wikiHtml: string | null;
  issues?: IssueItem[];
}

interface RoadmapData {
  project: ProjectRef;
  trackers: { id: number; name: string }[];
  selectedTrackerIds: number[];
  withSubprojects: boolean;
  subprojectsOption: boolean;
  showCompleted: boolean;
  versions: Item[];
  completedVersions: { version: VersionData; project: ProjectRef }[];
  canManage: boolean;
}

interface DetailData extends Item {
  showTimeTracking: boolean;
  estimatedHours: number;
  estimatedRemainingHours: number;
  spentHours: number | null;
  statusByCriteria: string;
  statusByOptions: string[];
  statusBy: { id: number | null; name: string | null; total: number; open: number; closed: number }[] | null;
  canAddIssue: boolean;
  wikiEditable: boolean;
  deletable: boolean;
  issues: IssueItem[];
}

// ---- routes: Redmine's /projects/{id}/roadmap (and /versions), /projects/{id}/versions/new, /versions/{id}[/edit]

function route(): { view: string; project: string | null; id: number | null } {
  const path = window.location.pathname.substring(boot.contextPath.length);
  let m = path.match(/^\/projects\/([^/]+)\/(?:roadmap|versions)\/?$/);
  if (m) return { view: 'roadmap', project: decodeURIComponent(m[1]), id: null };
  m = path.match(/^\/projects\/([^/]+)\/versions\/new$/);
  if (m) return { view: 'new', project: decodeURIComponent(m[1]), id: null };
  m = path.match(/^\/versions\/(\d+)\/edit$/);
  if (m) return { view: 'edit', project: null, id: Number(m[1]) };
  m = path.match(/^\/versions\/(\d+)$/);
  return { view: 'show', project: null, id: m ? Number(m[1]) : null };
}

const r = route();

function go(path: string): void {
  window.location.href = url(path);
}

function Loading() {
  return (
    <Box textAlign="center" padding="xxl">
      <Spinner size="large" />
    </Box>
  );
}

function crumbs(project: ProjectRef | undefined | null, extra: { text: string; href: string }[] = []) {
  return [
    { text: t('nav.projects'), href: '/projects' },
    ...(project ? [{ text: project.name, href: projectPath(project.identifier) }] : []),
    ...(project ? [{ text: t('roadmap.title'), href: `${projectPath(project.identifier)}/roadmap` }] : []),
    ...extra,
  ];
}

/** The version's name, with its project when it belongs to another one (format_version_name). */
function versionName(v: VersionData, p: ProjectRef, current: ProjectRef | null): string {
  return current && p.id !== current.id ? `${p.name} - ${v.name}` : v.name;
}

function statusText(s: string): string {
  return t(`version.status.${s}`);
}

/** Days from today to the date (negative: late), in the browser's date. */
function daysTo(date: string): number {
  const today = new Date();
  const d0 = Date.UTC(today.getFullYear(), today.getMonth(), today.getDate());
  const [y, m, d] = date.split('-').map(Number);
  return Math.round((Date.UTC(y, m - 1, d) - d0) / 86400000);
}

function hours(h: number): string {
  return t('version.hours', { hours: h.toFixed(2) });
}

/** The project's issue list filtered on the version (version_filtered_issues_path). */
function issuesLink(item: Item, status: string): string {
  const p = new URLSearchParams({ set_filter: '1', fixed_version_id: String(item.version.id), status_id: status });
  if (item.version.sharing === 'system' || item.version.sharing === 'tree') return `/issues?${p.toString()}`;
  return `${projectPath(item.project.identifier)}/issues?${p.toString()}`;
}

// ---- the overview of a version (versions/_overview) ------------------------------------------------

function Overview({ item }: { item: Item }) {
  const v = item.version;
  const p = item.progress;
  const pct = (x: number) => Math.trunc(x); // Ruby's "%i"
  return (
    <SpaceBetween size="s">
      {item.completed ? (
        v.effectiveDate && <Box>{v.effectiveDate}</Box>
      ) : (
        v.effectiveDate && (
          <Box>
            <strong>
              {daysTo(v.effectiveDate) < 0
                ? t('roadmap.late', { days: -daysTo(v.effectiveDate) })
                : daysTo(v.effectiveDate) === 0
                  ? t('roadmap.dueToday')
                  : t('roadmap.dueIn', { days: daysTo(v.effectiveDate) })}
            </strong>{' '}
            ({v.effectiveDate})
          </Box>
        )
      )}
      {v.description && <Box>{v.description}</Box>}
      {item.customValues.length > 0 && (
        <KeyValuePairs columns={3} items={item.customValues.map((c) => ({ label: c.name, value: c.value }))} />
      )}
      {p && p.total > 0 ? (
        <SpaceBetween size="xxs">
          <SpaceBetween direction="horizontal" size="s" alignItems="center">
            <div
              className="ttkt-progress"
              role="img"
              aria-label={`${t('roadmap.closedPercent', { percent: pct(p.closedPercent) })}, ${t('roadmap.donePercent', {
                percent: pct(p.completedPercent),
              })}`}
            >
              <span className="closed" style={{ width: `${p.closedPercent}%` }} />
              <span className="done" style={{ width: `${Math.max(0, p.completedPercent - p.closedPercent)}%` }} />
            </div>
            <Box>{pct(p.completedPercent)}%</Box>
          </SpaceBetween>
          <Box>
            <Link href={url(issuesLink(item, '*'))}>{t('roadmap.issues', { count: p.total })}</Link> (
            {p.closed > 0 ? (
              <Link href={url(issuesLink(item, 'c'))}>{t('roadmap.closedIssues', { count: p.closed })}</Link>
            ) : (
              t('roadmap.closedIssues', { count: p.closed })
            )}{' '}
            —{' '}
            {p.open > 0 ? (
              <Link href={url(issuesLink(item, 'o'))}>{t('roadmap.openIssues', { count: p.open })}</Link>
            ) : (
              t('roadmap.openIssues', { count: p.open })
            )}
            )
          </Box>
        </SpaceBetween>
      ) : (
        <Box color="text-body-secondary">{t('roadmap.noIssues')}</Box>
      )}
      {item.wikiHtml && <WikiText html={item.wikiHtml} />}
    </SpaceBetween>
  );
}

function IssueList({ issues, current }: { issues: IssueItem[]; current: ProjectRef | null }) {
  return (
    <SpaceBetween size="xxs">
      <Box variant="h4">{t('roadmap.relatedIssues')}</Box>
      {issues.map((i) => (
        <Box key={i.id}>
          <Link href={url(issuePath(i.id))}>
            <span className={i.closed ? 'ttkt-issue-closed' : undefined}>
              {current && i.project.id !== current.id ? `${i.project.name} - ` : ''}
              {i.tracker} #{i.id}
            </span>
          </Link>
          : {i.subject}
          {i.assignedTo && <Box variant="small" display="inline"> ({i.assignedTo.name})</Box>}
        </Box>
      ))}
    </SpaceBetween>
  );
}

// ---- the roadmap ----------------------------------------------------------------------------------

function RoadmapPage() {
  const [data, setData] = useState<RoadmapData | null>(null);
  const [flash, push] = useFlash();
  const [trackers, setTrackers] = useState<number[]>([]);
  const [completed, setCompleted] = useState(false);
  const [withSub, setWithSub] = useState(true);

  useEffect(() => {
    const p = new URLSearchParams(window.location.search);
    p.set('project', r.project ?? '');
    api
      .get<RoadmapData>(`/api/versions/roadmap?${p.toString()}`)
      .then((d) => {
        setData(d);
        setTrackers(d.selectedTrackerIds);
        setCompleted(d.showCompleted);
        setWithSub(d.withSubprojects);
      })
      .catch((e) => push('error', errorText(e)));
  }, []);

  const apply = () => {
    const p = new URLSearchParams();
    p.append('tracker_ids[]', '');
    trackers.forEach((id) => p.append('tracker_ids[]', String(id)));
    if (completed) p.set('completed', '1');
    if (data?.subprojectsOption) p.set('with_subprojects', withSub ? '1' : '0');
    go(`${projectPath(r.project ?? '')}/roadmap?${p.toString()}`);
  };

  return (
    <Shell active="/projects" flash={flash} breadcrumbs={crumbs(data?.project)}>
      {!data ? (
        <Loading />
      ) : (
        <Grid gridDefinition={[{ colspan: { default: 12, m: 9 } }, { colspan: { default: 12, m: 3 } }]}>
          <SpaceBetween size="l">
            <Header
              variant="h1"
              actions={
                data.canManage && (
                  <SpaceBetween direction="horizontal" size="xs">
                    <Button onClick={() => go(`${projectPath(data.project.identifier)}/settings/versions`)}>{t('settings.title')}</Button>
                    <Button variant="primary" onClick={() => go(`${projectPath(data.project.identifier)}/versions/new`)}>
                      {t('version.new')}
                    </Button>
                  </SpaceBetween>
                )
              }
            >
              {t('roadmap.title')}
            </Header>
            {data.versions.length === 0 && <Box color="text-body-secondary">{t('roadmap.noData')}</Box>}
            {data.versions.map((item) => (
              <Container
                key={item.version.id}
                header={
                  <Header
                    variant="h2"
                    info={<StatusIndicator type={item.version.status === 'open' ? 'in-progress' : 'stopped'}>{statusText(item.version.status)}</StatusIndicator>}
                    actions={
                      item.manageable && (
                        <Button variant="icon" iconName="edit" ariaLabel={t('common.edit')} onClick={() => go(`/versions/${item.version.id}/edit`)} />
                      )
                    }
                  >
                    <span id={`version-${item.version.id}`}>
                      <Link variant="primary" fontSize="heading-m" href={url(`/versions/${item.version.id}`)}>
                        {versionName(item.version, item.project, data.project)}
                      </Link>
                    </span>
                  </Header>
                }
              >
                <SpaceBetween size="m">
                  <Overview item={item} />
                  {item.issues && item.issues.length > 0 && <IssueList issues={item.issues} current={data.project} />}
                </SpaceBetween>
              </Container>
            ))}
          </SpaceBetween>
          <Container header={<Header variant="h3">{t('roadmap.title')}</Header>}>
            <SpaceBetween size="m">
              <FormField label={t('roadmap.trackers')}>
                <SpaceBetween size="xxs">
                  {data.trackers.map((tr) => (
                    <Checkbox
                      key={tr.id}
                      checked={trackers.includes(tr.id)}
                      onChange={(e) => setTrackers((l) => (e.detail.checked ? [...l, tr.id] : l.filter((x) => x !== tr.id)))}
                    >
                      {tr.name}
                    </Checkbox>
                  ))}
                </SpaceBetween>
              </FormField>
              <Checkbox checked={completed} onChange={(e) => setCompleted(e.detail.checked)}>
                {t('roadmap.showCompleted')}
              </Checkbox>
              {data.subprojectsOption && (
                <Checkbox checked={withSub} onChange={(e) => setWithSub(e.detail.checked)}>
                  {t('roadmap.subprojects')}
                </Checkbox>
              )}
              <Button onClick={apply}>{t('common.apply')}</Button>
              <FormField label={t('roadmap.versions')}>
                <SpaceBetween size="xxs">
                  {data.versions.map((item) => (
                    <Link key={item.version.id} href={`#version-${item.version.id}`}>
                      {versionName(item.version, item.project, data.project)}
                    </Link>
                  ))}
                </SpaceBetween>
              </FormField>
              {data.completedVersions.length > 0 && (
                <ExpandableSection headerText={t('roadmap.completedVersions')}>
                  <SpaceBetween size="xxs">
                    {data.completedVersions.map((c) => (
                      <Link key={c.version.id} href={url(`/versions/${c.version.id}`)}>
                        {versionName(c.version, c.project, data.project)}
                      </Link>
                    ))}
                  </SpaceBetween>
                </ExpandableSection>
              )}
            </SpaceBetween>
          </Container>
        </Grid>
      )}
    </Shell>
  );
}

// ---- the version page -------------------------------------------------------------------------------

const CRITERIA_LABEL: Record<string, string> = {
  tracker: 'field.tracker',
  status: 'field.status',
  priority: 'field.priority',
  author: 'field.author',
  assigned_to: 'field.assignedTo',
  category: 'field.category',
};

function VersionPage() {
  const [data, setData] = useState<DetailData | null>(null);
  const [flash, push] = useFlash();

  const load = (criteria?: string) => {
    api
      .get<DetailData>(`/api/versions/${r.id}${criteria ? `?status_by=${encodeURIComponent(criteria)}` : ''}`)
      .then(setData)
      .catch((e) => push('error', errorText(e)));
  };
  useEffect(() => load(), []);

  const remove = () => {
    if (!data || !window.confirm(t('version.confirmDelete'))) return;
    api
      .del(`/api/versions/${data.version.id}`)
      .then(() => go(`${projectPath(data.project.identifier)}/roadmap`))
      .catch((e) => push('error', errorText(e)));
  };

  const criteriaOptions: SelectProps.Option[] = (data?.statusByOptions ?? []).map((c) => ({ value: c, label: t(CRITERIA_LABEL[c] ?? c) }));
  const filterLink = (d: DetailData, criteria: string, id: number | null) => {
    const p = new URLSearchParams({ set_filter: '1', status_id: '*', fixed_version_id: String(d.version.id) });
    p.set(`${criteria}_id`, id === null ? '!*' : String(id));
    return url(`${projectPath(d.project.identifier)}/issues?${p.toString()}`);
  };
  return (
    <Shell active="/projects" flash={flash} breadcrumbs={crumbs(data?.project, data ? [{ text: data.version.name, href: '#' }] : [])}>
      {!data ? (
        <Loading />
      ) : (
        <SpaceBetween size="l">
          <Header
            variant="h1"
            info={<StatusIndicator type={data.version.status === 'open' ? 'in-progress' : 'stopped'}>{statusText(data.version.status)}</StatusIndicator>}
            actions={
              <SpaceBetween direction="horizontal" size="xs">
                {data.canAddIssue && (
                  <Button
                    onClick={() =>
                      go(`${projectPath(data.project.identifier)}/issues/new?issue[fixed_version_id]=${data.version.id}`)
                    }
                  >
                    {t('version.newIssue')}
                  </Button>
                )}
                {data.wikiEditable && data.version.wikiPageTitle && (
                  <Button
                    onClick={() =>
                      go(`${projectPath(data.project.identifier)}/wiki/${encodeURIComponent(data.version.wikiPageTitle ?? '')}/edit`)
                    }
                  >
                    {t('version.editWikiPage', { title: data.version.wikiPageTitle })}
                  </Button>
                )}
                {data.manageable && <Button onClick={() => go(`/versions/${data.version.id}/edit`)}>{t('common.edit')}</Button>}
                {data.manageable && (
                  <Button onClick={remove} disabled={!data.deletable}>
                    {t('common.delete')}
                  </Button>
                )}
              </SpaceBetween>
            }
          >
            {data.version.name}
          </Header>
          <Container>
            <Overview item={data} />
          </Container>
          <ColumnLayout columns={2}>
            {data.showTimeTracking && (
              <Container header={<Header variant="h3">{t('version.timeTracking')}</Header>}>
                <KeyValuePairs
                  columns={1}
                  items={[
                    { label: t('version.estimatedHours'), value: hours(data.estimatedHours) },
                    { label: t('version.remainingHours'), value: hours(data.estimatedRemainingHours) },
                    ...(data.spentHours !== null
                      ? [
                          {
                            label: t('version.spentTime'),
                            value: (
                              <Link
                                href={url(
                                  `${projectPath(data.project.identifier)}/time_entries?f[]=issue.fixed_version_id&op[issue.fixed_version_id]==&v[issue.fixed_version_id][]=${data.version.id}`,
                                )}
                              >
                                {hours(data.spentHours)}
                              </Link>
                            ),
                          },
                        ]
                      : []),
                  ]}
                />
              </Container>
            )}
            {data.statusBy && (
              <Container
                header={
                  <Header
                    variant="h3"
                    actions={
                      <Select
                        selectedOption={criteriaOptions.find((o) => o.value === data.statusByCriteria) ?? null}
                        options={criteriaOptions}
                        onChange={(e) => load(e.detail.selectedOption.value)}
                      />
                    }
                  >
                    {t('version.issuesBy')}
                  </Header>
                }
              >
                {data.statusBy.length === 0 ? (
                  <Box color="text-body-secondary">{t('roadmap.noData')}</Box>
                ) : (
                  <SpaceBetween size="xs">
                    {data.statusBy.map((s) => (
                      <Grid key={String(s.id)} gridDefinition={[{ colspan: 5 }, { colspan: 7 }]}>
                        <Link href={filterLink(data, data.statusByCriteria, s.id)}>{s.id === null ? t('version.none') : s.name}</Link>
                        <SpaceBetween direction="horizontal" size="xs" alignItems="center">
                          <div className="ttkt-progress" style={{ width: 160 }}>
                            <span className="closed" style={{ width: `${(s.closed / s.total) * 100}%` }} />
                          </div>
                          <Box>
                            {s.closed}/{s.total}
                          </Box>
                        </SpaceBetween>
                      </Grid>
                    ))}
                  </SpaceBetween>
                )}
              </Container>
            )}
          </ColumnLayout>
          {data.issues.length > 0 && (
            <Container>
              <IssueList issues={data.issues} current={data.project} />
            </Container>
          )}
        </SpaceBetween>
      )}
    </Shell>
  );
}

// ---- new / edit -------------------------------------------------------------------------------------

interface FormData {
  project: ProjectRef;
  version?: VersionData;
  sharings: string[];
  customFields: { id: number; name: string; format: string; required: boolean; possibleValues: string[]; defaultValue: string | null }[];
  values: Record<string, string | null>;
  wikiEnabled: boolean;
}

function VersionForm() {
  const [data, setData] = useState<FormData | null>(null);
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [status, setStatus] = useState('open');
  const [wikiPage, setWikiPage] = useState('');
  const [date, setDate] = useState('');
  const [sharing, setSharing] = useState('none');
  const [isDefault, setIsDefault] = useState(false);
  const [custom, setCustom] = useState<Record<string, string>>({});
  const [error, setError] = useState<unknown>(null);
  const [saving, setSaving] = useState(false);
  const [flash, push] = useFlash();

  useEffect(() => {
    const q = r.id ? `id=${r.id}` : `project=${encodeURIComponent(r.project ?? '')}`;
    api
      .get<FormData>(`/api/versions/form?${q}`)
      .then((d) => {
        setData(d);
        const v = d.version;
        if (v) {
          setName(v.name);
          setDescription(v.description ?? '');
          setStatus(v.status);
          setWikiPage(v.wikiPageTitle ?? '');
          setDate(v.effectiveDate ?? '');
          setSharing(v.sharing);
        }
        const c: Record<string, string> = {};
        Object.entries(d.values).forEach(([k, x]) => (c[k] = x ?? ''));
        setCustom(c);
      })
      .catch((e) => push('error', errorText(e)));
  }, []);

  const back = () => {
    if (r.id) go(`/versions/${r.id}`);
    else go(`${projectPath(data?.project.identifier ?? r.project ?? '')}/roadmap`);
  };

  const save = () => {
    setSaving(true);
    setError(null);
    const version: Record<string, unknown> = { name, description, effective_date: date, sharing };
    if (data?.wikiEnabled) version.wiki_page_title = wikiPage;
    if (r.id) version.status = status;
    else if (isDefault) version.default_project_version = '1';
    if (data && data.customFields.length > 0) version.custom_field_values = custom;
    const req = r.id
      ? api.put(`/api/versions/${r.id}`, { version })
      : api.post<{ id: number }>('/api/versions', { project: r.project, version });
    req
      .then(() => back())
      .catch((e) => {
        setError(e);
        setSaving(false);
      });
  };

  const title = r.id ? t('version.edit') : t('version.new');
  const statusOptions: SelectProps.Option[] = ['open', 'locked', 'closed'].map((s) => ({ value: s, label: statusText(s) }));
  const sharingOptions: SelectProps.Option[] = (data?.sharings ?? []).map((s) => ({ value: s, label: t(`version.sharing.${s}`) }));
  return (
    <Shell active="/projects" flash={flash} contentType="form" breadcrumbs={crumbs(data?.project, [{ text: title, href: '#' }])}>
      {!data ? (
        <Loading />
      ) : (
        <Form
          header={<Header variant="h1">{title}</Header>}
          errorText={
            error instanceof ApiError && Object.keys(error.fields).length > 0 ? t('timelog.invalid') : error ? errorText(error) : null
          }
          actions={
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" onClick={back}>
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
              <FormField label={`${t('version.name')} *`} errorText={fieldError(error, 'name')}>
                <Input value={name} onChange={(e) => setName(e.detail.value)} />
              </FormField>
              <FormField label={t('field.description')} errorText={fieldError(error, 'description')} stretch>
                <Input value={description} onChange={(e) => setDescription(e.detail.value)} />
              </FormField>
              {r.id && (
                <FormField label={t('field.status')} errorText={fieldError(error, 'status')}>
                  <Select
                    selectedOption={statusOptions.find((o) => o.value === status) ?? null}
                    options={statusOptions}
                    onChange={(e) => setStatus(e.detail.selectedOption.value ?? 'open')}
                  />
                </FormField>
              )}
              <FormField label={t('version.wikiPage')} errorText={fieldError(error, 'wiki_page_title')}>
                <Input value={wikiPage} disabled={!data.wikiEnabled} onChange={(e) => setWikiPage(e.detail.value)} />
              </FormField>
              <FormField label={t('version.effectiveDate')} errorText={fieldError(error, 'effective_date')}>
                <DatePicker value={date} onChange={(e) => setDate(e.detail.value)} placeholder="YYYY/MM/DD" />
              </FormField>
              <FormField label={t('version.sharing')} errorText={fieldError(error, 'sharing')}>
                <Select
                  selectedOption={sharingOptions.find((o) => o.value === sharing) ?? null}
                  options={sharingOptions}
                  onChange={(e) => setSharing(e.detail.selectedOption.value ?? 'none')}
                />
              </FormField>
              {!r.id && (
                <Checkbox checked={isDefault} onChange={(e) => setIsDefault(e.detail.checked)}>
                  {t('version.defaultVersion')}
                </Checkbox>
              )}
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

mount(r.view === 'roadmap' ? <RoadmapPage /> : r.view === 'show' ? <VersionPage /> : <VersionForm />);
