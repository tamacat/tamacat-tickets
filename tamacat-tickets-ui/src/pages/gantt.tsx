// The Gantt chart (T-606): Redmine's /issues/gantt and /projects/{id}/issues/gantt. Read only.
import { type CSSProperties, Fragment, type ReactNode, useEffect, useState } from 'react';
import Alert from '@cloudscape-design/components/alert';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import ExpandableSection from '@cloudscape-design/components/expandable-section';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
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

interface Coords {
  start?: number;
  end?: number;
  barStart?: number;
  barEnd?: number;
  barProgressEnd?: number;
  barLateEnd?: number;
}

interface GanttRow {
  kind: 'project' | 'version' | 'issue';
  id: number;
  level: number;
  name: string;
  identifier: string | null;
  hasChildren: boolean;
  markers: boolean;
  label: string | null;
  coords: Coords;
  classes: string[];
  issue?: {
    tracker: string;
    status: string;
    closed: boolean;
    priority: string;
    doneRatio: number;
    project: { id: number; name: string };
    assignedTo: string | null;
    startDate: string | null;
    dueDate: string | null;
  };
  relations?: Record<string, number[]>;
}

interface GanttData {
  project?: Ref;
  year: number;
  month: number;
  months: number;
  zoom: number;
  monthsLimit: number;
  maxRows?: number;
  dateFrom: string;
  dateTo: string;
  today: string;
  nonWorkingDays: number[];
  truncated: boolean;
  rows: GanttRow[];
  query: { id?: number; name?: string; description?: string | null; editable?: boolean; filters: Filter[] };
  savedQueries: { id: number; name: string; global: boolean }[];
  errors: Record<string, string>;
}

const parse = (s: string) => new Date(`${s}T00:00:00Z`);
const addDays = (d: Date, n: number) => new Date(d.getTime() + n * 86400000);
const addMonths = (d: Date, n: number) => new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + n, 1));
const days = (a: Date, b: Date) => Math.round((b.getTime() - a.getTime()) / 86400000);
/** Date#cwday: 1 Monday .. 7 Sunday */
const cwday = (d: Date) => d.getUTCDay() || 7;
function cweek(d: Date): number {
  const thursday = addDays(d, 4 - cwday(d));
  return Math.floor((thursday.getTime() - Date.UTC(thursday.getUTCFullYear(), 0, 1)) / 86400000 / 7) + 1;
}
const monthName = (m: number) => new Intl.DateTimeFormat(boot.locale, { month: 'long', timeZone: 'UTC' }).format(new Date(Date.UTC(2023, m - 1, 1)));
/** day_letter: the first letter of the abbreviated day name */
const dayLetter = (cw: number) =>
  Array.from(new Intl.DateTimeFormat(boot.locale, { weekday: 'short', timeZone: 'UTC' }).format(new Date(Date.UTC(2023, 0, 1 + (cw % 7)))))[0];
const formatDate = (s: string | null | undefined) => (s ? parse(s).toLocaleDateString(boot.locale, { timeZone: 'UTC' }) : '');

/** Gantt::DRAW_TYPES */
const DRAW_TYPES: Record<string, { color: string; label: string }> = {
  blocks: { color: '#fa5252', label: 'relation.blocks' },
  precedes: { color: '#228be6', label: 'relation.precedes' },
};

const SUBJECT_WIDTH = 330;
const HEADER_HEIGHT = 18;
const ROW = 20;

/** /projects/{identifier}/issues/gantt or /issues/gantt */
function projectOfLocation(): string | null {
  const m = window.location.pathname.substring(boot.contextPath.length).match(/^\/projects\/([^/]+)\/issues\/gantt\/?$/);
  return m ? decodeURIComponent(m[1]) : null;
}

