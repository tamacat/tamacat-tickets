// Forums (T-602): Redmine's /projects/{id}/boards[/{board}], /boards/{board}/topics/new,
// /boards/{board}/topics/{id}[/edit] and the board forms /projects/{id}/boards/new, /projects/{id}/boards/{board}/edit.
import { useEffect, useRef, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import FileUpload from '@cloudscape-design/components/file-upload';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Grid from '@cloudscape-design/components/grid';
import Header from '@cloudscape-design/components/header';
import Icon from '@cloudscape-design/components/icon';
import Input from '@cloudscape-design/components/input';
import Link from '@cloudscape-design/components/link';
import Multiselect from '@cloudscape-design/components/multiselect';
import Pagination from '@cloudscape-design/components/pagination';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import Table from '@cloudscape-design/components/table';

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

interface Board {
  id: number;
  name: string;
  description: string;
  topicsCount: number;
  messagesCount: number;
  parentId: number | null;
  position: number | null;
  level?: number;
}

interface LastMessage {
  id: number;
  boardId: number;
  topicId: number;
  subject: string;
  author: string | null;
  createdOn: string | null;
}

interface Topic {
  id: number;
  boardId: number;
  parentId: number | null;
  subject: string;
  repliesCount: number;
  locked: boolean;
  sticky: boolean;
  authorId: number | null;
  author: string | null;
  createdOn: string | null;
  updatedOn: string | null;
  lastReply?: LastMessage | null;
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

interface Message extends Topic {
  content: string;
  html: string;
  attachments: Attachment[];
  editable: boolean;
  destroyable: boolean;
  reaction?: Reaction;
}

interface Watcher {
  id: number;
  name: string;
  group: boolean;
}

interface TopicData {
  board: Board;
  project: ProjectRef;
  topic: Message;
  replies: Message[];
  replyCount: number;
  page: number;
  perPage: number;
  thumbnails: ThumbnailSettings;
  watching: boolean;
  rights: {
    reply: boolean;
    edit: boolean;
    delete: boolean;
    editMessages: boolean;
    watch: boolean;
    addWatchers: boolean;
    deleteWatchers: boolean;
    deleteAttachments: boolean;
  };
  watchers: Watcher[] | null;
  watcherCandidates?: Watcher[];
  boards?: Board[];
}

const boardPath = (project: string, id: number) => `${projectPath(project)}/boards/${id}`;
const topicPath = (board: number, topic: number, reply?: number) =>
  `/boards/${board}/topics/${topic}${reply ? `?r=${reply}#message-${reply}` : ''}`;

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
  if (!project) return [{ text: t('nav.projects'), href: '/projects' }];
  return [
    { text: t('nav.projects'), href: '/projects' },
    { text: project.name, href: projectPath(project.identifier) },
    { text: t('board.plural'), href: `${projectPath(project.identifier)}/boards` },
    ...extra,
  ];
}

/** The boards as options, indented by level (boards_options_for_select). */
function boardOptions(boards: Board[]) {
  return boards.map((b) => ({ value: String(b.id), label: `${'  '.repeat(b.level ?? 0)}${(b.level ?? 0) > 0 ? '» ' : ''}${b.name}` }));
}

function LastLine({ m }: { m: LastMessage }) {
  return (
    <SpaceBetween size="xxxs">
      <Box variant="small" color="text-body-secondary">
        {t('news.addedBy', { author: m.author ?? '', time: formatTime(m.createdOn) })}
      </Box>
      <Link href={url(topicPath(m.boardId, m.topicId, m.id !== m.topicId ? m.id : undefined))}>{m.subject}</Link>
    </SpaceBetween>
  );
}

function fileUploadStrings() {
  return {
    uploadButtonText: () => t('attachment.choose'),
    dropzoneText: () => t('attachment.drop'),
    removeFileAriaLabel: (i: number) => `${t('attachment.remove')} ${i + 1}`,
    limitShowFewer: t('attachment.fewer'),
    limitShowMore: t('attachment.more'),
    errorIconAriaLabel: t('error.internal'),
  };
}

async function uploads(files: File[]) {
  const out = [];
  for (const f of files) {
    const u = await uploadFile(f);
    out.push({ token: u.token, filename: f.name });
  }
  return out;
}

// ---- the boards of a project --------------------------------------------------------------------

function IndexPage({ project }: { project: string }) {
  const [data, setData] = useState<{ project: ProjectRef; boards: (Board & { lastMessage: LastMessage | null })[]; manage: boolean } | null>(null);
  const [flash, push] = useFlash();
  useEffect(() => {
    api
      .get<typeof data>(`/api/boards?project=${encodeURIComponent(project)}`)
      .then(setData)
      .catch((e) => push('error', errorText(e)));
  }, []);
  // BoardsController#index: the board itself when there is only one
  if (data && data.boards.length === 1) return <BoardPage project={project} id={data.boards[0].id} />;
  return (
    <Shell active="/projects" flash={flash} breadcrumbs={crumbs(data?.project)}>
      {!data ? (
        <Loading />
      ) : (
        <Table
          variant="full-page"
          items={data.boards}
          header={
            <Header
              variant="h1"
              actions={
                data.manage && (
                  <Button iconName="settings" href={url(`${projectPath(project)}/settings/boards`)}>
                    {t('settings.title')}
                  </Button>
                )
              }
            >
              {t('board.plural')}
            </Header>
          }
          empty={<Box color="text-body-secondary">{t('common.noData')}</Box>}
          columnDefinitions={[
            {
              id: 'name',
              header: t('board.board'),
              cell: (b) => (
                <div style={{ paddingLeft: `${(b.level ?? 0) * 16}px` }}>
                  <Link href={url(boardPath(project, b.id))}>{b.name}</Link>
                  <Box variant="small" display="block" color="text-body-secondary">
                    {b.description}
                  </Box>
                </div>
              ),
            },
            { id: 'topics', header: t('board.topics'), cell: (b) => b.topicsCount },
            { id: 'messages', header: t('board.messages'), cell: (b) => b.messagesCount },
            { id: 'last', header: t('board.lastMessage'), cell: (b) => (b.lastMessage ? <LastLine m={b.lastMessage} /> : '') },
          ]}
        />
      )}
    </Shell>
  );
}

// ---- a board: its topics ------------------------------------------------------------------------

interface BoardData {
  board: Board;
  project: ProjectRef;
  topics: Topic[];
  total: number;
  page: number;
  perPage: number;
  sort: string;
  desc: boolean;
  watching: boolean;
  rights: { add: boolean; edit: boolean; manage: boolean; watch: boolean };
}

function BoardPage({ project, id }: { project: string; id: number }) {
  const [data, setData] = useState<BoardData | null>(null);
  const [query, setQuery] = useState({ page: 1, sort: 'updated_on', desc: true });
  const [flash, push] = useFlash();
  const load = () =>
    api
      .get<BoardData>(`/api/boards/${id}?page=${query.page}&sort=${query.sort}&desc=${query.desc}`)
      .then(setData)
      .catch((e) => push('error', errorText(e)));
  useEffect(() => {
    void load();
  }, [query]);
  const watch = (flag: boolean) =>
    api
      .post(`/api/boards/${id}/watch`, { watch: flag })
      .then(load)
      .catch((e) => push('error', errorText(e)));
  return (
    <Shell active="/projects" flash={flash} breadcrumbs={crumbs(data?.project, data ? [{ text: data.board.name, href: boardPath(project, id) }] : [])}>
      {!data ? (
        <Loading />
      ) : (
        <Table
          variant="full-page"
          items={data.topics}
          sortingColumn={{ sortingField: data.sort }}
          sortingDescending={data.desc}
          onSortingChange={(e) =>
            setQuery({ page: 1, sort: e.detail.sortingColumn.sortingField ?? 'updated_on', desc: e.detail.isDescending ?? true })
          }
          header={
            <Header
              variant="h1"
              description={data.board.description}
              counter={`(${data.total})`}
              actions={
                <SpaceBetween direction="horizontal" size="xs">
                  {data.rights.watch && !boot.readOnly && (
                    <Button iconName={data.watching ? 'star-filled' : 'star'} onClick={() => void watch(!data.watching)}>
                      {t(data.watching ? 'news.unwatch' : 'news.watch')}
                    </Button>
                  )}
                  {data.rights.manage && (
                    <Button iconName="settings" href={url(`${projectPath(project)}/settings/boards`)}>
                      {t('settings.title')}
                    </Button>
                  )}
                  {data.rights.add && !boot.readOnly && (
                    <Button variant="primary" href={url(`/boards/${id}/topics/new`)}>
                      {t('board.newMessage')}
                    </Button>
                  )}
                </SpaceBetween>
              }
            >
              {data.board.name}
            </Header>
          }
          empty={<Box color="text-body-secondary">{t('common.noData')}</Box>}
          pagination={
            data.total > data.perPage && (
              <Pagination
                currentPageIndex={data.page}
                pagesCount={Math.ceil(data.total / data.perPage)}
                onChange={(e) => setQuery({ ...query, page: e.detail.currentPageIndex })}
              />
            )
          }
          columnDefinitions={[
            {
              id: 'subject',
              header: t('board.subject'),
              cell: (m) => (
                <SpaceBetween direction="horizontal" size="xxs" alignItems="center">
                  {m.sticky && <Icon name="angle-right-double" alt={t('board.sticky')} />}
                  {m.locked && <Icon name="lock-private" alt={t('board.locked')} />}
                  <Link href={url(topicPath(id, m.id))}>{m.subject}</Link>
                </SpaceBetween>
              ),
            },
            { id: 'author', header: t('field.author'), cell: (m) => m.author ?? '' },
            { id: 'created_on', sortingField: 'created_on', header: t('field.createdOn'), cell: (m) => formatTime(m.createdOn) },
            { id: 'replies', sortingField: 'replies', header: t('board.replies'), cell: (m) => m.repliesCount },
            {
              id: 'updated_on',
              sortingField: 'updated_on',
              header: t('board.lastMessage'),
              cell: (m) => (m.lastReply ? <LastLine m={m.lastReply} /> : ''),
            },
          ]}
        />
      )}
    </Shell>
  );
}

// ---- a topic and its replies --------------------------------------------------------------------

function MessageBlock(props: {
  m: Message;
  data: TopicData;
  onQuote: (m: Message) => void;
  onDelete: (m: Message) => void;
  onDeleteFile: (a: Attachment) => void;
  push: (type: 'error', m: string) => void;
  reply: boolean;
}) {
  const { m, data } = props;
  return (
    <SpaceBetween size="xs">
      {props.reply && (
        <SpaceBetween direction="horizontal" size="xs" alignItems="center">
          <Link href={url(topicPath(data.board.id, data.topic.id, m.id))}>{m.subject}</Link>
          <Box variant="small" color="text-body-secondary">
            {t('news.addedBy', { author: m.author ?? '', time: formatTime(m.createdOn) })}
          </Box>
          {data.rights.reply && !boot.readOnly && (
            <Button variant="inline-link" onClick={() => props.onQuote(m)}>{t('board.quote')}</Button>
          )}
          {m.editable && !boot.readOnly && (
            <Button variant="inline-icon" iconName="edit" ariaLabel={t('common.edit')} href={url(`/boards/${data.board.id}/topics/${m.id}/edit`)} />
          )}
          {m.destroyable && !boot.readOnly && (
            <Button variant="inline-icon" iconName="remove" ariaLabel={t('common.delete')} onClick={() => props.onDelete(m)} />
          )}
        </SpaceBetween>
      )}
      <WikiText html={m.html} />
      {m.attachments.length > 0 && (
        <SpaceBetween size="xxs">
          {m.attachments.map((a) => (
            <Box key={a.id}>
              <Link href={attachmentPath(a)}>{a.filename}</Link>
              {a.description ? ` - ${a.description}` : ''} ({size(a.filesize)}){' '}
              <Button variant="inline-icon" iconName="download" ariaLabel={t('attachment.download')} href={downloadPath(a)} />
              {data.rights.deleteAttachments && !boot.readOnly && (
                <Button variant="inline-icon" iconName="remove" ariaLabel={t('attachment.delete')} onClick={() => props.onDeleteFile(a)} />
              )}
            </Box>
          ))}
          <Thumbnails attachments={m.attachments} settings={data.thumbnails} />
        </SpaceBetween>
      )}
      {m.reaction && <ReactionButton objectType="Message" objectId={m.id} reaction={m.reaction} onError={(x) => props.push('error', x)} />}
    </SpaceBetween>
  );
}

function TopicPage({ board, id }: { board: number; id: number }) {
  const params = new URLSearchParams(window.location.search);
  const [page, setPage] = useState<number | null>(params.get('page') ? Number(params.get('page')) : null);
  const [data, setData] = useState<TopicData | null>(null);
  const [flash, push] = useFlash();
  const [subject, setSubject] = useState('');
  const [content, setContent] = useState('');
  const [files, setFiles] = useState<File[]>([]);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const [selected, setSelected] = useState<string[]>([]);
  const form = useRef<HTMLDivElement>(null);

  const load = () => {
    const q = page !== null ? `?page=${page}` : params.get('r') ? `?r=${params.get('r')}` : '';
    return api
      .get<TopicData>(`/api/boards/${board}/topics/${id}${q}`)
      .then((d) => {
        setData(d);
        setSubject((s) => s || `RE: ${d.topic.subject}`);
        if (d.topic.id !== id) window.history.replaceState(null, '', url(topicPath(board, d.topic.id, id)));
        const anchor = window.location.hash;
        if (anchor) setTimeout(() => document.getElementById(anchor.substring(1))?.scrollIntoView(), 0);
      })
      .catch((e) => push('error', errorText(e)));
  };
  useEffect(() => {
    void load();
  }, [page]);

  const tp = data?.topic;
  const watch = (flag: boolean) =>
    api
      .post(`/api/boards/${board}/topics/${tp!.id}/watch`, { watch: flag })
      .then(load)
      .catch((e) => push('error', errorText(e)));
  const destroy = (m: Message) => {
    if (!window.confirm(t('news.confirmDelete'))) return;
    api
      .del<{ topic: number | null }>(`/api/boards/${board}/topics/${m.id}`)
      .then((r) => {
        sessionStorage.setItem(NEXT_FLASH, t('common.deleted'));
        go(r.topic ? topicPath(board, r.topic) : boardPath(data!.project.identifier, board));
      })
      .catch((e) => push('error', errorText(e)));
  };
  const deleteFile = (a: Attachment) => {
    if (!window.confirm(t('attachment.confirmDelete', { name: a.filename }))) return;
    api
      .del(`/api/attachments/${a.id}`)
      .then(load)
      .catch((e) => push('error', errorText(e)));
  };
  const quote = (m: Message) =>
    api
      .get<{ subject: string; content: string }>(`/api/boards/${board}/topics/${m.id}/quote`)
      .then((q) => {
        setSubject(q.subject);
        setContent(q.content);
        form.current?.scrollIntoView();
      })
      .catch((e) => push('error', errorText(e)));
  const reply = async () => {
    setBusy(true);
    setError(null);
    try {
      const r = await api.post<{ id: number; topic: number }>(`/api/boards/${board}/topics/${tp!.id}/replies`, {
        reply: { subject, content, uploads: await uploads(files) },
      });
      sessionStorage.setItem(NEXT_FLASH, t('common.created'));
      window.location.href = url(topicPath(board, r.topic, r.id));
    } catch (e) {
      setError(e);
      setBusy(false);
    }
  };

  return (
    <Shell
      active="/projects"
      flash={flash}
      breadcrumbs={crumbs(data?.project, data ? [{ text: data.board.name, href: boardPath(data.project.identifier, board) }] : [])}
    >
      {!data || !tp ? (
        <Loading />
      ) : (
        <ContentLayout
          header={
            <Header
              variant="h1"
              description={t('news.addedBy', { author: tp.author ?? '', time: formatTime(tp.createdOn) })}
              actions={
                <SpaceBetween direction="horizontal" size="xs">
                  {data.rights.watch && !boot.readOnly && (
                    <Button iconName={data.watching ? 'star-filled' : 'star'} onClick={() => void watch(!data.watching)}>
                      {t(data.watching ? 'news.unwatch' : 'news.watch')}
                    </Button>
                  )}
                  {data.rights.reply && !boot.readOnly && <Button onClick={() => void quote(tp)}>{t('board.quote')}</Button>}
                  {tp.editable && !boot.readOnly && <Button href={url(`/boards/${board}/topics/${tp.id}/edit`)}>{t('common.edit')}</Button>}
                  {tp.destroyable && !boot.readOnly && <Button onClick={() => destroy(tp)}>{t('common.delete')}</Button>}
                </SpaceBetween>
              }
            >
              <SpaceBetween direction="horizontal" size="xs" alignItems="center">
                {tp.locked && <Icon name="lock-private" alt={t('board.locked')} />}
                <span>{tp.subject}</span>
              </SpaceBetween>
            </Header>
          }
        >
          <Grid gridDefinition={[{ colspan: { default: 12, l: 9 } }, { colspan: { default: 12, l: 3 } }]}>
            <SpaceBetween size="l">
              <Container>
                <MessageBlock m={tp} data={data} onQuote={quote} onDelete={destroy} onDeleteFile={deleteFile} push={push} reply={false} />
              </Container>
              {data.replyCount > 0 && (
                <Container header={<Header variant="h2" counter={`(${data.replyCount})`}>{t('board.replies')}</Header>}>
                  <SpaceBetween size="l">
                    {data.replies.map((m) => (
                      <div key={m.id} id={`message-${m.id}`}>
                        <MessageBlock m={m} data={data} onQuote={quote} onDelete={destroy} onDeleteFile={deleteFile} push={push} reply />
                      </div>
                    ))}
                    {data.replyCount > data.perPage && (
                      <Pagination
                        currentPageIndex={data.page}
                        pagesCount={Math.ceil(data.replyCount / data.perPage)}
                        onChange={(e) => setPage(e.detail.currentPageIndex)}
                      />
                    )}
                  </SpaceBetween>
                </Container>
              )}
              {data.rights.reply && !boot.readOnly && (
                <div ref={form}>
                  <Form
                    header={<Header variant="h2">{t('board.reply')}</Header>}
                    errorText={error instanceof ApiError && Object.keys(error.fields).length > 0 ? t('board.invalid') : error ? errorText(error) : null}
                    actions={
                      <Button variant="primary" loading={busy} onClick={() => void reply()}>
                        {t('board.submit')}
                      </Button>
                    }
                  >
                    <Container>
                      <SpaceBetween size="m">
                        <FormField label={t('board.subject')} errorText={fieldError(error, 'subject')} stretch>
                          <Input value={subject} onChange={(e) => setSubject(e.detail.value)} />
                        </FormField>
                        <FormField label={t('board.content')} errorText={fieldError(error, 'content') ?? fieldError(error, 'base')} stretch>
                          <TextEditor value={content} onChange={setContent} rows={10} ariaLabel={t('board.content')} project={data.project.identifier} />
                        </FormField>
                        <FormField label={t('wiki.files')}>
                          <FileUpload multiple value={files} onChange={(e) => setFiles(e.detail.value)} showFileSize i18nStrings={fileUploadStrings()} />
                        </FormField>
                      </SpaceBetween>
                    </Container>
                  </Form>
                </div>
              )}
            </SpaceBetween>
            {data.watchers ? (
              <Container header={<Header variant="h3" counter={`(${data.watchers.length})`}>{t('issue.watchers')}</Header>}>
                <SpaceBetween size="xs">
                  {data.watchers.length === 0 ? (
                    <Box color="text-body-secondary">-</Box>
                  ) : (
                    data.watchers.map((w) => (
                      <SpaceBetween key={w.id} direction="horizontal" size="xxs" alignItems="center">
                        <Box>{w.name}</Box>
                        {data.rights.deleteWatchers && !boot.readOnly && (
                          <Button
                            variant="inline-icon"
                            iconName="remove"
                            ariaLabel={t('watch.remove')}
                            onClick={() =>
                              api
                                .del(`/api/boards/${board}/topics/${tp.id}/watchers/${w.id}`)
                                .then(load)
                                .catch((e) => push('error', errorText(e)))
                            }
                          />
                        )}
                      </SpaceBetween>
                    ))
                  )}
                  {data.rights.addWatchers && !boot.readOnly && (data.watcherCandidates ?? []).length > 0 && (
                    <>
                      <Multiselect
                        selectedOptions={(data.watcherCandidates ?? [])
                          .filter((c) => selected.includes(String(c.id)))
                          .map((c) => ({ value: String(c.id), label: c.name }))}
                        options={(data.watcherCandidates ?? []).map((c) => ({
                          value: String(c.id),
                          label: c.name,
                          tags: c.group ? [t('watch.group')] : undefined,
                        }))}
                        placeholder={t('watch.add')}
                        filteringType="auto"
                        onChange={(e) => setSelected(e.detail.selectedOptions.map((o) => o.value ?? ''))}
                      />
                      {selected.length > 0 && (
                        <Button
                          onClick={() =>
                            api
                              .post(`/api/boards/${board}/topics/${tp.id}/watchers`, { user_ids: selected.map(Number) })
                              .then(() => {
                                setSelected([]);
                                return load();
                              })
                              .catch((e) => push('error', errorText(e)))
                          }
                        >
                          {t('common.add')}
                        </Button>
                      )}
                    </>
                  )}
                </SpaceBetween>
              </Container>
            ) : (
              <div />
            )}
          </Grid>
        </ContentLayout>
      )}
    </Shell>
  );
}

// ---- new and edit message -----------------------------------------------------------------------

function MessageForm({ board, id }: { board: number; id?: number }) {
  const [data, setData] = useState<BoardData | null>(null);
  const [topic, setTopic] = useState<TopicData | null>(null);
  const [message, setMessage] = useState<Message | null>(null);
  const [subject, setSubject] = useState('');
  const [content, setContent] = useState('');
  const [sticky, setSticky] = useState(false);
  const [locked, setLocked] = useState(false);
  const [target, setTarget] = useState(String(board));
  const [files, setFiles] = useState<File[]>([]);
  const [error, setError] = useState<unknown>(null);
  const [saving, setSaving] = useState(false);
  const [flash, push] = useFlash();

  useEffect(() => {
    if (id) {
      api
        .get<TopicData>(`/api/boards/${board}/topics/${id}`)
        .then((d) => {
          const m = d.topic.id === id ? d.topic : d.replies.find((x) => x.id === id);
          if (!m) {
            // a reply on another page: its own page
            return api.get<TopicData>(`/api/boards/${board}/topics/${id}?r=${id}`).then((d2) => {
              const m2 = d2.replies.find((x) => x.id === id) ?? d2.topic;
              setTopic(d2);
              setMessage(m2);
              setSubject(m2.subject);
              setContent(m2.content);
            });
          }
          setTopic(d);
          setMessage(m);
          setSubject(m.subject);
          setContent(m.content);
          setSticky(m.sticky);
          setLocked(m.locked);
          return undefined;
        })
        .catch((e) => push('error', errorText(e)));
    } else {
      api
        .get<BoardData>(`/api/boards/${board}`)
        .then(setData)
        .catch((e) => push('error', errorText(e)));
    }
  }, []);

  const project = topic?.project ?? data?.project;
  const boardName = topic?.board.name ?? data?.board.name ?? '';
  const isTopic = !id || (message !== null && message.parentId === null);
  const editMessages = id ? (topic?.rights.editMessages ?? false) : (data?.rights.edit ?? false);
  const save = async () => {
    setSaving(true);
    setError(null);
    try {
      const body: Record<string, unknown> = { subject, content, uploads: await uploads(files) };
      if (isTopic && editMessages) {
        body.sticky = sticky;
        body.locked = locked;
        if (id) body.board_id = target;
      }
      const r = id
        ? await api.put<{ id: number; topic: number }>(`/api/boards/${board}/topics/${id}`, { message: body })
        : await api.post<{ id: number; topic: number }>(`/api/boards/${board}/topics`, { message: body });
      sessionStorage.setItem(NEXT_FLASH, t(id ? 'common.updated' : 'common.created'));
      const b = id && isTopic && editMessages ? Number(target) : board;
      go(topicPath(b, r.topic, r.id !== r.topic ? r.id : undefined));
    } catch (e) {
      setError(e);
      setSaving(false);
    }
  };
  const ready = id ? message !== null : data !== null;
  const cancel = id ? topicPath(board, message?.parentId ?? id) : project ? boardPath(project.identifier, board) : '/';
  return (
    <Shell
      active="/projects"
      flash={flash}
      contentType="form"
      breadcrumbs={crumbs(project, project ? [{ text: boardName, href: boardPath(project.identifier, board) }] : [])}
    >
      {!ready ? (
        <Loading />
      ) : (
        <Form
          header={<Header variant="h1">{id ? topic?.topic.subject : `${boardName} » ${t('board.newMessage')}`}</Header>}
          errorText={error instanceof ApiError && Object.keys(error.fields).length > 0 ? t('board.invalid') : error ? errorText(error) : null}
          actions={
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" href={url(cancel)}>
                {t('common.cancel')}
              </Button>
              <Button variant="primary" loading={saving} onClick={() => void save()}>
                {id ? t('common.save') : t('common.create')}
              </Button>
            </SpaceBetween>
          }
        >
          <Container>
            <SpaceBetween size="l">
              <FormField label={t('board.subject')} errorText={fieldError(error, 'subject')} stretch>
                <Input value={subject} onChange={(e) => setSubject(e.detail.value)} />
              </FormField>
              {isTopic && editMessages && (
                <SpaceBetween direction="horizontal" size="l">
                  <Checkbox checked={sticky} onChange={(e) => setSticky(e.detail.checked)}>
                    {t('board.sticky')}
                  </Checkbox>
                  <Checkbox checked={locked} onChange={(e) => setLocked(e.detail.checked)}>
                    {t('board.locked')}
                  </Checkbox>
                </SpaceBetween>
              )}
              {id && isTopic && editMessages && topic?.boards && (
                <FormField label={t('board.board')} errorText={fieldError(error, 'board_id')}>
                  <Select
                    selectedOption={boardOptions(topic.boards).find((o) => o.value === target) ?? null}
                    options={boardOptions(topic.boards)}
                    onChange={(e) => setTarget(e.detail.selectedOption.value ?? String(board))}
                  />
                </FormField>
              )}
              <FormField label={t('board.content')} errorText={fieldError(error, 'content')} stretch>
                <TextEditor value={content} onChange={setContent} rows={15} ariaLabel={t('board.content')} project={project?.identifier} />
              </FormField>
              <FormField label={t('wiki.files')}>
                <FileUpload multiple value={files} onChange={(e) => setFiles(e.detail.value)} showFileSize i18nStrings={fileUploadStrings()} />
              </FormField>
            </SpaceBetween>
          </Container>
        </Form>
      )}
    </Shell>
  );
}

// ---- new and edit board (the project's settings) ------------------------------------------------

function BoardForm({ project, id }: { project: string; id?: number }) {
  const [parents, setParents] = useState<Board[] | null>(null);
  const [projectRef, setProjectRef] = useState<ProjectRef | null>(null);
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [parent, setParent] = useState('');
  const [error, setError] = useState<unknown>(null);
  const [saving, setSaving] = useState(false);
  const [flash, push] = useFlash();
  useEffect(() => {
    (id
      ? api.get<{ board: Board; project: ProjectRef; parents: Board[] }>(`/api/boards/${id}/edit`).then((d) => {
          setName(d.board.name);
          setDescription(d.board.description);
          setParent(d.board.parentId === null ? '' : String(d.board.parentId));
          return d;
        })
      : api.get<{ project: ProjectRef; parents: Board[] }>(`/api/boards/new?project=${encodeURIComponent(project)}`)
    )
      .then((d) => {
        setProjectRef(d.project);
        setParents(d.parents);
      })
      .catch((e) => push('error', errorText(e)));
  }, []);
  const settings = `${projectPath(project)}/settings/boards`;
  const save = async () => {
    setSaving(true);
    setError(null);
    try {
      const board = { name, description, parent_id: parent };
      if (id) await api.put(`/api/boards/${id}`, { board });
      else await api.post(`/api/boards?project=${encodeURIComponent(project)}`, { board });
      sessionStorage.setItem(NEXT_FLASH, t(id ? 'common.updated' : 'common.created'));
      go(settings);
    } catch (e) {
      setError(e);
      setSaving(false);
    }
  };
  const options = [{ value: '', label: ' ' }, ...boardOptions(parents ?? [])];
  return (
    <Shell active="/projects" flash={flash} contentType="form" breadcrumbs={crumbs(projectRef)}>
      {!parents ? (
        <Loading />
      ) : (
        <Form
          header={<Header variant="h1">{id ? name || t('board.board') : t('board.new')}</Header>}
          errorText={error instanceof ApiError && Object.keys(error.fields).length > 0 ? t('board.invalid') : error ? errorText(error) : null}
          actions={
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" href={url(settings)}>
                {t('common.cancel')}
              </Button>
              <Button variant="primary" loading={saving} onClick={() => void save()}>
                {id ? t('common.save') : t('common.create')}
              </Button>
            </SpaceBetween>
          }
        >
          <Container>
            <SpaceBetween size="l">
              <FormField label={t('board.name')} errorText={fieldError(error, 'name')}>
                <Input value={name} onChange={(e) => setName(e.detail.value)} />
              </FormField>
              <FormField label={t('board.description')} errorText={fieldError(error, 'description')} stretch>
                <Input value={description} onChange={(e) => setDescription(e.detail.value)} />
              </FormField>
              {parents.length > 0 && (
                <FormField label={t('board.parent')} errorText={fieldError(error, 'parent_id')}>
                  <Select
                    selectedOption={options.find((o) => o.value === parent) ?? null}
                    options={options}
                    onChange={(e) => setParent(e.detail.selectedOption.value ?? '')}
                  />
                </FormField>
              )}
            </SpaceBetween>
          </Container>
        </Form>
      )}
    </Shell>
  );
}

function BoardsPage() {
  const seg = window.location.pathname.substring(boot.contextPath.length).split('/').filter(Boolean).map(decodeURIComponent);
  if (seg[0] === 'projects') {
    if (seg[3] === 'new') return <BoardForm project={seg[1]} />;
    if (seg[4] === 'edit') return <BoardForm project={seg[1]} id={Number(seg[3])} />;
    if (seg[3]) return <BoardPage project={seg[1]} id={Number(seg[3])} />;
    return <IndexPage project={seg[1]} />;
  }
  const board = Number(seg[1]);
  if (seg[3] === 'new') return <MessageForm board={board} />;
  if (seg[4] === 'edit') return <MessageForm board={board} id={Number(seg[3])} />;
  return <TopicPage board={board} id={Number(seg[3])} />;
}

mount(<BoardsPage />);
