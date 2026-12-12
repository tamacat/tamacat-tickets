import { useEffect, useState, type ReactNode } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import ExpandableSection from '@cloudscape-design/components/expandable-section';
import Form from '@cloudscape-design/components/form';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Link from '@cloudscape-design/components/link';
import Pagination from '@cloudscape-design/components/pagination';
import RadioGroup from '@cloudscape-design/components/radio-group';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';

import { api, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { formatTime, issuePath } from '../lib/issues';
import { mount } from '../lib/mount';
import { projectPath } from '../lib/projects';
import { Shell, useFlash } from '../shell/Shell';

interface Hit {
  kind: 'issues' | 'news' | 'documents' | 'changesets' | 'wiki_pages' | 'messages' | 'projects';
  id: number;
  type: string;
  datetime: string | null;
  project: { identifier: string; name: string };
  data: Record<string, string>;
  description: string;
}

interface SearchData {
  redirect?: number;
  project: { identifier: string; name: string } | null;
  scopes: string[];
  question: string;
  tokens: string[];
  objectTypes: string[];
  scope: string[];
  count: number;
  countByType: Record<string, number>;
  page: number;
  perPage: number;
  results: Hit[];
}

/** /projects/{identifier}/search or /search */
function projectOfLocation(): string | null {
  const m = window.location.pathname.substring(boot.contextPath.length).match(/^\/projects\/([^/]+)\/search\/?$/);
  return m ? decodeURIComponent(m[1]) : null;
}

function escapeRegExp(s: string): string {
  return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

/** Redmine's highlight_tokens: the tokens marked, long text between them shortened, about 1200 characters at most. */
function highlight(text: string, tokens: string[]): ReactNode {
  if (!text || tokens.length === 0) return text;
  const re = new RegExp(`(${tokens.map(escapeRegExp).join('|')})`, 'i');
  const out: ReactNode[] = [];
  let length = 0;
  text.split(re).forEach((words, i) => {
    if (length < 0) return;
    if (length > 1200) {
      out.push('...');
      length = -1;
      return;
    }
    if (i % 2 === 0) {
      const chars = [...words];
      const s = chars.length > 100 ? `${chars.slice(0, 45).join('')} ... ${chars.slice(-45).join('')}` : words;
      out.push(s);
      length += s.length;
    } else {
      const n = Math.max(0, tokens.findIndex((tk) => tk.toLowerCase() === words.toLowerCase())) % 4;
      out.push(
        <span key={i} className={`ttkt-highlight ttkt-token-${n}`}>
          {words}
        </span>,
      );
      length += words.length;
    }
  });
  return out;
}

function truncate(s: string, max: number): string {
  const chars = [...s];
  return chars.length > max ? `${chars.slice(0, max - 3).join('')}...` : s;
}

/** Redmine's event_title and event_url of a result. */
function titleAndHref(h: Hit): [string, string] {
  switch (h.kind) {
    case 'issues':
      return [`${h.data.tracker} #${h.id} (${h.data.status}): ${h.data.subject}`, issuePath(h.id)];
    case 'news':
      return [h.data.title, `/news/${h.id}`];
    case 'documents':
      return [`${t('document.document')}: ${h.data.title}`, `/documents/${h.id}`];
    case 'changesets': {
      // Changeset#title: "Revision {format_identifier} ({repository}): {short comments}"
      const repo = h.data.repository ? ` (${h.data.repository})` : '';
      const comments = String(h.data.shortComments).trim() ? `: ${h.data.shortComments}` : '';
      return [
        `${t('repository.revision')} ${h.data.formatIdentifier}${repo}${comments}`,
        `${projectPath(h.project.identifier)}/repository/${encodeURIComponent(String(h.data.repositoryParam))}/revisions/${encodeURIComponent(String(h.data.identifier))}`,
      ];
    }
    case 'messages': {
      const topic = Number(h.data.topicId);
      return [
        `${h.data.board}: ${h.data.subject}`,
        `/boards/${Number(h.data.boardId)}/topics/${topic}${topic !== h.id ? `?r=${h.id}#message-${h.id}` : ''}`,
      ];
    }
    case 'wiki_pages':
      return [t('search.wiki', { title: h.data.title }), `${projectPath(h.project.identifier)}/wiki/${encodeURIComponent(h.data.title)}`];
    case 'projects':
      return [t('search.project', { name: h.data.name }), projectPath(h.project.identifier)];
  }
}

interface FormState {
  q: string;
  scope: string;
  allWords: boolean;
  titlesOnly: boolean;
  types: string[];
  openIssues: boolean;
  attachments: string;
}

function formOf(p: URLSearchParams, projectKey: string | null): FormState {
  return {
    q: p.get('q') ?? '',
    scope: p.get('scope') ?? (projectKey ? '' : 'all'),
    allWords: p.has('all_words') ? (p.get('all_words') ?? '') !== '' : true,
    titlesOnly: (p.get('titles_only') ?? '') !== '',
    types: ['issues', 'news', 'documents', 'wiki_pages', 'messages', 'projects'].filter((x) => (p.get(x) ?? '') !== ''),
    openIssues: (p.get('open_issues') ?? '') !== '',
    attachments: p.get('attachments') || '0',
  };
}

function paramsOf(f: FormState, page?: number): URLSearchParams {
  const p = new URLSearchParams();
  p.set('q', f.q);
  if (f.scope) p.set('scope', f.scope);
  p.set('all_words', f.allWords ? '1' : '');
  p.set('titles_only', f.titlesOnly ? '1' : '');
  f.types.forEach((x) => p.set(x, '1'));
  if (f.openIssues) p.set('open_issues', '1');
  p.set('attachments', f.attachments);
  if (page && page > 1) p.set('page', String(page));
  return p;
}

/** The search (Redmine: /search, /projects/{identifier}/search). */
function SearchPage() {
  const projectKey = projectOfLocation();
  const [form, setForm] = useState<FormState>(formOf(new URLSearchParams(window.location.search), projectKey));
  const [data, setData] = useState<SearchData | null>(null);
  const [loading, setLoading] = useState(false);
  const [flash, push] = useFlash();

  const load = (search: string) => {
    const p = new URLSearchParams(search);
    setForm(formOf(p, projectKey));
    if (projectKey) p.set('project', projectKey);
    setLoading(true);
    api
      .get<SearchData>(`/api/search?${p.toString()}`)
      .then((d) => {
        if (d.redirect) {
          window.location.href = url(issuePath(d.redirect));
          return;
        }
        setData(d);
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

  const set = <K extends keyof FormState>(k: K, v: FormState[K]) => setForm({ ...form, [k]: v });

  const scopeLabel = (s: string) =>
    s === '' ? (data?.project?.name ?? '') : t(`search.scope.${s}`, { project: data?.project?.name ?? '' });
  const scopeOptions = (data?.scopes ?? []).map((s) => ({ value: s, label: scopeLabel(s) }));

  /** Redmine's issues_filter_path: the issue list with the question as a filter. */
  const issuesFilterHref = (): string => {
    const field = form.titlesOnly ? 'subject' : 'any_searchable';
    const p = new URLSearchParams();
    p.set('set_filter', '1');
    p.append('f[]', 'status_id');
    p.set('op[status_id]', form.openIssues ? 'o' : '*');
    p.append('f[]', field);
    p.set(`op[${field}]`, form.allWords ? '~' : '*~');
    p.append(`v[${field}][]`, data?.question ?? form.q);
    let path = '/issues';
    if (form.scope === 'my_projects' || form.scope === 'bookmarks') {
      p.append('f[]', 'project_id');
      p.set('op[project_id]', '=');
      p.append('v[project_id][]', form.scope === 'my_projects' ? 'mine' : 'bookmarks');
    } else if (projectKey && form.scope !== 'all') {
      p.append('f[]', 'subproject_id');
      p.set('op[subproject_id]', form.scope === 'subprojects' ? '*' : '!*');
      path = `${projectPath(projectKey)}/issues`;
    }
    p.set('sort', 'updated_on:desc');
    return `${path}?${p.toString()}`;
  };

  const pagePath = projectKey ? `${projectPath(projectKey)}/search` : '/search';
  const breadcrumbs = projectKey
    ? [
        { text: t('nav.projects'), href: '/projects' },
        { text: data?.project?.name ?? projectKey, href: projectPath(projectKey) },
        { text: t('search.title'), href: pagePath },
      ]
    : [{ text: t('search.title'), href: pagePath }];

  const pages = data ? Math.max(1, Math.ceil(data.count / data.perPage)) : 1;
  const tokens = data?.tokens ?? [];
  const byType = Object.entries(data?.countByType ?? {})
    .filter(([, c]) => c > 0)
    .sort((a, b) => b[1] - a[1]);

  return (
    <Shell active="/search" flash={flash} breadcrumbs={breadcrumbs}>
      <ContentLayout header={<Header variant="h1">{t('search.title')}</Header>}>
        <SpaceBetween size="l">
          <form
            onSubmit={(e) => {
              e.preventDefault();
              go(paramsOf(form));
            }}
          >
            <Form actions={<Button variant="primary">{t('search.submit')}</Button>}>
              <Container>
                <SpaceBetween size="m">
                  <SpaceBetween direction="horizontal" size="s" alignItems="center">
                    <div style={{ minWidth: '24rem' }}>
                      <Input
                        type="search"
                        value={form.q}
                        onChange={(e) => set('q', e.detail.value)}
                        placeholder={t('search.placeholder')}
                        ariaLabel={t('search.placeholder')}
                        autoFocus
                      />
                    </div>
                    {scopeOptions.length > 1 && (
                      <Select
                        selectedOption={scopeOptions.find((o) => o.value === form.scope) ?? scopeOptions[0]}
                        options={scopeOptions}
                        onChange={(e) => set('scope', e.detail.selectedOption.value ?? '')}
                      />
                    )}
                    <Checkbox checked={form.allWords} onChange={(e) => set('allWords', e.detail.checked)}>
                      {t('search.allWords')}
                    </Checkbox>
                    <Checkbox checked={form.titlesOnly} onChange={(e) => set('titlesOnly', e.detail.checked)}>
                      {t('search.titlesOnly')}
                    </Checkbox>
                  </SpaceBetween>
                  <SpaceBetween direction="horizontal" size="m">
                    {(data?.objectTypes ?? []).map((type) => (
                      <Checkbox
                        key={type}
                        checked={form.types.includes(type)}
                        onChange={(e) =>
                          set('types', e.detail.checked ? [...form.types, type] : form.types.filter((x) => x !== type))
                        }
                      >
                        {t(`search.type.${type}`)}
                      </Checkbox>
                    ))}
                  </SpaceBetween>
                  <ExpandableSection headerText={t('search.options')}>
                    <SpaceBetween size="s">
                      <Checkbox checked={form.openIssues} onChange={(e) => set('openIssues', e.detail.checked)}>
                        {t('search.openIssues')}
                      </Checkbox>
                      <RadioGroup
                        value={form.attachments}
                        onChange={(e) => set('attachments', e.detail.value)}
                        items={['0', '1', 'only'].map((v) => ({ value: v, label: t(`search.attachments.${v}`) }))}
                      />
                    </SpaceBetween>
                  </ExpandableSection>
                </SpaceBetween>
              </Container>
            </Form>
          </form>

          {loading && <Spinner />}
          {data && data.tokens.length > 0 && (
            <Container
              header={
                <Header
                  variant="h2"
                  actions={
                    (data.countByType.issues ?? 0) > 0 && form.attachments === '0' ? (
                      <Button iconName="search" href={url(issuesFilterHref())}>
                        {t('search.applyIssuesFilter')}
                      </Button>
                    ) : undefined
                  }
                  description={
                    data.scope.length > 1 && byType.length > 0 ? (
                      <SpaceBetween direction="horizontal" size="s">
                        {byType.map(([type, count]) => (
                          <Link
                            key={type}
                            onFollow={() => go(paramsOf({ ...form, q: data.question, types: [type] }))}
                          >{`${t(`search.type.${type}`)} (${count})`}</Link>
                        ))}
                      </SpaceBetween>
                    ) : undefined
                  }
                >
                  {t('search.results', { count: data.count })}
                </Header>
              }
              footer={
                pages > 1 ? (
                  <Pagination
                    currentPageIndex={data.page}
                    pagesCount={pages}
                    onChange={(e) => go(paramsOf({ ...form, q: data.question }, e.detail.currentPageIndex))}
                  />
                ) : undefined
              }
            >
              {data.results.length === 0 ? (
                <Box color="text-body-secondary">{t('search.noResults')}</Box>
              ) : (
                <div className="ttkt-events">
                  {data.results.map((h) => {
                    const [title, href] = titleAndHref(h);
                    return (
                      <div key={`${h.kind}-${h.id}`} className="ttkt-event">
                        <div className="ttkt-event-title">
                          <span className={`ttkt-event-icon ttkt-type-${h.type}`} aria-hidden="true" />
                          {data.project?.identifier !== h.project.identifier && (
                            <Box variant="span" fontWeight="bold">
                              {h.project.name}{' '}
                            </Box>
                          )}
                          <Link href={url(href)}>{highlight(truncate(title, 255), tokens)}</Link>
                        </div>
                        <div className="ttkt-event-body">
                          <span className="ttkt-event-description">{highlight(h.description, tokens)}</span>{' '}
                          <Box variant="span" color="text-body-secondary" fontSize="body-s">
                            {formatTime(h.datetime)}
                          </Box>
                        </div>
                      </div>
                    );
                  })}
                </div>
              )}
            </Container>
          )}
        </SpaceBetween>
      </ContentLayout>
    </Shell>
  );
}

mount(<SearchPage />);