function GanttPage() {
  const projectKey = projectOfLocation();
  const [data, setData] = useState<GanttData | null>(null);
  const [options, setOptions] = useState<Options | null>(null);
  const [draft, setDraft] = useState<Filter[]>([]);
  const [year, setYear] = useState(0);
  const [month, setMonth] = useState(0);
  const [months, setMonths] = useState('');
  const [relations, setRelations] = useState(true);
  const [flash, push] = useFlash();

  const load = (search: string) => {
    window.history.replaceState(null, '', `${window.location.pathname}${search ? `?${search}` : ''}`);
    api
      .get<GanttData>(`/api/gantt?${search}${projectKey ? `${search ? '&' : ''}project=${encodeURIComponent(projectKey)}` : ''}`)
      .then((d) => {
        setData(d);
        setDraft(d.query.filters);
        setYear(d.year);
        setMonth(d.month);
        setMonths(String(d.months));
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

  type Win = { year: number; month: number; months: number | string; zoom: number };
  const params = (w: Win, filters: Filter[] | null, queryId?: number) => {
    const p = new URLSearchParams();
    if (queryId) p.append('query_id', String(queryId));
    else if (filters) filterParams(p, filters);
    p.append('year', String(w.year));
    p.append('month', String(w.month));
    p.append('months', String(w.months));
    p.append('zoom', String(w.zoom));
    return p.toString();
  };
  /** The query shown: the saved query while its filters are unchanged, else the filters. */
  const current = (w: Win) => {
    const changed = JSON.stringify(draft) !== JSON.stringify(data?.query.filters);
    return params(w, draft, data?.query.id && !changed ? data.query.id : undefined);
  };
  const win = (d: GanttData): Win => ({ year: d.year, month: d.month, months: d.months, zoom: d.zoom });
  const shift = (d: GanttData, n: number) => {
    const from = addMonths(parse(d.dateFrom), n);
    load(current({ ...win(d), year: from.getUTCFullYear(), month: from.getUTCMonth() + 1 }));
  };

  const title = data?.query.id ? (data.query.name ?? '') : t('gantt.title');
  const crumbs = data?.project
    ? [
        { text: t('nav.projects'), href: '/projects' },
        { text: data.project.name, href: projectPath(data.project.identifier) },
        { text: t('gantt.title'), href: `${projectPath(data.project.identifier)}/issues/gantt` },
      ]
    : [{ text: t('gantt.title'), href: '/issues/gantt' }];
  const monthOptions: SelectProps.Option[] = Array.from({ length: 12 }, (_, i) => ({ value: String(i + 1), label: monthName(i + 1) }));
  const yearOptions: SelectProps.Option[] = Array.from({ length: 11 }, (_, i) => year - 5 + i).map((y) => ({ value: String(y), label: String(y) }));
  const savedOptions: SelectProps.Option[] = [
    { value: '', label: t('gantt.title') },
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
                        load(id ? params(win(data), null, id) : `${params(win(data), null)}&set_filter=1`);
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
                <ExpandableSection headerText={t('gantt.options')}>
                  <Checkbox checked={relations} onChange={(e) => setRelations(e.detail.checked)}>
                    <SpaceBetween direction="horizontal" size="xs" alignItems="center">
                      <span>{t('gantt.relations')}</span>
                      {Object.entries(DRAW_TYPES).map(([k, v]) => (
                        <span key={k}>
                          <span style={{ background: v.color, display: 'inline-block', width: 14, height: 10, marginRight: 4 }} />
                          {t(v.label)}
                        </span>
                      ))}
                    </SpaceBetween>
                  </Checkbox>
                </ExpandableSection>
                <SpaceBetween direction="horizontal" size="xs" alignItems="center">
                  <div style={{ width: '5rem' }}>
                    <Input type="number" value={months} onChange={(e) => setMonths(e.detail.value)} ariaLabel={t('gantt.months')} />
                  </div>
                  <Box variant="awsui-key-label">{t('gantt.monthsFrom')}</Box>
                  <Select
                    selectedOption={monthOptions[month - 1] ?? null}
                    options={monthOptions}
                    ariaLabel={t('calendar.month')}
                    onChange={(e) => setMonth(Number(e.detail.selectedOption.value))}
                  />
                  <Select
                    selectedOption={{ value: String(year), label: String(year) }}
                    options={yearOptions}
                    ariaLabel={t('calendar.year')}
                    onChange={(e) => setYear(Number(e.detail.selectedOption.value))}
                  />
                  <Button variant="primary" onClick={() => load(current({ year, month, months, zoom: data.zoom }))}>
                    {t('issues.apply')}
                  </Button>
                  <Button onClick={() => load(`${params(win(data), null)}&set_filter=1`)}>{t('issues.clear')}</Button>
                  <span style={{ flexGrow: 1 }} />
                  <Button iconName="zoom-in" disabled={data.zoom >= 4} onClick={() => load(current({ ...win(data), zoom: data.zoom + 1 }))}>
                    {t('gantt.zoomIn')}
                  </Button>
                  <Button iconName="zoom-out" disabled={data.zoom <= 1} onClick={() => load(current({ ...win(data), zoom: data.zoom - 1 }))}>
                    {t('gantt.zoomOut')}
                  </Button>
                  <Button iconName="angle-left" onClick={() => shift(data, -1)}>
                    {t('calendar.previous')}
                  </Button>
                  <Button iconName="angle-right" iconAlign="right" onClick={() => shift(data, 1)}>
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
                {data.truncated && <Alert type="warning">{t('gantt.truncated', { max: data.maxRows ?? 0 })}</Alert>}
                <Chart data={data} relations={relations} />
                <SpaceBetween direction="horizontal" size="xs">
                  <Button iconName="angle-left" onClick={() => shift(data, -data.months)}>
                    {t('gantt.previous')}
                  </Button>
                  <Button iconName="angle-right" iconAlign="right" onClick={() => shift(data, data.months)}>
                    {t('gantt.next')}
                  </Button>
                </SpaceBetween>
              </>
            )}
          </SpaceBetween>
        </ContentLayout>
      )}
    </Shell>
  );
}

