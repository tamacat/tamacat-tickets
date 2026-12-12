import { useEffect, useState, type ReactNode } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import DatePicker from '@cloudscape-design/components/date-picker';
import FormField from '@cloudscape-design/components/form-field';
import Grid from '@cloudscape-design/components/grid';
import Header from '@cloudscape-design/components/header';
import Link from '@cloudscape-design/components/link';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';

import { api, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { issuePath } from '../lib/issues';
import { mount } from '../lib/mount';
import { projectPath } from '../lib/projects';
import { Shell, useFlash } from '../shell/Shell';

interface Ref {
  id: number;
  name: string;
}

/** An event's author: a changeset's committer that is no user has a name only. */
type Author = { id?: number; name: string };

interface IssueData {
  id?: number;
  issueId?: number;
  tracker: string;
  status?: string;
  subject: string;
  newStatus?: string;
  journalId?: number;
}

interface ActivityEvent {
  kind: 'issue' | 'journal' | 'changesets' | 'news' | 'document' | 'messages' | 'wiki_edit' | 'time_entry' | 'attachment';
  id: number;
  type: string;
  datetime: string | null;
  author: Author | null;
  project: { identifier: string; name: string };
  data: Record<string, unknown>;
  hoursText?: string;
  description: string;
  grouped: boolean;
}

interface ActivityData {
  project: { identifier: string; name: string; subprojects: boolean } | null;
  eventTypes: string[];
  scope: string[];
  from: string;
  to: string;
  days: number;
  previous: string;
  next: string | null;
  withSubprojects: boolean;
  author: Ref | null;
  authors: Ref[];
  eventDays: { date: string; events: ActivityEvent[] }[];
}

/** /projects/{identifier}/activity or /activity */
function projectOfLocation(): string | null {
  const m = window.location.pathname.substring(boot.contextPath.length).match(/^\/projects\/([^/]+)\/activity\/?$/);
  return m ? decodeURIComponent(m[1]) : null;
}

function issueTitle(d: IssueData, status?: string): string {
  return `${d.tracker} #${d.issueId ?? d.id}${status ? ` (${status})` : ''}: ${d.subject}`;
}

/** Redmine's event_title and event_url of each kind of event. */
function titleAndHref(e: ActivityEvent): [string, string] {
  const d = e.data;
  switch (e.kind) {
    case 'issue': {
      const i = d as unknown as IssueData;
      return [issueTitle(i, i.status), issuePath(i.issueId ?? e.id)];
    }
    case 'journal': {
      const i = d as unknown as IssueData;
      return [issueTitle(i, i.newStatus), `${issuePath(i.issueId ?? 0)}#change-${e.id}`];
    }
    case 'changesets': {
      // Changeset#title: "Revision {format_identifier} ({repository}): {short comments}"
      const repo = String(d.repository) ? ` (${String(d.repository)})` : '';
      const comments = String(d.shortComments).trim() ? `: ${String(d.shortComments)}` : '';
      return [
        `${t('repository.revision')} ${String(d.formatIdentifier)}${repo}${comments}`,
        `${projectPath(e.project.identifier)}/repository/${encodeURIComponent(String(d.repositoryParam))}/revisions/${encodeURIComponent(String(d.identifier))}`,
      ];
    }
    case 'news':
      return [String(d.title), `/news/${e.id}`];
    case 'document':
      return [`${t('document.document')}: ${String(d.title)}`, `/documents/${e.id}`];
    case 'messages': {
      const topic = Number(d.topicId);
      const link = `/boards/${Number(d.boardId)}/topics/${topic}${topic !== e.id ? `?r=${e.id}#message-${e.id}` : ''}`;
      return [`${String(d.board)}: ${String(d.subject)}`, link];
    }
    case 'wiki_edit':
      return [
        t('activity.wikiEdit', { title: String(d.title), version: Number(d.version) }),
        `${projectPath(e.project.identifier)}/wiki/${encodeURIComponent(String(d.title))}?version=${Number(d.version)}`,
      ];
    case 'time_entry': {
      const issue = d.issue as IssueData | null;
      const related = issue ? issueTitle(issue, issue.status) : t('search.project', { name: e.project.name });
      const href = `${projectPath(e.project.identifier)}/time_entries${issue ? `?issue_id=${issue.id}` : ''}`;
      return [`${e.hoursText ?? ''} (${related})`, href];
    }
    case 'attachment':
      return [String(d.filename), `/attachments/download/${e.id}/${encodeURIComponent(String(d.filename))}`];
  }
}

function time(s: string | null): string {
  return s ? new Date(s).toLocaleTimeString(boot.locale, { hour: '2-digit', minute: '2-digit' }) : '';
}

function dayLabel(date: string): string {
  const today = new Date();
  const iso = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, '0')}-${String(today.getDate()).padStart(2, '0')}`;
  return date === iso ? t('activity.today') : new Date(`${date}T00:00:00`).toLocaleDateString(boot.locale);
}

/** The activity (Redmine: /activity, /projects/{identifier}/activity). */
function ActivityPage() {
  const projectKey = projectOfLocation();
  const [data, setData] = useState<ActivityData | null>(null);
  const [loading, setLoading] = useState(true);
  const [from, setFrom] = useState('');
  const [userId, setUserId] = useState('');
  const [show, setShow] = useState<string[]>([]);
  const [withSubprojects, setWithSubprojects] = useState(false);
  const [flash, push] = useFlash();

  const load = (search: string) => {
    const p = new URLSearchParams(search);
    if (projectKey) p.set('project', projectKey);
    setLoading(true);
    api
      .get<ActivityData>(`/api/activity?${p.toString()}`)
      .then((d) => {
        setData(d);
        setFrom(d.to);
        setUserId(d.author ? String(d.author.id) : '');
        setShow(d.scope);
        setWithSubprojects(d.withSubprojects);
      })
      .catch((e) => push('error', errorText(e)))
      .finally(() => setLoading(false));
  };

  useEffect(() => {
    load(window.location.search);
    const onPop = () => load(window.location.search);
    window.addEventListener('popstate', onPop);
    return () => window.removeEventListener('popstate', onPop);
  }, []);

  const go = (p: URLSearchParams) => {
    window.history.pushState(null, '', `${window.location.pathname}?${p.toString()}`);
    load(p.toString());
  };

  /** The page of other days, with the current parameters (Redmine: request.query_parameters.merge(from:)). */
  const page = (date: string) => {
    const p = new URLSearchParams(window.location.search);
    p.set('from', date);
    p.delete('submit');
    go(p);
  };

  const apply = () => {
    const p = new URLSearchParams();
    if (from) p.set('from', from);
    if (userId) p.set('user_id', userId);
    show.forEach((s) => p.set(`show_${s}`, '1'));
    if (data?.project?.subprojects) p.set('with_subprojects', withSubprojects ? '1' : '0');
    p.set('submit', '1');
    go(p);
  };

  const pagePath = projectKey ? `${projectPath(projectKey)}/activity` : '/activity';
  const breadcrumbs = projectKey
    ? [
        { text: t('nav.projects'), href: '/projects' },
        { text: data?.project?.name ?? projectKey, href: projectPath(projectKey) },
        { text: t('activity.title'), href: pagePath },
      ]
    : [{ text: t('activity.title'), href: pagePath }];

  const authorOptions = [
    { value: '', label: t('activity.anyUser') },
    ...(boot.user ? [{ value: String(boot.user.id), label: t('activity.me') }] : []),
    ...(data?.authors ?? []).map((a) => ({ value: String(a.id), label: a.name })),
  ];

  const events = (list: ActivityEvent[]): ReactNode =>
    list.map((e) => {
      const [title, href] = titleAndHref(e);
      const mine = boot.user && e.author?.id !== undefined && e.author.id === boot.user.id;
      return (
        <div key={`${e.kind}-${e.id}`} className={`ttkt-event${e.grouped ? ' ttkt-event-grouped' : ''}${mine ? ' ttkt-event-me' : ''}`}>
          <div className="ttkt-event-title">
            <span className={`ttkt-event-icon ttkt-type-${e.type}`} aria-hidden="true" />
            <Box variant="span" color="text-body-secondary">
              {time(e.datetime)}
            </Box>{' '}
            {(!data?.project || data.project.identifier !== e.project.identifier) && (
              <Box variant="span" fontWeight="bold">
                {e.project.name}{' '}
              </Box>
            )}
            <Link href={url(href)}>{title}</Link>
          </div>
          <div className="ttkt-event-body">
            {e.description && <span className="ttkt-event-description">{e.description}</span>}
            {e.author && (
              <Box variant="span" color="text-body-secondary" fontSize="body-s">
                {' '}
                {e.author.name}
              </Box>
            )}
          </div>
        </div>
      );
    });

  return (
    <Shell active="/activity" flash={flash} breadcrumbs={breadcrumbs}>
      <ContentLayout
        header={
          <Header
            variant="h1"
            description={data ? t('activity.range', { from: data.from, to: data.to }) : undefined}
          >
            {data?.author ? t('activity.userTitle', { user: data.author.name }) : t('activity.title')}
          </Header>
        }
      >
        {!data ? (
          <Box textAlign="center" padding="xxl">
            <Spinner size="large" />
          </Box>
        ) : (
          <Grid gridDefinition={[{ colspan: { default: 12, m: 9 } }, { colspan: { default: 12, m: 3 } }]}>
            <SpaceBetween size="l">
              {loading && <Spinner />}
              {data.eventDays.length === 0 ? (
                <Container>
                  <Box color="text-body-secondary">{t('activity.noData')}</Box>
                </Container>
              ) : (
                data.eventDays.map((d) => (
                  <Container key={d.date} header={<Header variant="h3">{dayLabel(d.date)}</Header>}>
                    <div className="ttkt-events">{events(d.events)}</div>
                  </Container>
                ))
              )}
              <SpaceBetween direction="horizontal" size="m">
                <Link onFollow={() => page(data.previous)}>« {t('activity.previous')}</Link>
                {data.next && <Link onFollow={() => page(data.next!)}>{t('activity.next')} »</Link>}
              </SpaceBetween>
            </SpaceBetween>
            <Container header={<Header variant="h3">{t('activity.title')}</Header>}>
              <SpaceBetween size="s">
                <FormField label={t('activity.daysUpTo', { days: data.days })}>
                  <DatePicker value={from} onChange={(e) => setFrom(e.detail.value)} placeholder="YYYY/MM/DD" />
                </FormField>
                <FormField label={t('activity.user')}>
                  <Select
                    selectedOption={authorOptions.find((o) => o.value === userId) ?? authorOptions[0]}
                    options={authorOptions}
                    onChange={(e) => setUserId(e.detail.selectedOption.value ?? '')}
                    filteringType="auto"
                  />
                </FormField>
                {data.eventTypes.map((type) => (
                  <Checkbox
                    key={type}
                    checked={show.includes(type)}
                    onChange={(e) => setShow(e.detail.checked ? [...show, type] : show.filter((s) => s !== type))}
                  >
                    {t(`activity.type.${type}`)}
                  </Checkbox>
                ))}
                {data.project?.subprojects && (
                  <Checkbox checked={withSubprojects} onChange={(e) => setWithSubprojects(e.detail.checked)}>
                    {t('activity.subprojects')}
                  </Checkbox>
                )}
                <Button onClick={apply}>{t('activity.apply')}</Button>
              </SpaceBetween>
            </Container>
          </Grid>
        )}
      </ContentLayout>
    </Shell>
  );
}

mount(<ActivityPage />);
