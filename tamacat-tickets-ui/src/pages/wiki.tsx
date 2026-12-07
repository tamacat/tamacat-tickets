import { useEffect, useState, type ReactNode } from 'react';
import Alert from '@cloudscape-design/components/alert';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import FileUpload from '@cloudscape-design/components/file-upload';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Link from '@cloudscape-design/components/link';
import Modal from '@cloudscape-design/components/modal';
import RadioGroup from '@cloudscape-design/components/radio-group';
import Select, { type SelectProps } from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import Table from '@cloudscape-design/components/table';
import Tabs from '@cloudscape-design/components/tabs';

import { api, ApiError, errorText, fieldError, uploadFile } from '../lib/api';
import { attachmentPath, downloadPath, Thumbnails, type ThumbnailSettings } from '../lib/attachments';
import { boot, t, url } from '../lib/boot';
import { formatTime } from '../lib/issues';
import { mount } from '../lib/mount';
import { projectFromLocation, projectPath } from '../lib/projects';
import { TextEditor, WikiText } from '../lib/TextEditor';
import { Shell, useFlash } from '../shell/Shell';

interface Rights {
  viewEdits: boolean;
  edit: boolean;
  rename: boolean;
  delete: boolean;
  protect: boolean;
  manage: boolean;
  deleteAttachments: boolean;
}

interface WikiProject {
  id: number;
  identifier: string;
  name: string;
  startPage: string;
}

interface PageRow {
  id: number;
  title: string;
  prettyTitle: string;
  protected: boolean;
  parentId: number | null;
  parentTitle?: string | null;
  version: number | null;
  updatedOn: string | null;
  createdOn: string | null;
}

interface Candidate {
  id: number;
  title: string;
  prettyTitle: string;
}

interface Attachment {
  id: number;
  filename: string;
  filesize: number;
  description: string | null;
  author: string | null;
  createdOn: string | null;
  thumbnail?: boolean;
}

interface PageData {
  project: WikiProject;
  newPage: boolean;
  redirected?: boolean;
  page: PageRow;
  ancestors?: { title: string; prettyTitle: string }[];
  children?: { title: string; prettyTitle: string }[];
  content?: {
    version: number;
    current: boolean;
    author: string | null;
    comments: string | null;
    updatedOn: string | null;
    previous: number | null;
    next: number | null;
  };
  text: string;
  html?: string;
  attachments?: Attachment[];
  thumbnails?: ThumbnailSettings;
  rights: Rights;
  isStartPage?: boolean;
  parentCandidates: Candidate[];
  wikis?: { id: number; projectId: number; name: string }[];
}

// ---- paths (Redmine's: /projects/{id}/wiki/{title}[/edit|history|diff|rename], /wiki/index, /wiki/date_index) ----

const identifier = projectFromLocation(boot.contextPath);
const wikiBase = `${projectPath(identifier)}/wiki`;

function wikiPath(title?: string, action?: string, query?: Record<string, string | number | null | undefined>): string {
  let p = wikiBase;
  if (title !== undefined) p += `/${encodeURIComponent(title)}`;
  if (action) p += `/${action}`;
  const q = new URLSearchParams();
  Object.entries(query ?? {}).forEach(([k, v]) => {
    if (v !== null && v !== undefined && v !== '') q.set(k, String(v));
  });
  const s = q.toString();
  return s ? `${p}?${s}` : p;
}

function apiPath(action: string, title: string, query?: Record<string, string | number | null | undefined>): string {
  const q = new URLSearchParams({ title });
  Object.entries(query ?? {}).forEach(([k, v]) => {
    if (v !== null && v !== undefined && v !== '') q.set(k, String(v));
  });
  return `/api/wiki/${encodeURIComponent(identifier)}/${action}?${q.toString()}`;
}