const border = 'var(--color-border-divider-default-cg1k4t, #d1d5db)';
const headerBg = 'rgba(127, 127, 127, 0.12)';

function tooltip(r: GanttRow): string {
  const i = r.issue!;
  return [
    `${i.tracker} #${r.id}: ${r.name}`,
    '',
    `${t('field.project')}: ${i.project.name}`,
    `${t('field.status')}: ${i.status}`,
    `${t('field.startDate')}: ${formatDate(i.startDate)}`,
    `${t('field.dueDate')}: ${formatDate(i.dueDate)}`,
    `${t('field.assignedTo')}: ${i.assignedTo ?? ''}`,
    `${t('field.priority')}: ${i.priority}`,
  ].join('\n');
}

/** The rows hidden under collapsed ones (by the tree's levels). */
function visibleRows(rows: GanttRow[], collapsed: Set<string>): GanttRow[] {
  const out: GanttRow[] = [];
  let hideBelow: number | null = null;
  for (const r of rows) {
    if (hideBelow !== null) {
      if (r.level > hideBelow) continue;
      hideBelow = null;
    }
    out.push(r);
    if (collapsed.has(`${r.kind}-${r.id}`)) hideBelow = r.level;
  }
  return out;
}

function Chart({ data, relations }: { data: GanttData; relations: boolean }) {
  const [collapsed, setCollapsed] = useState<Set<string>>(new Set());
  const zoom = 2 ** data.zoom;
  const from = parse(data.dateFrom);
  const to = parse(data.dateTo);
  const totalDays = days(from, to) + 1;
  const gWidth = totalDays * zoom;
  const showWeeks = data.zoom > 1;
  const showDays = data.zoom > 2;
  const showDayNum = data.zoom > 3;
  const headersHeight = HEADER_HEIGHT * (1 + (showWeeks ? 1 : 0) + (showDays ? 1 : 0) + (showDayNum ? 1 : 0));
  const rows = visibleRows(data.rows, collapsed);
  const top0 = headersHeight + 8;
  const gHeight = Math.max(ROW * (rows.length + 6) + 150, 206);
  const height = gHeight + headersHeight;
  const topOf = new Map<number, number>();
  rows.forEach((r, n) => {
    if (r.kind === 'issue') topOf.set(r.id, top0 + n * ROW);
  });
  const byIssue = new Map(rows.filter((r) => r.kind === 'issue').map((r) => [r.id, r]));

  const toggle = (key: string) =>
    setCollapsed((c) => {
      const n = new Set(c);
      if (n.has(key)) n.delete(key);
      else n.add(key);
      return n;
    });

  const hdr = (style: CSSProperties, content: ReactNode, key: string) => (
    <div
      key={key}
      style={{
        position: 'absolute',
        borderRight: `1px solid ${border}`,
        borderBottom: `1px solid ${border}`,
        textAlign: 'center',
        overflow: 'hidden',
        fontSize: '0.8rem',
        lineHeight: `${HEADER_HEIGHT}px`,
        boxSizing: 'border-box',
        ...style,
      }}
    >
      {content}
    </div>
  );

  // the header cells
  const headers: ReactNode[] = [];
  let left = 0;
  for (let m = 0, f = from; m < data.months; m++, f = addMonths(f, 1)) {
    const width = days(f, addMonths(f, 1)) * zoom;
    headers.push(
      hdr(
        { left, top: 0, width, height: HEADER_HEIGHT, background: headerBg },
        <span title={`${monthName(f.getUTCMonth() + 1)} ${f.getUTCFullYear()}`}>{`${f.getUTCFullYear()}-${f.getUTCMonth() + 1}`}</span>,
        `m${m}`,
      ),
    );
    left += width;
  }
  if (showWeeks) {
    left = 0;
    let week = from;
    if (cwday(from) !== 1) {
      const width = (7 - cwday(from) + 1) * zoom;
      headers.push(hdr({ left, top: HEADER_HEIGHT, width, height: HEADER_HEIGHT, background: headerBg }, null, 'wgap'));
      week = addDays(from, 7 - cwday(from) + 1);
      left += width;
    }
    for (; week <= to; week = addDays(week, 7)) {
      const width = (addDays(week, 6) <= to ? 7 : days(week, to) + 1) * zoom;
      headers.push(
        hdr({ left, top: HEADER_HEIGHT, width, height: HEADER_HEIGHT, background: headerBg }, width >= 16 ? <small>{cweek(week)}</small> : null, `w${left}`),
      );
      left += width;
    }
  }
  const dayCells: ReactNode[] = [];
  if (showDays) {
    for (let n = 0; n < totalDays; n++) {
      const d = addDays(from, n);
      const nw = data.nonWorkingDays.includes(cwday(d));
      if (showDayNum) {
        headers.push(hdr({ left: n * zoom, top: HEADER_HEIGHT * 2, width: zoom, height: HEADER_HEIGHT, background: headerBg }, d.getUTCDate(), `dn${n}`));
      }
      headers.push(
        hdr(
          { left: n * zoom, top: HEADER_HEIGHT * (showDayNum ? 3 : 2), width: zoom, height: HEADER_HEIGHT, background: headerBg },
          dayLetter(cwday(d)),
          `dl${n}`,
        ),
      );
      if (nw) {
        dayCells.push(
          <div key={`nw${n}`} style={{ position: 'absolute', left: n * zoom, top: headersHeight, width: zoom, height: gHeight, background: 'rgba(127,127,127,0.1)' }} />,
        );
      }
    }
  }

  const todayDate = parse(data.today);
  const todayLeft = todayDate >= from && todayDate <= to ? Math.floor((days(from, todayDate) + 1) * zoom) - 1 : null;

  // the relation arrows: from the end of a bar to the start of the other one
  const arrows: ReactNode[] = [];
  if (relations) {
    for (const r of rows) {
      if (r.kind !== 'issue' || !r.relations) continue;
      for (const [type, ids] of Object.entries(r.relations)) {
        for (const id of ids) {
          const target = byIssue.get(id);
          const y1 = topOf.get(r.id);
          const y2 = topOf.get(id);
          if (!target || y1 === undefined || y2 === undefined || r.coords.barEnd === undefined || target.coords.barStart === undefined) continue;
          const x1 = r.coords.barEnd - 2;
          const x2 = target.coords.barStart;
          const a = y1 + 6;
          const b = y2 + 6;
          const color = DRAW_TYPES[type]?.color ?? '#888';
          const mid = Math.max(x1 + 8, Math.min(x2 - 8, x1 + 8));
          const points =
            x2 - 8 >= x1 + 8
              ? `${x1},${a} ${x2 - 8},${a} ${x2 - 8},${b} ${x2},${b}`
              : `${x1},${a} ${mid},${a} ${mid},${(a + b) / 2} ${x2 - 8},${(a + b) / 2} ${x2 - 8},${b} ${x2},${b}`;
          arrows.push(
            <g key={`${r.id}-${type}-${id}`}>
              <polyline points={points} fill="none" stroke={color} strokeWidth={1.5} />
              <polygon points={`${x2},${b} ${x2 - 5},${b - 4} ${x2 - 5},${b + 4}`} fill={color} />
            </g>,
          );
        }
      }
    }
  }

  return (
    <div style={{ display: 'flex', border: `1px solid ${border}`, fontSize: '0.8rem' }}>
      <div style={{ position: 'relative', width: SUBJECT_WIDTH, minWidth: SUBJECT_WIDTH, height: height + 24, borderRight: `1px solid ${border}`, overflow: 'hidden' }}>
        <div style={{ height: headersHeight, background: headerBg, borderBottom: `1px solid ${border}` }} />
        {rows.map((r, n) => (
          <Subject key={`${r.kind}-${r.id}`} row={r} top={top0 + n * ROW} collapsed={collapsed.has(`${r.kind}-${r.id}`)} onToggle={toggle} />
        ))}
      </div>
      <div style={{ position: 'relative', flexGrow: 1, height: height + 24, overflow: 'auto' }}>
        <div style={{ position: 'relative', width: gWidth, height }}>
          {headers}
          {dayCells}
          {rows.map((r, n) => (
            <Line key={`${r.kind}-${r.id}`} row={r} top={top0 + n * ROW} />
          ))}
          {todayLeft !== null && (
            <div
              title={formatDate(data.today)}
              style={{ position: 'absolute', top: headersHeight + 1, left: todayLeft, height: gHeight, borderLeft: '1px dashed red', width: 1 }}
            />
          )}
          {arrows.length > 0 && (
            <svg width={gWidth} height={height} style={{ position: 'absolute', left: 0, top: 0, pointerEvents: 'none' }}>
              {arrows}
            </svg>
          )}
        </div>
      </div>
    </div>
  );
}

