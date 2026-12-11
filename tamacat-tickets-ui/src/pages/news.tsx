// News (T-601): Redmine's /news, /projects/{id}/news, /news/{id}, /news/{id}/edit, /news/new and
// /projects/{id}/news/new. Comments, attachments, watching and reactions as Redmine.
import { useEffect, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import FileUpload from '@cloudscape-design/components/file-upload';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Link from '@cloudscape-design/components/link';
import Pagination from '@cloudscape-design/components/pagination';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';

import { api, ApiError, errorText, fieldError, uploadFile } from '../lib/api';
import { attachmentPath, downloadPath, Thumbnails, type ThumbnailSettings } from '../lib/attachments';
import { boot, t, url } from '../lib/boot';
import { formatTime } from '../lib/issues';
import { mount } from '../lib/mount';
import { projectPath } from '../lib/projects';
import { ReactionButton, type Reaction } from '../lib/reaction';
import { TextEditor, WikiText } from '../lib/TextEditor';
import { NEXT_FLASH, Shell, useFlash } from '../shell/Shell';

interface ProjectRef {
  id: number;
  identifier: string;
  name: string;
}

interface NewsItem {
  id: number;
  title: string;
  summary: string;
  description: string;
  commentsCount: number;
  project: ProjectRef;
  author: string | null;
  createdOn: string | null;
  html?: string;
}

interface ListData {
  total: number;
  page: number;
  perPage: number;
  items: NewsItem[];
  project: ProjectRef | null;
  manage: boolean;
  watching: boolean;
}

interface Attachment {
  id: number;
  filename: string;
  filesize: number;
  description: string | null;
  author: string | null;
  createdOn: string | null;
  thumbnail: boolean;
}

interface Comment {
  id: number;
  authorId: number | null;
  author: string | null;
  createdOn: string | null;
  html: string;
  reaction?: Reaction;
}

interface ShowData {
  news: NewsItem;
  html: string;
  attachments: Attachment[];
  thumbnails: ThumbnailSettings;
  comments: Comment[];
  rights: { manage: boolean; comment: boolean; watch: boolean };
  watching: boolean;
  reaction?: Reaction;
}

const newsPath = (id: number) => `/news/${id}`;

function go(path: string): void {
  window.location.href = url(path);
}

function size(n: number): string {
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / 1024 / 1024).toFixed(1)} MB`;
}

function Loading() {
  return (
    <Box textAlign="center" padding="xxl">
      <Spinner size="large" />
    </Box>
  );
}

function crumbs(project: ProjectRef | null | undefined, extra: { text: string; href: string }[] = []) {
  return project
    ? [
        { text: t('nav.projects'), href: '/projects' },
        { text: project.name, href: projectPath(project.identifier) },
        { text: t('news.title'), href: `${projectPath(project.identifier)}/news` },
        ...extra,
      ]
    : [{ text: t('news.title'), href: '/news' }, ...extra];
}

/** A news' heading line: "Project: Title" in the global list, the author and date, the comments. */
function Byline({ n }: { n: NewsItem }) {
  return (
    <Box variant="small" color="text-body-secondary">
      {t('news.addedBy', { author: n.author ?? '', time: formatTime(n.createdOn) })}
      {n.commentsCount > 0 ? ` · ${t('news.comments', { count: n.commentsCount })}` : ''}
    </Box>
  );
}

// ---- the list -----------------------------------------------------------------------------------

function ListPage({ project }: { project?: string }) {
  const [data, setData] = useState<ListData | null>(null);
  const [page, setPage] = useState(1);
  const [flash, push] = useFlash();
  const load = (p: number) =>
    api
      .get<ListData>(`/api/news?page=${p}${project ? `&project=${encodeURIComponent(project)}` : ''}`)
      .then(setData)
      .catch((e) => push('error', errorText(e)));
  useEffect(() => {
    void load(page);
  }, [page]);

  const watch = (flag: boolean) =>
    api
      .post(`/api/news/watch?project=${encodeURIComponent(project!)}`, { watch: flag })
      .then(() => load(page))
      .catch((e) => push('error', errorText(e)));

  const newPath = project ? `${projectPath(project)}/news/new` : '/news/new';
  return (
    <Shell active={project ? '/projects' : '/news'} flash={flash} breadcrumbs={crumbs(data?.project)}>
      {!data ? (
        <Loading />
      ) : (
        <ContentLayout
          header={
            <Header
              variant="h1"
              actions={
                <SpaceBetween direction="horizontal" size="xs">
                  {data.project && !boot.readOnly && (
                    <Button iconName={data.watching ? 'star-filled' : 'star'} onClick={() => void watch(!data.watching)}>
                      {t(data.watching ? 'news.unwatch' : 'news.watch')}
                    </Button>
                  )}
                  {data.manage && !boot.readOnly && (
                    <Button variant="primary" href={url(newPath)}>
                      {t('news.new')}
                    </Button>
                  )}
                </SpaceBetween>
              }
            >
              {t('news.title')}
            </Header>
          }
        >
          <SpaceBetween size="l">
            {data.items.length === 0 ? (
              <Container>
                <Box color="text-body-secondary">{t('common.noData')}</Box>
              </Container>
            ) : (
              data.items.map((n) => (
                <Container
                  key={n.id}
                  header={
                    <Header variant="h2" description={<Byline n={n} />}>
                      {!data.project && <>{n.project.name}: </>}
                      <Link fontSize="heading-m" href={url(newsPath(n.id))}>
                        {n.title}
                      </Link>
                    </Header>
                  }
                >
                  {n.summary ? <Box>{n.summary}</Box> : <WikiText html={n.html ?? ''} />}
                </Container>
              ))
            )}
            {data.total > data.perPage && (
              <Pagination
                currentPageIndex={page}
                pagesCount={Math.ceil(data.total / data.perPage)}
                onChange={(e) => setPage(e.detail.currentPageIndex)}
              />
            )}
          </SpaceBetween>
        </ContentLayout>
      )}
    </Shell>
  );
}

// ---- a news -------------------------------------------------------------------------------------

function ShowPage({ id }: { id: number }) {
  const [data, setData] = useState<ShowData | null>(null);
  const [flash, push] = useFlash();
  const [comment, setComment] = useState('');
  const [busy, setBusy] = useState(false);
  const load = () =>
    api
      .get<ShowData>(`/api/news/${id}`)
      .then(setData)
      .catch((e) => push('error', errorText(e)));
  useEffect(() => {
    void load();
  }, []);

  const n = data?.news;
  const watch = (flag: boolean) =>
    api
      .post(`/api/news/${id}/watch`, { watch: flag })
      .then(load)
      .catch((e) => push('error', errorText(e)));
  const destroy = () => {
    if (!window.confirm(t('news.confirmDelete'))) return;
    api
      .del<{ project: string }>(`/api/news/${id}`)
      .then((r) => {
        sessionStorage.setItem(NEXT_FLASH, t('common.deleted'));
        go(`${projectPath(r.project)}/news`);
      })
      .catch((e) => push('error', errorText(e)));
  };
  const addComment = () => {
    setBusy(true);
    api
      .post(`/api/news/${id}/comments`, { comment: { comments: comment } })
      .then(() => {
        setComment('');
        push('success', t('news.commentAdded'));
        return load();
      })
      .catch((e) => push('error', errorText(e)))
      .finally(() => setBusy(false));
  };
  const deleteComment = (c: Comment) => {
    if (!window.confirm(t('news.confirmDeleteComment'))) return;
    api
      .del(`/api/news/${id}/comments/${c.id}`)
      .then(load)
      .catch((e) => push('error', errorText(e)));
  };
  const deleteFile = (a: Attachment) => {
    if (!window.confirm(t('attachment.confirmDelete', { name: a.filename }))) return;
    api
      .del(`/api/attachments/${a.id}`)
      .then(load)
      .catch((e) => push('error', errorText(e)));
  };

  return (
    <Shell active="/projects" flash={flash} breadcrumbs={crumbs(n?.project, n ? [{ text: n.title, href: newsPath(n.id) }] : [])}>
      {!data || !n ? (
        <Loading />
      ) : (
        <ContentLayout
          header={
            <Header
              variant="h1"
              description={<Byline n={n} />}
              actions={
                <SpaceBetween direction="horizontal" size="xs">
                  {data.rights.watch && !boot.readOnly && (
                    <Button iconName={data.watching ? 'star-filled' : 'star'} onClick={() => void watch(!data.watching)}>
                      {t(data.watching ? 'news.unwatch' : 'news.watch')}
                    </Button>
                  )}
                  {data.rights.manage && !boot.readOnly && (
                    <>
                      <Button href={url(`${newsPath(n.id)}/edit`)}>{t('common.edit')}</Button>
                      <Button onClick={destroy}>{t('common.delete')}</Button>
                    </>
                  )}
                </SpaceBetween>
              }
            >
              {n.title}
            </Header>
          }
        >
          <SpaceBetween size="l">
            <Container>
              <SpaceBetween size="s">
                {n.summary && <Box variant="p" fontWeight="bold">{n.summary}</Box>}
                <WikiText html={data.html} />
                {data.reaction && <ReactionButton objectType="News" objectId={n.id} reaction={data.reaction} onError={(m) => push('error', m)} />}
              </SpaceBetween>
            </Container>
            {data.attachments.length > 0 && (
              <Container header={<Header variant="h2">{t('wiki.files')}</Header>}>
                <SpaceBetween size="s">
                  {data.attachments.map((a) => (
                    <Box key={a.id}>
                      <Link href={attachmentPath(a)}>{a.filename}</Link>
                      {a.description ? ` - ${a.description}` : ''} ({size(a.filesize)}) {a.author ?? ''}, {formatTime(a.createdOn)}{' '}
                      <Button variant="inline-icon" iconName="download" ariaLabel={t('attachment.download')} href={downloadPath(a)} />
                      {data.rights.manage && !boot.readOnly && (
                        <Button variant="inline-icon" iconName="remove" ariaLabel={t('attachment.delete')} onClick={() => deleteFile(a)} />
                      )}
                    </Box>
                  ))}
                  <Thumbnails attachments={data.attachments} settings={data.thumbnails} />
                </SpaceBetween>
              </Container>
            )}
            <Container header={<Header variant="h2" counter={`(${data.comments.length})`}>{t('news.commentsTitle')}</Header>}>
              <SpaceBetween size="l">
                {data.comments.map((c) => (
                  <SpaceBetween key={c.id} size="xxs">
                    <Box variant="small" color="text-body-secondary">
                      {c.author ?? ''} {formatTime(c.createdOn)}
                      {data.rights.manage && !boot.readOnly && (
                        <Button variant="inline-icon" iconName="remove" ariaLabel={t('common.delete')} onClick={() => deleteComment(c)} />
                      )}
                    </Box>
                    <WikiText html={c.html} />
                    {c.reaction && <ReactionButton objectType="Comment" objectId={c.id} reaction={c.reaction} onError={(m) => push('error', m)} />}
                  </SpaceBetween>
                ))}
                {data.rights.comment && !boot.readOnly && (
                  <SpaceBetween size="xs">
                    <TextEditor value={comment} onChange={setComment} rows={6} ariaLabel={t('news.addComment')} project={n.project.identifier} />
                    <Box>
                      <Button loading={busy} disabled={comment.trim() === ''} onClick={addComment}>
                        {t('news.addComment')}
                      </Button>
                    </Box>
                  </SpaceBetween>
                )}
              </SpaceBetween>
            </Container>
          </SpaceBetween>
        </ContentLayout>
      )}
    </Shell>
  );
}

// ---- new and edit -------------------------------------------------------------------------------

function FormPage({ id, project }: { id?: number; project?: string }) {
  const [projects, setProjects] = useState<ProjectRef[]>([]);
  const [target, setTarget] = useState<string>(project ?? '');
  const [news, setNews] = useState<NewsItem | null>(null);
  const [title, setTitle] = useState('');
  const [summary, setSummary] = useState('');
  const [description, setDescription] = useState('');
  const [files, setFiles] = useState<File[]>([]);
  const [error, setError] = useState<unknown>(null);
  const [saving, setSaving] = useState(false);
  const [flash, push] = useFlash();
  const [ready, setReady] = useState(false);

  useEffect(() => {
    if (id) {
      api
        .get<ShowData>(`/api/news/${id}`)
        .then((d) => {
          setNews(d.news);
          setTitle(d.news.title);
          setSummary(d.news.summary);
          setDescription(d.news.description);
          setTarget(d.news.project.identifier);
          setReady(true);
        })
        .catch((e) => push('error', errorText(e)));
    } else {
      api
        .get<{ projects: ProjectRef[] }>('/api/news/new')
        .then((d) => {
          setProjects(d.projects);
          if (!project && d.projects.length > 0) setTarget(d.projects[0].identifier);
          setReady(true);
        })
        .catch((e) => push('error', errorText(e)));
    }
  }, []);

  const save = async () => {
    setSaving(true);
    setError(null);
    try {
      const body: Record<string, unknown> = { title, summary, description };
      if (files.length > 0) {
        const uploads = [];
        for (const f of files) {
          const u = await uploadFile(f);
          uploads.push({ token: u.token, filename: f.name });
        }
        body.uploads = uploads;
      }
      const r = id
        ? await api.put<{ id: number; failedUploads: number }>(`/api/news/${id}`, { news: body })
        : await api.post<{ id: number; failedUploads: number }>('/api/news', { project: target, news: body });
      sessionStorage.setItem(NEXT_FLASH, t(id ? 'common.updated' : 'common.created'));
      go(id ? newsPath(r.id) : `${projectPath(target)}/news`);
    } catch (e) {
      setError(e);
      setSaving(false);
    }
  };

  const current = news?.project ?? projects.find((p) => p.identifier === target) ?? null;
  const cancel = id ? newsPath(id) : project ? `${projectPath(project)}/news` : '/news';
  const options = projects.map((p) => ({ value: p.identifier, label: p.name }));
  return (
    <Shell
      active="/projects"
      flash={flash}
      contentType="form"
      breadcrumbs={crumbs(current, news ? [{ text: news.title, href: newsPath(news.id) }] : [{ text: t('news.new'), href: cancel }])}
    >
      {!ready ? (
        <Loading />
      ) : (
        <Form
          header={<Header variant="h1">{id ? t('news.edit') : t('news.new')}</Header>}
          errorText={error instanceof ApiError && Object.keys(error.fields).length > 0 ? t('news.invalid') : error ? errorText(error) : null}
          actions={
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" href={url(cancel)}>
                {t('common.cancel')}
              </Button>
              <Button variant="primary" loading={saving} disabled={!target} onClick={() => void save()}>
                {id ? t('common.save') : t('common.create')}
              </Button>
            </SpaceBetween>
          }
        >
          <Container>
            <SpaceBetween size="l">
              {!id && !project && (
                <FormField label={t('field.project')}>
                  <Select
                    selectedOption={options.find((o) => o.value === target) ?? null}
                    options={options}
                    onChange={(e) => setTarget(e.detail.selectedOption.value ?? '')}
                  />
                </FormField>
              )}
              <FormField label={t('news.fieldTitle')} errorText={fieldError(error, 'title')} stretch>
                <Input value={title} onChange={(e) => setTitle(e.detail.value)} />
              </FormField>
              <FormField label={t('news.fieldSummary')} errorText={fieldError(error, 'summary')} stretch>
                <Input value={summary} onChange={(e) => setSummary(e.detail.value)} />
              </FormField>
              <FormField label={t('news.fieldDescription')} errorText={fieldError(error, 'description')} stretch>
                <TextEditor value={description} onChange={setDescription} rows={15} ariaLabel={t('news.fieldDescription')} project={target} />
              </FormField>
              <FormField label={t('wiki.files')}>
                <FileUpload
                  multiple
                  value={files}
                  onChange={(e) => setFiles(e.detail.value)}
                  showFileSize
                  i18nStrings={{
                    uploadButtonText: () => t('attachment.choose'),
                    dropzoneText: () => t('attachment.drop'),
                    removeFileAriaLabel: (i) => `${t('attachment.remove')} ${i + 1}`,
                    limitShowFewer: t('attachment.fewer'),
                    limitShowMore: t('attachment.more'),
                    errorIconAriaLabel: t('error.internal'),
                  }}
                />
              </FormField>
            </SpaceBetween>
          </Container>
        </Form>
      )}
    </Shell>
  );
}

function NewsPage() {
  const seg = window.location.pathname.substring(boot.contextPath.length).split('/').filter(Boolean).map(decodeURIComponent);
  if (seg[0] === 'projects') {
    return seg[3] === 'new' ? <FormPage project={seg[1]} /> : <ListPage project={seg[1]} />;
  }
  if (seg[1] === 'new') return <FormPage />;
  if (seg[1]) {
    const id = Number(seg[1]);
    return seg[2] === 'edit' ? <FormPage id={id} /> : <ShowPage id={id} />;
  }
  return <ListPage />;
}

mount(<NewsPage />);
