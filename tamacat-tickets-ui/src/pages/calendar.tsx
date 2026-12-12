// The calendar (T-605): Redmine's /issues/calendar and /projects/{id}/issues/calendar.
import { type CSSProperties, useEffect, useState } from 'react';
import Alert from '@cloudscape-design/components/alert';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import ExpandableSection from '@cloudscape-design/components/expandable-section';
import Header from '@cloudscape-design/components/header';
import Link from '@cloudscape-design/components/link';
import Select, { type SelectProps } from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';

import { api, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { type Filter, filterParams, FilterRows, type Options, setCurrentOptions } from '../lib/filters';
import { issuePath } from '../lib/issues';
import { mount } from '../lib/mount';
import { projectPath } from '../lib/projects';
import { Shell, useFlash } from '../shell/Shell';

interface Ref {
  id: number;
  name: string;
  identifier: string;
}

interface CalIssue {
  id: number;
  tracker: string;
  subject: string;
  project: Ref;
  status: string;
  closed: boolean;
  closedOn: string | null;
  priority: string;
  private: boolean;
  startDate: string | null;
  dueDate: string | null;
  assignedTo: string | null;
}

interface CalVersion {
  id: number;
  name: string;
  date: string;
  project: Ref;
}

interface CalendarData {
  project?: Ref;
  year: number;
  month: number;
  start: string;
  end: string;
  today: string;
  firstWday: number;
  nonWorkingDays: number[];
  query: { id?: number; name?: string; description?: string | null; editable?: boolean; filters: Filter[] };
  savedQueries: { id: number; name: string; global: boolean }[];
  errors: Record<string, string>;
  issues: CalIssue[];
  versions: CalVersion[];
}

type Event = { kind: 'issue'; issue: CalIssue } | { kind: 'version'; version: CalVersion };

/** "YYYY-MM-DD" as a UTC date (the calendar's days are plain dates). */
const parse = (s: string) => new Date(`${s}T00:00:00Z`);
const iso = (d: Date) => d.toISOString().substring(0, 10);
const addDays = (d: Date, n: number) => new Date(d.getTime() + n * 86400000);
/** Date#cwday: 1 Monday .. 7 Sunday */
const cwday = (d: Date) => d.getUTCDay() || 7;

/** ISO week number (Date#cweek). */
function cweek(d: Date): number {
  const thursday = addDays(d, 4 - cwday(d));
  const jan1 = Date.UTC(thursday.getUTCFullYear(), 0, 1);
  return Math.floor((thursday.getTime() - jan1) / 86400000 / 7) + 1;
}

/** Calendar#week_number: the week of the week's Thursday-ish day ((11 - cwday) % 7 days later). */
const weekNumber = (day: Date) => cweek(addDays(day, (11 - cwday(day)) % 7));

/** String#truncate(30): 27 characters and "...". */
const truncate = (s: string, n = 30) => (Array.from(s).length > n ? `${Array.from(s).slice(0, n - 3).join('')}...` : s);

const dayName = (wday: number) =>
  // day_name(0) is Sunday; 2023-01-01 was a Sunday
  new Intl.DateTimeFormat(boot.locale, { weekday: 'long', timeZone: 'UTC' }).format(new Date(Date.UTC(2023, 0, 1 + (wday % 7))));
const abbrDayName = (cw: number) =>
  new Intl.DateTimeFormat(boot.locale, { weekday: 'short', timeZone: 'UTC' }).format(new Date(Date.UTC(2023, 0, 1 + (cw % 7))));
const monthName = (m: number) => new Intl.DateTimeFormat(boot.locale, { month: 'long', timeZone: 'UTC' }).format(new Date(Date.UTC(2023, m - 1, 1)));
const formatDate = (s: string | null) => (s ? parse(s).toLocaleDateString(boot.locale, { timeZone: 'UTC' }) : '');
const formatInstantDate = (s: string | null) => (s ? new Date(s).toLocaleDateString(boot.locale) : '');

/** Calendar#events_on: the events ending on the day, then those starting on it (issues only), once each. */
function eventsOn(day: string, ending: Map<string, Event[]>, starting: Map<string, Event[]>): Event[] {
  const out: Event[] = [];
  for (const e of [...(ending.get(day) ?? []), ...(starting.get(day) ?? [])]) if (!out.includes(e)) out.push(e);
  return out;
}

function tooltip(i: CalIssue): string {
  // render_issue_tooltip
  return [
    `${i.tracker} #${i.id}: ${i.subject}`,
    '',
    `${t('field.project')}: ${i.project.name}`,
    `${t('field.status')}: ${i.status}${i.closed && i.closedOn ? ` (${formatInstantDate(i.closedOn)})` : ''}`,
    `${t('field.startDate')}: ${formatDate(i.startDate)}`,
    `${t('field.dueDate')}: ${formatDate(i.dueDate)}`,
    `${t('field.assignedTo')}: ${i.assignedTo ?? ''}`,
    `${t('field.priority')}: ${i.priority}`,
  ].join('\n');
}

const MARK = {
  starting: { text: '▶', color: '#2e7d32' },
  ending: { text: '◀', color: '#c62828' },
  both: { text: '◆', color: '#ef6c00' },
};

function Mark({ kind }: { kind: keyof typeof MARK }) {
  return <span style={{ color: MARK[kind].color, fontSize: '0.75em', marginRight: 2 }}>{MARK[kind].text}</span>;
}

/** /projects/{identifier}/issues/calendar or /issues/calendar */
function projectOfLocation(): string | null {
  const m = window.location.pathname.substring(boot.contextPath.length).match(/^\/projects\/([^/]+)\/issues\/calendar\/?$/);
  return m ? decodeURIComponent(m[1]) : null;
}

function CalendarPage() {
  const projectKey = projectOfLocation();
  const [data, setData] = useState<CalendarData | null>(null);
  const [options, setOptions] = useState<Options | null>(null);
  const [draft, setDraft] = useState<Filter[]>([]);
  const [year, setYear] = useState(0);
  const [month, setMonth] = useState(0);
  const [flash, push] = useFlash();

  const load = (search: string) => {
    window.history.replaceState(null, '', `${window.location.pathname}${search ? `?${search}` : ''}`);
    api
      .get<CalendarData>(`/api/calendar?${search}${projectKey ? `${search ? '&' : ''}project=${encodeURIComponent(projectKey)}` : ''}`)
      .then((d) => {
        setData(d);
        setDraft(d.query.filters);
        setYear(d.year);
        setMonth(d.month);
      })
      .catch((e) => push('error', errorText(e)));
  };
  useEffect(() => {
    load(window.location.search.substring(1));
    api
      .get<Options>(`/api/issues/options${projectKey ? `?project=${encodeURIComponent(projectKey)}` : ''}`)
      .then((o) => {
        setCurrentOptions(o);
        setOptions(o);
      })
      .catch(() => setOptions(null));
  }, []);

  /** The parameters of the query shown: the saved query while its filters are unchanged, else the filters. */
  const params = (y: number, m: number, filters: Filter[] | null, queryId?: number) => {
    const p = new URLSearchParams();
    if (queryId) p.append('query_id', String(queryId));
    else if (filters) filterParams(p, filters);
    p.append('year', String(y));
    p.append('month', String(m));
    return p.toString();
  };
  const current = (y: number, m: number) => {
    const changed = JSON.stringify(draft) !== JSON.stringify(data?.query.filters);
    return params(y, m, draft, data?.query.id && !changed ? data.query.id : undefined);
  };
  const shift = (n: number) => {
    let m = (data?.month ?? month) + n;
    let y = data?.year ?? year;
    if (m < 1) [m, y] = [12, y - 1];
    if (m > 12) [m, y] = [1, y + 1];
    load(current(y, m));
  };

  const title = data?.query.id ? (data.query.name ?? '') : t('calendar.title');
  const crumbs = data?.project
    ? [
        { text: t('nav.projects'), href: '/projects' },
        { text: data.project.name, href: projectPath(data.project.identifier) },
        { text: t('calendar.title'), href: `${projectPath(data.project.identifier)}/issues/calendar` },
      ]
    : [{ text: t('calendar.title'), href: '/issues/calendar' }];

  const monthOptions: SelectProps.Option[] = Array.from({ length: 12 }, (_, i) => ({ value: String(i + 1), label: monthName(i + 1) }));
  // select_year: 5 years before and after
  const yearOptions: SelectProps.Option[] = Array.from({ length: 11 }, (_, i) => year - 5 + i).map((y) => ({ value: String(y), label: String(y) }));
  const savedOptions: SelectProps.Option[] = [
    { value: '', label: t('calendar.title') },
    ...(data?.savedQueries ?? []).map((q) => ({ value: String(q.id), label: q.name })),
  ];

  return (
    <Shell active={projectKey ? '/projects' : '/issues'} flash={flash} breadcrumbs={crumbs}>
      {!data ? (
        <Box textAlign="center" padding="xxl">
          <Spinner size="large" />
        </Box>
      ) : (
        <ContentLayout
          header={
            <Header
              variant="h1"
              description={data.query.id && data.query.description ? data.query.description : undefined}
              actions={
                data.savedQueries.length > 0 && (
                  <div style={{ minWidth: '14rem' }}>
                    <Select
                      selectedOption={savedOptions.find((o) => o.value === String(data.query.id ?? '')) ?? savedOptions[0]}
                      options={savedOptions}
                      ariaLabel={t('query.saved')}
                      onChange={(e) => {
                        const id = Number(e.detail.selectedOption.value);
                        load(id ? params(data.year, data.month, null, id) : `${params(data.year, data.month, null)}&set_filter=1`);
                      }}
                    />
                  </div>
                )
              }
            >
              {title}
            </Header>
          }
        >
          <SpaceBetween size="m">
            <Container>
              <SpaceBetween size="s">
                <ExpandableSection headerText={t('issues.filters', { n: draft.length })} defaultExpanded={!data.query.id}>
                  <FilterRows draft={draft} setDraft={setDraft} options={options} inProject={!!projectKey} />
                </ExpandableSection>
                <SpaceBetween direction="horizontal" size="xs" alignItems="center">
                  <Button iconName="angle-left" onClick={() => shift(-1)}>
                    {t('calendar.previous')}
                  </Button>
                  <Box variant="awsui-key-label">{t('calendar.month')}</Box>
                  <Select
                    selectedOption={monthOptions[month - 1] ?? null}
                    options={monthOptions}
                    ariaLabel={t('calendar.month')}
                    onChange={(e) => setMonth(Number(e.detail.selectedOption.value))}
                  />
                  <Box variant="awsui-key-label">{t('calendar.year')}</Box>
                  <Select
                    selectedOption={{ value: String(year), label: String(year) }}
                    options={yearOptions}
                    ariaLabel={t('calendar.year')}
                    onChange={(e) => setYear(Number(e.detail.selectedOption.value))}
                  />
                  <Button variant="primary" onClick={() => load(current(year, month))}>
                    {t('issues.apply')}
                  </Button>
                  <Button onClick={() => load(`${params(data.year, data.month, null)}&set_filter=1`)}>{t('issues.clear')}</Button>
                  <Button iconName="angle-right" iconAlign="right" onClick={() => shift(1)}>
                    {t('calendar.next')}
                  </Button>
                </SpaceBetween>
              </SpaceBetween>
            </Container>
            {Object.keys(data.errors).length > 0 ? (
              <Alert type="error">
                {Object.entries(data.errors)
                  .map(([f, k]) => `${f}: ${t(k)}`)
                  .join(', ')}
              </Alert>
            ) : (
              <>
                <MonthGrid data={data} />
                <Box fontSize="body-s" color="text-body-secondary">
                  <SpaceBetween direction="horizontal" size="l">
                    <span>
                      <Mark kind="starting" /> {t('calendar.starting')}
                    </span>
                    <span>
                      <Mark kind="ending" /> {t('calendar.ending')}
                    </span>
                    <span>
                      <Mark kind="both" /> {t('calendar.startingEnding')}
                    </span>
                  </SpaceBetween>
                </Box>
              </>
            )}
          </SpaceBetween>
        </ContentLayout>
      )}
    </Shell>
  );
}

function MonthGrid({ data }: { data: CalendarData }) {
  const days: Date[] = [];
  for (let d = parse(data.start); iso(d) <= data.end; d = addDays(d, 1)) days.push(d);
  // Calendar#events=: by due date (issues, then versions), and the issues by start date
  const ending = new Map<string, Event[]>();
  const starting = new Map<string, Event[]>();
  const events: Event[] = [
    ...data.issues.map((issue): Event => ({ kind: 'issue', issue })),
    ...data.versions.map((version): Event => ({ kind: 'version', version })),
  ];
  for (const e of events) {
    const due = e.kind === 'issue' ? e.issue.dueDate : e.version.date;
    if (due) ending.set(due, [...(ending.get(due) ?? []), e]);
    if (e.kind === 'issue' && e.issue.startDate) starting.set(e.issue.startDate, [...(starting.get(e.issue.startDate) ?? []), e]);
  }
  const weeks: Date[][] = [];
  for (let i = 0; i < days.length; i += 7) weeks.push(days.slice(i, i + 7));
  const border = '1px solid var(--color-border-divider-default-cg1k4t, #d1d5db)';
  const cell: CSSProperties = { borderRight: border, borderBottom: border, padding: '4px', minHeight: '6rem', overflow: 'hidden' };
  return (
    <div
      style={{
        display: 'grid',
        gridTemplateColumns: '2.5rem repeat(7, minmax(0, 1fr))',
        borderTop: border,
        borderLeft: border,
        fontSize: '0.85rem',
      }}
      role="grid"
    >
      <div style={{ ...cell, minHeight: 0 }} title={t('calendar.week')} />
      {Array.from({ length: 7 }, (_, i) => (
        <div key={i} style={{ ...cell, minHeight: 0, fontWeight: 'bold', textAlign: 'center' }} role="columnheader">
          {dayName((data.firstWday + i) % 7)}
        </div>
      ))}
      {weeks.map((week) => [
        <div key={`w${iso(week[0])}`} style={{ ...cell, textAlign: 'center', color: 'var(--color-text-body-secondary-cwla8d, #666)' }}>
          {weekNumber(week[0])}
        </div>,
        ...week.map((day) => {
          const key = iso(day);
          const other = day.getUTCMonth() + 1 !== data.month;
          const today = key === data.today;
          const nonWorking = data.nonWorkingDays.includes(cwday(day));
          return (
            <div
              key={key}
              role="gridcell"
              style={{
                ...cell,
                background: today ? 'rgba(255, 213, 79, 0.25)' : nonWorking ? 'rgba(127, 127, 127, 0.08)' : undefined,
                opacity: other ? 0.6 : 1,
              }}
            >
              <div style={{ textAlign: 'right', fontWeight: today ? 'bold' : undefined }}>
                {day.getUTCDate()} <span style={{ fontSize: '0.75em' }}>({abbrDayName(cwday(day))})</span>
              </div>
              {eventsOn(key, ending, starting).map((e) =>
                e.kind === 'issue' ? (
                  <IssueEvent key={`i${e.issue.id}`} issue={e.issue} day={key} project={data.project} />
                ) : (
                  <div key={`v${e.version.id}`} style={{ marginTop: 2 }} title={formatDate(e.version.date)}>
                    <span aria-hidden>📦 </span>
                    {data.project?.id === e.version.project.id ? '' : `${e.version.project.name} - `}
                    <Link href={url(`/versions/${e.version.id}`)}>{e.version.name}</Link>
                  </div>
                ),
              )}
            </div>
          );
        }),
      ])}
    </div>
  );
}

function IssueEvent({ issue: i, day, project }: { issue: CalIssue; day: string; project?: Ref }) {
  const starting = day === i.startDate;
  const ending = day === i.dueDate;
  return (
    <div style={{ marginTop: 2 }} title={tooltip(i)}>
      {project?.id === i.project.id ? '' : `${i.project.name} - `}
      {starting && ending ? <Mark kind="both" /> : starting ? <Mark kind="starting" /> : ending ? <Mark kind="ending" /> : null}
      <span style={{ textDecoration: i.closed ? 'line-through' : undefined }}>
        <Link href={url(issuePath(i.id))}>{`${i.tracker} #${i.id}`}</Link>
      </span>
      {`: ${truncate(i.subject)}`}
    </div>
  );
}

mount(<CalendarPage />);