function Subject({
  row: r,
  top,
  collapsed,
  onToggle,
}: {
  row: GanttRow;
  top: number;
  collapsed: boolean;
  onToggle: (key: string) => void;
}) {
  const indent = 4 + r.level * 20 + (r.hasChildren ? 0 : 18);
  const late = r.classes.includes('overdue') || r.classes.includes('behind-schedule');
  const icon = r.kind === 'project' ? '🗂' : r.kind === 'version' ? '📦' : null;
  let link: ReactNode;
  if (r.kind === 'project') link = <Link href={url(projectPath(r.identifier ?? String(r.id)))}>{r.name}</Link>;
  else if (r.kind === 'version') link = <Link href={url(`/versions/${r.id}`)}>{r.name}</Link>;
  else
    link = (
      <Link href={url(issuePath(r.id))}>
        {`${r.issue!.tracker} #${r.id}`}
      </Link>
    );
  return (
    <div
      style={{
        position: 'absolute',
        top,
        left: indent,
        width: SUBJECT_WIDTH - indent,
        height: ROW,
        whiteSpace: 'nowrap',
        overflow: 'hidden',
        textOverflow: 'ellipsis',
        fontWeight: r.kind === 'issue' ? undefined : 'bold',
        color: late ? '#c92a2a' : undefined,
        textDecoration: r.classes.includes('closed') ? 'line-through' : undefined,
      }}
      title={r.kind === 'issue' ? r.name : undefined}
    >
      {r.hasChildren && (
        <button
          type="button"
          onClick={() => onToggle(`${r.kind}-${r.id}`)}
          aria-expanded={!collapsed}
          aria-label={collapsed ? t('gantt.expand') : t('gantt.collapse')}
          style={{ border: 'none', background: 'none', cursor: 'pointer', width: 18, padding: 0, color: 'inherit' }}
        >
          {collapsed ? '▸' : '▾'}
        </button>
      )}
      {icon && <span aria-hidden>{icon} </span>}
      {link}
      {r.kind === 'issue' && `: ${r.name}`}
    </div>
  );
}