/** What the URL asks for: the page title ('' is the start page) and the view. */
function route(): { view: string; title: string } {
  const rest = window.location.pathname.substring((boot.contextPath + wikiBase).length).replace(/^\//, '');
  const seg = rest === '' ? [] : rest.split('/').map((s) => decodeURIComponent(s));
  if (seg.length === 0) return { view: 'show', title: '' };
  if (seg.length === 1 && (seg[0] === 'index' || seg[0] === 'date_index')) return { view: seg[0], title: '' };
  return { view: seg[1] ?? 'show', title: seg[0] };
}

function param(name: string): string | null {
  return new URLSearchParams(window.location.search).get(name);
}

function go(path: string): void {
  window.location.href = url(path);
}

function size(n: number): string {
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / 1024 / 1024).toFixed(1)} MB`;
}

function breadcrumbs(project: WikiProject | null, extra: { text: string; href: string }[] = []) {
  return [
    { text: t('nav.projects'), href: '/projects' },
    ...(project ? [{ text: project.name, href: projectPath(project.identifier) }] : []),
    { text: t('wiki.title'), href: wikiBase },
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

function parentOptions(candidates: Candidate[]): SelectProps.Option[] {
  return [{ value: '', label: '-' }, ...candidates.map((c) => ({ value: String(c.id), label: c.prettyTitle }))];
}

// ---- show -------------------------------------------------------------------------------------------

function ShowPage({ title }: { title: string }) {
  const version = param('version');
  const [data, setData] = useState<PageData | null>(null);
  const [flash, push] = useFlash();
  const [deleting, setDeleting] = useState(false);
  const [files, setFiles] = useState<File[]>([]);
  const [busy, setBusy] = useState(false);

  const load = () =>
    api
      .get<PageData>(apiPath('page', title, { version }))
      .then((d) => {
        if (d.redirected || (title !== '' && d.page.title !== title)) {
          window.history.replaceState(null, '', url(wikiPath(d.page.title, undefined, { version })));
        }
        setData(d);
      })
      .catch((e) => push('error', errorText(e)));
  useEffect(() => {
    void load();
  }, []);

  if (data?.newPage) return <EditPage title={data.page.title} initial={data} />;

  const protect = (flag: boolean) =>
    api
      .post(apiPath('protect', data!.page.title), { protected: flag })
      .then(load)
      .catch((e) => push('error', errorText(e)));

  const addFiles = async () => {
    setBusy(true);
    try {
      const uploads = [];
      for (const f of files) {
        const u = await uploadFile(f);
        uploads.push({ token: u.token, filename: f.name });
      }
      const r = await api.post<{ failedUploads: number }>(apiPath('attachments', data!.page.title), { uploads });
      if (r.failedUploads > 0) push('warning', t('wiki.filesFailed', { count: r.failedUploads }));
      setFiles([]);
      await load();
    } catch (e) {
      push('error', errorText(e));
    } finally {
      setBusy(false);
    }
  };

  const deleteFile = (a: Attachment) => {
    if (!window.confirm(t('attachment.confirmDelete', { name: a.filename }))) return;
    api
      .del(`/api/attachments/${a.id}`)
      .then(load)
      .catch((e) => push('error', errorText(e)));
  };

  const p = data?.page;
  const c = data?.content;
  const r = data?.rights;
  const crumbs = data
    ? breadcrumbs(data.project, [
        ...(data.ancestors ?? []).map((a) => ({ text: a.prettyTitle, href: wikiPath(a.title) })),
        { text: data.page.prettyTitle, href: wikiPath(data.page.title) },
      ])
    : breadcrumbs(null);

  return (
    <Shell active="/projects" flash={flash} breadcrumbs={crumbs}>
      {!data || !p || !c || !r ? (
        <Loading />
      ) : (
        <ContentLayout
          header={
            <Header
              variant="h1"
              actions={
                <SpaceBetween direction="horizontal" size="xs">
                  {c.current && r.edit && <Button onClick={() => go(wikiPath(p.title, 'edit'))}>{t('wiki.edit')}</Button>}
                  {!c.current && r.edit && (
                    <Button onClick={() => go(wikiPath(p.title, 'edit', { version: c.version }))}>{t('wiki.revert')}</Button>
                  )}
                  {c.current && r.protect && (
                    <Button onClick={() => void protect(!p.protected)}>{p.protected ? t('wiki.unlock') : t('wiki.lock')}</Button>
                  )}
                  {c.current && r.rename && <Button onClick={() => go(wikiPath(p.title, 'rename'))}>{t('wiki.rename')}</Button>}
                  {c.current && r.delete && <Button onClick={() => setDeleting(true)}>{t('wiki.delete')}</Button>}
                  {r.viewEdits && <Button onClick={() => go(wikiPath(p.title, 'history'))}>{t('wiki.history')}</Button>}
                </SpaceBetween>
              }
              description={
                <SpaceBetween direction="horizontal" size="s">
                  <Link href={url(wikiPath(undefined, 'index'))}>{t('wiki.indexByTitle')}</Link>
                  <Link href={url(wikiPath(undefined, 'date_index'))}>{t('wiki.indexByDate')}</Link>
                  {p.protected && <Box variant="small">{t('wiki.protected')}</Box>}
                </SpaceBetween>
              }
            >
              {p.prettyTitle}
            </Header>
          }
        >
          <SpaceBetween size="l">
            {!c.current && (
              <Alert type="info">
                <SpaceBetween size="xs">
                  <Box>
                    {t('wiki.versionOf', { version: c.version, author: c.author ?? '-', time: formatTime(c.updatedOn) })}
                    {c.comments ? ` - ${c.comments}` : ''}
                  </Box>
                  <SpaceBetween direction="horizontal" size="s">
                    {c.previous !== null && (
                      <Link href={url(wikiPath(p.title, undefined, { version: c.previous }))}>{t('wiki.previous')}</Link>
                    )}
                    {c.previous !== null && (
                      <Link href={url(wikiPath(p.title, 'diff', { version: c.version }))}>{t('wiki.diff')}</Link>
                    )}
                    {c.next !== null && <Link href={url(wikiPath(p.title, undefined, { version: c.next }))}>{t('wiki.next')}</Link>}
                    <Link href={url(wikiPath(p.title))}>{t('wiki.current')}</Link>
                  </SpaceBetween>
                </SpaceBetween>
              </Alert>
            )}
            <Container>
              <WikiText html={data.html ?? ''} />
            </Container>
            <Container header={<Header variant="h2">{t('wiki.files')}</Header>}>
              <SpaceBetween size="s">
                {(data.attachments ?? []).length === 0 ? (
                  <Box color="text-body-secondary">{t('wiki.noFiles')}</Box>
                ) : (
                  (data.attachments ?? []).map((a) => (
                    <Box key={a.id}>
                      <Link href={attachmentPath(a)}>{a.filename}</Link>
                      {a.description ? ` - ${a.description}` : ''} ({size(a.filesize)}) {a.author ?? ''}, {formatTime(a.createdOn)}{' '}
                      <Button variant="inline-icon" iconName="download" ariaLabel={t('attachment.download')} href={downloadPath(a)} />
                      {r.deleteAttachments && (
                        <Button variant="inline-icon" iconName="remove" ariaLabel={t('attachment.delete')} onClick={() => deleteFile(a)} />
                      )}
                    </Box>
                  ))
                )}
                <Thumbnails attachments={data.attachments ?? []} settings={data.thumbnails} />
                {c.current && r.edit && (
                  <SpaceBetween direction="horizontal" size="s" alignItems="end">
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
                    {files.length > 0 && (
                      <Button loading={busy} onClick={() => void addFiles()}>
                        {t('wiki.addFiles')}
                      </Button>
                    )}
                  </SpaceBetween>
                )}
              </SpaceBetween>
            </Container>
          </SpaceBetween>
          {deleting && <DeleteModal data={data} onClose={() => setDeleting(false)} />}
        </ContentLayout>
      )}
    </Shell>
  );
}

/** Deleting a page: with pages below, Redmine asks what becomes of them. */
function DeleteModal({ data, onClose }: { data: PageData; onClose: () => void }) {
  const [descendants, setDescendants] = useState<number | null>((data.children ?? []).length > 0 ? (data.children ?? []).length : null);
  const [todo, setTodo] = useState('nullify');
  const [target, setTarget] = useState<string>('');
  const [error, setError] = useState<string | null>(null);
  const run = () => {
    setError(null);
    api
      .del(apiPath('page', data.page.title, descendants === null ? {} : { todo, reassign_to_id: todo === 'reassign' ? target : null }))
      .then(() => go(wikiPath(undefined, 'index')))
      .catch((e) => {
        if (e instanceof ApiError && e.key === 'error.wiki.children') {
          setDescendants(Math.max(1, (data.children ?? []).length)); // the choices below are shown
        } else {
          setError(errorText(e));
        }
      });
  };
  const candidates = data.parentCandidates.filter((c) => c.id !== data.page.id);
  return (
    <Modal
      visible
      onDismiss={onClose}
      header={t('wiki.deleteTitle', { title: data.page.prettyTitle })}
      footer={
        <Box float="right">
          <SpaceBetween direction="horizontal" size="xs">
            <Button variant="link" onClick={onClose}>
              {t('common.cancel')}
            </Button>
            <Button variant="primary" onClick={run} disabled={descendants !== null && todo === 'reassign' && target === ''}>
              {t('wiki.delete')}
            </Button>
          </SpaceBetween>
        </Box>
      }
    >
      <SpaceBetween size="m">
        {error && <Alert type="error">{error}</Alert>}
        {(data.children ?? []).length === 0 && descendants === null ? (
          <Box>{t('wiki.confirmDelete')}</Box>
        ) : (
          <>
            <Box>{t('wiki.hasChildren')}</Box>
            <RadioGroup
              value={todo}
              onChange={(e) => {
                setTodo(e.detail.value);
                if (descendants === null) setDescendants((data.children ?? []).length);
              }}
              items={[
                { value: 'nullify', label: t('wiki.todoNullify') },
                { value: 'destroy', label: t('wiki.todoDestroy') },
                { value: 'reassign', label: t('wiki.todoReassign') },
              ]}
            />
            {todo === 'reassign' && (
              <Select
                selectedOption={parentOptions(candidates).find((o) => o.value === target) ?? null}
                options={parentOptions(candidates).slice(1)}
                onChange={(e) => setTarget(e.detail.selectedOption.value ?? '')}
                placeholder={t('wiki.parent')}
              />
            )}
          </>
        )}
      </SpaceBetween>
    </Modal>
  );
}

// ---- edit -------------------------------------------------------------------------------------------

function EditPage({ title, initial }: { title: string; initial?: PageData }) {
  const version = param('version');
  const [data, setData] = useState<PageData | null>(initial ?? null);
  const [text, setText] = useState(initial?.text ?? '');
  const [comments, setComments] = useState('');
  const [parent, setParent] = useState<string>(param('parent') ?? '');
  const [removed, setRemoved] = useState<number[]>([]);
  const [files, setFiles] = useState<File[]>([]);
  const [error, setError] = useState<unknown>(null);
  const [saving, setSaving] = useState(false);
  const [flash, push] = useFlash();

  useEffect(() => {
    if (initial) {
      if (param('parent')) {
        const c = initial.parentCandidates.find((x) => x.title.toLowerCase() === param('parent')!.toLowerCase());
        setParent(c ? String(c.id) : '');
      }
      return;
    }
    api
      .get<PageData>(apiPath('page', title, { version }))
      .then((d) => {
        if (d.newPage) {
          setData(d);
          setText(d.text);
          return;
        }
        if (!d.rights.edit) {
          push('error', t('error.forbidden'));
          return;
        }
        setData(d);
        setText(d.text);
        setParent(d.page.parentId === null ? '' : String(d.page.parentId));
      })
      .catch((e) => push('error', errorText(e)));
  }, []);

  const current = data && !data.newPage && data.content ? data.page.version : null;
  const save = async () => {
    if (!data) return;
    setSaving(true);
    setError(null);
    const page: Record<string, unknown> = { text, comments };
    if (current !== null) page.version = String(current);
    if (data.newPage || data.rights.rename) page.parent_id = parent;
    if (removed.length > 0) page.deleted_attachment_ids = removed.map(String);
    try {
      if (files.length > 0) {
        const uploads = [];
        for (const f of files) {
          const u = await uploadFile(f);
          uploads.push({ token: u.token, filename: f.name });
        }
        page.uploads = uploads;
      }
      const r = await api.put<{ title: string; failedUploads: number }>(apiPath('page', data.page.title), { page });
      go(wikiPath(r.title));
    } catch (e) {
      setError(e);
      setSaving(false);
    }
  };

  const p = data?.page;
  const errorMessage =
    error instanceof ApiError && error.status === 409
      ? t('error.wiki.stale')
      : error instanceof ApiError && Object.keys(error.fields).length > 0
        ? t('wiki.invalid')
        : error
          ? errorText(error)
          : null;
  return (
    <Shell
      active="/projects"
      flash={flash}
      contentType="form"
      breadcrumbs={breadcrumbs(data?.project ?? null, p ? [{ text: p.prettyTitle, href: wikiPath(p.title) }] : [])}
    >
      {!data || !p ? (
        <Loading />
      ) : (
        <Form
          header={<Header variant="h1">{p.prettyTitle}</Header>}
          errorText={errorMessage}
          actions={
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" onClick={() => go(data.newPage ? wikiBase : wikiPath(p.title))}>
                {t('common.cancel')}
              </Button>
              <Button variant="primary" loading={saving} onClick={() => void save()}>
                {t('common.save')}
              </Button>
            </SpaceBetween>
          }
        >
          <Container>
            <SpaceBetween size="l">
              <FormField label={t('wiki.text')} errorText={fieldError(error, 'text')} stretch>
                <TextEditor value={text} onChange={setText} rows={20} ariaLabel={t('wiki.text')} project={identifier} />
              </FormField>
              {(data.newPage || data.rights.rename) && data.parentCandidates.length > 0 && (
                <FormField label={t('wiki.parent')} errorText={fieldError(error, 'parent_title')}>
                  <Select
                    selectedOption={parentOptions(data.parentCandidates).find((o) => o.value === parent) ?? null}
                    options={parentOptions(data.parentCandidates)}
                    onChange={(e) => setParent(e.detail.selectedOption.value ?? '')}
                  />
                </FormField>
              )}
              <FormField label={t('wiki.comments')} errorText={fieldError(error, 'comments')} stretch>
                <Input value={comments} onChange={(e) => setComments(e.detail.value)} />
              </FormField>
              {(data.attachments ?? []).length > 0 && data.rights.deleteAttachments && (
                <FormField label={t('wiki.deleteFiles')}>
                  <SpaceBetween size="xxs">
                    {(data.attachments ?? []).map((a) => (
                      <Checkbox
                        key={a.id}
                        checked={removed.includes(a.id)}
                        onChange={(e) => setRemoved((l) => (e.detail.checked ? [...l, a.id] : l.filter((x) => x !== a.id)))}
                      >
                        {a.filename}
                      </Checkbox>
                    ))}
                  </SpaceBetween>
                </FormField>
              )}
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

// ---- history and diff -----------------------------------------------------------------------------

interface HistoryData {
  project: WikiProject;
  page: PageRow;
  versions: { version: number; author: string | null; comments: string | null; updatedOn: string | null }[];
  total: number;
  limit: number;
  rights: Rights;
}

function HistoryPage({ title }: { title: string }) {
  const offset = Number(param('offset') ?? '0') || 0;
  const [data, setData] = useState<HistoryData | null>(null);
  const [to, setTo] = useState<number | null>(null);
  const [from, setFrom] = useState<number | null>(null);
  const [flash, push] = useFlash();
  const load = () =>
    api
      .get<HistoryData>(apiPath('history', title, { offset }))
      .then((d) => {
        setData(d);
        setTo(d.versions[0]?.version ?? null);
        setFrom(d.versions[1]?.version ?? null);
      })
      .catch((e) => push('error', errorText(e)));
  useEffect(() => {
    void load();
  }, []);
  const removeVersion = (v: number) => {
    if (!data || !window.confirm(t('wiki.confirmDeleteVersion', { version: v }))) return;
    api
      .del(apiPath('version', data.page.title, { version: v }))
      .then(() => (data.total <= 1 ? go(wikiPath(undefined, 'index')) : load()))
      .catch((e) => push('error', errorText(e)));
  };
  const p = data?.page;
  return (
    <Shell
      active="/projects"
      flash={flash}
      contentType="table"
      breadcrumbs={breadcrumbs(data?.project ?? null, p ? [{ text: p.prettyTitle, href: wikiPath(p.title) }] : [])}
    >
      {!data || !p ? (
        <Loading />
      ) : (
        <Table
          header={
            <Header
              variant="h1"
              counter={`(${data.total})`}
              actions={
                <Button
                  disabled={to === null || from === null || to === from}
                  onClick={() => go(wikiPath(p.title, 'diff', { version: to, version_from: from }))}
                >
                  {t('wiki.viewDiff')}
                </Button>
              }
            >
              {t('wiki.historyOf', { title: p.prettyTitle })}
            </Header>
          }
          items={data.versions}
          trackBy="version"
          columnDefinitions={[
            {
              id: 'version',
              header: '#',
              cell: (v) => <Link href={url(wikiPath(p.title, undefined, { version: v.version }))}>{v.version}</Link>,
            },
            {
              id: 'to',
              header: t('wiki.diffTo'),
              cell: (v) => <input type="radio" name="to" aria-label={`to ${v.version}`} checked={to === v.version} onChange={() => setTo(v.version)} />,
            },
            {
              id: 'from',
              header: t('wiki.diffFrom'),
              cell: (v) => (
                <input type="radio" name="from" aria-label={`from ${v.version}`} checked={from === v.version} onChange={() => setFrom(v.version)} />
              ),
            },
            { id: 'updated', header: t('field.updatedOn'), cell: (v) => formatTime(v.updatedOn) },
            { id: 'author', header: t('field.author'), cell: (v) => v.author ?? '' },
            { id: 'comments', header: t('wiki.comments'), cell: (v) => v.comments ?? '' },
            {
              id: 'actions',
              header: '',
              cell: (v) => (
                <SpaceBetween direction="horizontal" size="xs">
                  {data.rights.edit && v.version !== p.version && (
                    <Link href={url(wikiPath(p.title, 'edit', { version: v.version }))}>{t('wiki.revert')}</Link>
                  )}
                  {data.rights.delete && <Link onFollow={() => removeVersion(v.version)}>{t('wiki.delete')}</Link>}
                </SpaceBetween>
              ),
            },
          ]}
          footer={
            data.total > data.limit ? (
              <SpaceBetween direction="horizontal" size="s">
                {offset > 0 && (
                  <Link href={url(wikiPath(p.title, 'history', { offset: Math.max(0, offset - data.limit) }))}>{t('wiki.newer')}</Link>
                )}
                {offset + data.limit < data.total && (
                  <Link href={url(wikiPath(p.title, 'history', { offset: offset + data.limit }))}>{t('wiki.older')}</Link>
                )}
              </SpaceBetween>
            ) : undefined
          }
        />
      )}
    </Shell>
  );
}

interface DiffData {
  project: WikiProject;
  page: PageRow;
  to: { version: number; author: string | null; updatedOn: string | null };
  from: { version: number; author: string | null; updatedOn: string | null };
  html: string;
}

function DiffPage({ title }: { title: string }) {
  const [data, setData] = useState<DiffData | null>(null);
  const [flash, push] = useFlash();
  useEffect(() => {
    api
      .get<DiffData>(apiPath('diff', title, { version: param('version'), version_from: param('version_from') }))
      .then(setData)
      .catch((e) => push('error', errorText(e)));
  }, []);
  const p = data?.page;
  const versionLink = (v: { version: number; author: string | null; updatedOn: string | null }) => (
    <>
      <Link href={url(wikiPath(p!.title, undefined, { version: v.version }))}>{t('wiki.versionN', { version: v.version })}</Link>{' '}
      ({v.author ?? '-'}, {formatTime(v.updatedOn)})
    </>
  );
  return (
    <Shell
      active="/projects"
      flash={flash}
      breadcrumbs={breadcrumbs(data?.project ?? null, p ? [{ text: p.prettyTitle, href: wikiPath(p.title) }] : [])}
    >
      {!data || !p ? (
        <Loading />
      ) : (
        <ContentLayout
          header={
            <Header variant="h1" description={<>{versionLink(data.from)} → {versionLink(data.to)}</>}>
              {p.prettyTitle}
            </Header>
          }
        >
          <Container>
            <div className="ttkt-wiki-diff" dangerouslySetInnerHTML={{ __html: data.html }} />
          </Container>
        </ContentLayout>
      )}
    </Shell>
  );
}

// ---- rename -----------------------------------------------------------------------------------------

function RenamePage({ title }: { title: string }) {
  const [data, setData] = useState<PageData | null>(null);
  const [newTitle, setNewTitle] = useState('');
  const [redirect, setRedirect] = useState(true);
  const [start, setStart] = useState(false);
  const [parent, setParent] = useState('');
  const [wikiId, setWikiId] = useState('');
  const [error, setError] = useState<unknown>(null);
  const [saving, setSaving] = useState(false);
  const [flash, push] = useFlash();
  useEffect(() => {
    api
      .get<PageData>(apiPath('page', title))
      .then((d) => {
        if (d.newPage) throw new ApiError(404, 'error.notFound');
        setData(d);
        setNewTitle(d.page.prettyTitle);
        setStart(Boolean(d.isStartPage));
        setParent(d.page.parentId === null ? '' : String(d.page.parentId));
      })
      .catch((e) => push('error', errorText(e)));
  }, []);
  const p = data?.page;
  const save = () => {
    if (!data || !p) return;
    setSaving(true);
    setError(null);
    const page: Record<string, unknown> = { title: newTitle, parent_id: parent, redirect_existing_links: redirect ? '1' : '0' };
    if (data.rights.manage && !data.isStartPage) page.is_start_page = start ? '1' : '0';
    if (wikiId) page.wiki_id = wikiId;
    const moved = data.wikis?.find((w) => String(w.id) === wikiId && w.projectId !== data.project.id);
    api
      .post<{ title: string }>(apiPath('rename', p.title), { page })
      .then((r) => {
        if (moved) {
          void api.get<{ projects: { id: number; identifier: string }[] }>('/api/projects').then((ps) => {
            const target = ps.projects.find((x) => x.id === moved.projectId);
            go(target ? `${projectPath(target.identifier)}/wiki/${encodeURIComponent(r.title)}` : wikiBase);
          });
        } else {
          go(wikiPath(r.title));
        }
      })
      .catch((e) => {
        setError(e);
        setSaving(false);
      });
  };
  const wikis: SelectProps.Option[] = (data?.wikis ?? []).map((w) => ({ value: String(w.id), label: w.name }));
  const currentWiki = data?.wikis?.find((w) => w.projectId === data.project.id);
  return (
    <Shell
      active="/projects"
      flash={flash}
      contentType="form"
      breadcrumbs={breadcrumbs(data?.project ?? null, p ? [{ text: p.prettyTitle, href: wikiPath(p.title) }] : [])}
    >
      {!data || !p ? (
        <Loading />
      ) : (
        <Form
          header={<Header variant="h1">{t('wiki.renameTitle', { title: p.prettyTitle })}</Header>}
          errorText={error instanceof ApiError && Object.keys(error.fields).length > 0 ? t('wiki.invalid') : error ? errorText(error) : null}
          actions={
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" onClick={() => go(wikiPath(p.title))}>
                {t('common.cancel')}
              </Button>
              <Button variant="primary" loading={saving} onClick={save}>
                {t('wiki.rename')}
              </Button>
            </SpaceBetween>
          }
        >
          <Container>
            <SpaceBetween size="l">
              <FormField label={t('wiki.pageTitle')} errorText={fieldError(error, 'title')}>
                <Input value={newTitle} onChange={(e) => setNewTitle(e.detail.value)} />
              </FormField>
              {data.rights.manage && (
                <Checkbox checked={start} disabled={data.isStartPage} onChange={(e) => setStart(e.detail.checked)}>
                  {t('wiki.startPage')}
                </Checkbox>
              )}
              <Checkbox checked={redirect} onChange={(e) => setRedirect(e.detail.checked)}>
                {t('wiki.redirectExisting')}
              </Checkbox>
              {wikis.length > 1 && (
                <FormField label={t('field.project')}>
                  <Select
                    selectedOption={wikis.find((o) => o.value === (wikiId || String(currentWiki?.id ?? ''))) ?? null}
                    options={wikis}
                    onChange={(e) => setWikiId(e.detail.selectedOption.value ?? '')}
                  />
                </FormField>
              )}
              <FormField label={t('wiki.parent')} errorText={fieldError(error, 'parent_title')}>
                <Select
                  selectedOption={parentOptions(data.parentCandidates).find((o) => o.value === parent) ?? null}
                  options={parentOptions(data.parentCandidates)}
                  onChange={(e) => setParent(e.detail.selectedOption.value ?? '')}
                />
              </FormField>
            </SpaceBetween>
          </Container>
        </Form>
      )}
    </Shell>
  );
}

// ---- index ------------------------------------------------------------------------------------------

interface IndexData {
  project: WikiProject;
  pages: PageRow[];
  rights: Rights;
}

function IndexPage({ byDate }: { byDate: boolean }) {
  const [data, setData] = useState<IndexData | null>(null);
  const [newTitle, setNewTitle] = useState('');
  const [flash, push] = useFlash();
  useEffect(() => {
    api
      .get<IndexData>(`/api/wiki/${encodeURIComponent(identifier)}/pages`)
      .then(setData)
      .catch((e) => push('error', errorText(e)));
  }, []);

  // pages by parent; a page whose parent is not in the wiki is a root (as Redmine's index)
  const pages = data?.pages ?? [];
  const isRoot = (p: PageRow) => p.parentId === null || !pages.some((x) => x.id === p.parentId);
  const tree = (parentId: number | null, depth: number): ReactNode[] =>
    pages
      .filter((p) => (parentId === null ? isRoot(p) : p.parentId === parentId))
      .flatMap((p) => [
        <div key={p.id} className="ttkt-wiki-index" style={{ paddingLeft: `${depth * 20}px` }}>
          <Link href={url(wikiPath(p.title))}>{p.prettyTitle}</Link>
        </div>,
        ...tree(p.id, depth + 1),
      ]);

  const byDay = new Map<string, PageRow[]>();
  [...(data?.pages ?? [])]
    .sort((a, b) => (b.updatedOn ?? '').localeCompare(a.updatedOn ?? ''))
    .forEach((p) => {
      const day = p.updatedOn ? new Date(p.updatedOn).toLocaleDateString(boot.locale) : '-';
      byDay.set(day, [...(byDay.get(day) ?? []), p]);
    });

  return (
    <Shell active="/projects" flash={flash} breadcrumbs={breadcrumbs(data?.project ?? null)}>
      {!data ? (
        <Loading />
      ) : (
        <ContentLayout
          header={
            <Header
              variant="h1"
              actions={
                data.rights.edit ? (
                  <SpaceBetween direction="horizontal" size="xs" alignItems="center">
                    <Input value={newTitle} placeholder={t('wiki.pageTitle')} onChange={(e) => setNewTitle(e.detail.value)} />
                    <Button disabled={newTitle.trim() === ''} onClick={() => go(wikiPath(newTitle.trim()))}>
                      {t('wiki.newPage')}
                    </Button>
                  </SpaceBetween>
                ) : undefined
              }
            >
              {t('wiki.title')}
            </Header>
          }
        >
          <Tabs
            activeTabId={byDate ? 'date' : 'title'}
            onChange={(e) => go(wikiPath(undefined, e.detail.activeTabId === 'date' ? 'date_index' : 'index'))}
            tabs={[
              {
                id: 'title',
                label: t('wiki.indexByTitle'),
                content: (
                  <Container>
                    {data.pages.length === 0 ? <Box color="text-body-secondary">{t('wiki.noPages')}</Box> : <SpaceBetween size="xxs">{tree(null, 0)}</SpaceBetween>}
                  </Container>
                ),
              },
              {
                id: 'date',
                label: t('wiki.indexByDate'),
                content: (
                  <Container>
                    <SpaceBetween size="m">
                      {[...byDay.entries()].map(([day, pages]) => (
                        <SpaceBetween key={day} size="xxs">
                          <Box variant="h3">{day}</Box>
                          {pages.map((p) => (
                            <Link key={p.id} href={url(wikiPath(p.title))}>
                              {p.prettyTitle}
                            </Link>
                          ))}
                        </SpaceBetween>
                      ))}
                    </SpaceBetween>
                  </Container>
                ),
              },
            ]}
          />
        </ContentLayout>
      )}
    </Shell>
  );
}

function WikiPage() {
  const r = route();
  switch (r.view) {
    case 'index':
      return <IndexPage byDate={false} />;
    case 'date_index':
      return <IndexPage byDate />;
    case 'edit':
      return <EditPage title={r.title} />;
    case 'history':
      return <HistoryPage title={r.title} />;
    case 'diff':
      return <DiffPage title={r.title} />;
    case 'rename':
      return <RenamePage title={r.title} />;
    default:
      return <ShowPage title={r.title} />;
  }
}

mount(<WikiPage />);