function Line({ row: r, top }: { row: GanttRow; top: number }) {
  const c = r.coords;
  const parts: ReactNode[] = [];
  const bar = (key: string, from: number, to: number, background: string, extra?: CSSProperties) =>
    parts.push(
      <div
        key={key}
        style={{ position: 'absolute', top: top + (r.kind === 'issue' && !r.hasChildren && !r.markers ? 2 : 4), left: from, width: Math.max(to - from - 2, 0), height: r.markers ? 6 : 8, background, ...extra }}
      />,
    );
  const isParent = r.kind !== 'issue' || r.markers;
  if (c.barStart !== undefined && c.barEnd !== undefined) {
    const todo = r.kind === 'project' ? '#adb5bd' : r.kind === 'version' ? '#a5d8ff' : isParent ? '#868e96' : '#ced4da';
    bar('todo', c.barStart, c.barEnd, todo);
    if (c.barLateEnd !== undefined) bar('late', c.barStart, c.barLateEnd, r.kind === 'version' ? '#ff8787' : '#ffa8a8');
    if (c.barProgressEnd !== undefined) bar('done', c.barStart, c.barProgressEnd, r.kind === 'version' ? '#51cf66' : '#8ce99a');
  }
  if (r.markers) {
    const marker = (key: string, x: number, ch: string) =>
      parts.push(
        <div key={key} style={{ position: 'absolute', top: top + 1, left: x - 5, width: 10, fontSize: '10px', lineHeight: '12px', color: '#495057' }} aria-hidden>
          {ch}
        </div>,
      );
    if (c.start !== undefined) marker('start', c.start, '◆');
    if (c.end !== undefined) marker('end', c.end - 2, '◆');
  }
  if (r.label !== null) {
    parts.push(
      <div
        key="label"
        style={{
          position: 'absolute',
          top,
          left: (c.barEnd ?? 0) + 8,
          whiteSpace: 'nowrap',
          fontSize: '0.75rem',
          fontWeight: r.kind === 'issue' ? undefined : 'bold',
          color: 'var(--color-text-body-secondary-cwla8d, #555)',
        }}
      >
        {r.label}
      </div>,
    );
  }
  if (r.kind === 'issue' && c.barStart !== undefined && c.barEnd !== undefined) {
    // the tooltip over the bar
    parts.push(<div key="tip" title={tooltip(r)} style={{ position: 'absolute', top, left: c.barStart, width: c.barEnd - c.barStart, height: 12 }} />);
  }
  return <Fragment>{parts}</Fragment>;
}

mount(<GanttPage />);
