import { Fragment, type ReactNode, useEffect, useState } from 'react';
import Badge from '@cloudscape-design/components/badge';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import ColumnLayout from '@cloudscape-design/components/column-layout';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Grid from '@cloudscape-design/components/grid';
import Input from '@cloudscape-design/components/input';
import Header from '@cloudscape-design/components/header';
import KeyValuePairs from '@cloudscape-design/components/key-value-pairs';
import Link from '@cloudscape-design/components/link';
import Multiselect from '@cloudscape-design/components/multiselect';
import ProgressBar from '@cloudscape-design/components/progress-bar';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import Table, { type TableProps } from '@cloudscape-design/components/table';

import { api, errorText } from '../lib/api';
import { attachmentPath, downloadPath, Thumbnails, type ThumbnailSettings } from '../lib/attachments';
import { boot, t, url } from '../lib/boot';
import { formatTime, hoursText, issuePath, type IssueRow, type Ref } from '../lib/issues';
import { IssueForm } from '../lib/IssueForm';
import { TextEditor, WikiText } from '../lib/TextEditor';
import { mount } from '../lib/mount';
import { projectPath } from '../lib/projects';
import { ReactionButton, type Reaction } from '../lib/reaction';
import { type Changeset, type Repo, revisionPath } from '../lib/repository';
import { DeleteIssuesModal, useContextMenu } from '../lib/bulk';
import { Shell, useFlash } from '../shell/Shell';

/** A value as the server resolved it; dates, booleans and hours are worded here. */
interface Value {
  type: 'text' | 'date' | 'bool' | 'hours' | 'user' | 'version' | 'issue' | 'attachment' | 'project';
  text: string;
  id?: number;
}

interface Detail {
  id: number;
  property: string;
  propKey: string;
  labelKey: string | null;
  label: string | null;
  mode: 'changed' | 'set' | 'added' | 'deleted' | 'diff' | 'noDetail';
  old: Value | null;
  new: Value | null;
}

interface Journal {
  id: number;
  indice: number;
  user: Ref | null;
  updatedBy: Ref | null;
  notes: string | null;
  notesHtml: string;
  privateNotes: boolean;
  createdOn: string | null;
  updatedOn: string | null;
  details: Detail[];
  editable: boolean;
  /** T-501: absent when reactions are off */
  reaction?: Reaction;
}

interface IssueData {
  issue: IssueRow;
  description: string | null;
  descriptionHtml: string;
  /** T-501: absent when reactions are off */
  reaction?: Reaction;
  lockVersion: number;
  disabledCoreFields: string[];
  showCategory: boolean;
  showFixedVersion: boolean;
  leaf: boolean;
  estimatedHoursText: string | null;
  totalEstimatedHoursText: string | null;
  customFields: { id: number; name: string; format: string; multiple: boolean; fullWidth: boolean; values: Value[] }[];
  attachments: { id: number; filename: string; filesize: number; contentType: string | null; description: string | null;
    author: Ref | null; createdOn: string | null; thumbnail: boolean }[];
  thumbnails: ThumbnailSettings;
  children: { level: number; issue: IssueRow }[];
  relations: { id: number; type: string; delay: number | null; issue: IssueRow }[];
  watchers: (Ref & { group: boolean })[] | null;
  journals: Journal[];
  /** T-607: the associated revisions (in the order of the history) */
  changesets: (Changeset & { repository: Repo; project: { id: number; identifier: string; name: string }; diff: boolean })[];
  commentsInReverseOrder: boolean;
  canEdit: boolean;
  canSetNotesPrivate: boolean;
  canEditAttributes: boolean;
  watching: boolean;
  canAddWatchers: boolean;
  canDeleteWatchers: boolean;
  canManageRelations: boolean;
  canLogTime: boolean;
  canViewTime: boolean;
  watcherCandidates?: (Ref & { group: boolean })[];
}

const issueLabel = (i: IssueRow) => `${i.tracker.name} #${i.id}`;

/** A value in words (links for issues). */
function show(v: Value | null): ReactNode {
  if (!v) return '';
  switch (v.type) {
    case 'bool':
      return v.text === '1' ? t('common.yes') : t('common.no');
    case 'hours':
      return hoursText(v.text);
    case 'issue':
      return v.id ? <Link href={url(issuePath(v.id))}>{v.text}</Link> : v.text;
    default:
      return v.text;
  }
}

/** Redmine's sentences for a change ("Status changed from New to Closed"). */
function DetailLine({ d }: { d: Detail }) {
  const label = <strong>{d.labelKey ? t(d.labelKey) : d.label}</strong>;
  const key = {
    changed: 'journal.changed',
    set: 'journal.setTo',
    added: 'journal.added',
    deleted: 'journal.deleted',
    diff: 'journal.updated',
    noDetail: 'journal.updated',
  }[d.mode];
  const parts: Record<string, ReactNode> = {
    label,
    old: d.mode === 'deleted' ? <del><i>{show(d.old)}</i></del> : <i>{show(d.old)}</i>,
    new: <i>{show(d.new)}</i>,
    value: <i>{show(d.new)}</i>,
  };
  // the message has {label}, {old}, {new} / {value} in the language's order
  const pieces = t(key).split(/(\{\w+\})/);
  return (
    <li>
      {pieces.map((p, i) => {
        const m = p.match(/^\{(\w+)\}$/);
        return <Fragment key={i}>{m ? parts[m[1]] ?? p : p}</Fragment>;
      })}
    </li>
  );
}

function size(n: number): string {
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / 1024 / 1024).toFixed(1)} MB`;
}

/** An issue (Redmine: /issues/{id}). */
function IssuePage() {
  const id = Number(window.location.pathname.substring(boot.contextPath.length).split('/')[2]);
  const [data, setData] = useState<IssueData | null>(null);
  const [flash, push] = useFlash();
  const [editing, setEditing] = useState(false);
  const [formKey, setFormKey] = useState(0);
  // deleting (T-206): Redmine's issue page has the context menu's permissions and confirmation
  const [menu] = useContextMenu([id]);
  const [deleting, setDeleting] = useState(false);

  const reload = () =>
    api
      .get<IssueData>(`/api/issues/${id}`)
      .then(setData)
      .catch((e) => push('error', errorText(e)));

  useEffect(() => {
    reload();
  }, []);

  const i = data?.issue;
  const breadcrumbs = i
    ? [
        { text: t('nav.projects'), href: '/projects' },
        { text: i.project.name, href: projectPath(i.project.identifier) },
        { text: t('nav.issues'), href: `${projectPath(i.project.identifier)}/issues` },
        { text: `#${i.id}`, href: issuePath(i.id) },
      ]
    : [];

  if (!data || !i) {
    return (
      <Shell active="/projects" flash={flash} breadcrumbs={breadcrumbs}>
        <Box textAlign="center" padding="xxl">
          <Spinner size="large" />
        </Box>
      </Shell>
    );
  }

  const disabled = (f: string) => data.disabledCoreFields.includes(f);
  const left = [
    { label: t('field.status'), value: i.status.name },
    ...(disabled('priority_id') ? [] : [{ label: t('field.priority'), value: i.priority.name }]),
    ...(disabled('assigned_to_id') ? [] : [{ label: t('field.assignedTo'), value: i.assignedTo?.name ?? '-' }]),
    ...(data.showCategory ? [{ label: t('field.category'), value: i.category?.name ?? '-' }] : []),
    ...(data.showFixedVersion ? [{ label: t('field.fixedVersion'), value: i.fixedVersion ? <Link href={url(`/versions/${i.fixedVersion.id}`)}>{i.fixedVersion.name}</Link> : '-' }] : []),
  ];
  const estimated = () => {
    const own = hoursText(data.estimatedHoursText);
    if (data.totalEstimatedHoursText == null) return own || '-';
    if (data.totalEstimatedHoursText === data.estimatedHoursText) return own;
    return `${own} (${t('issue.total')}: ${hoursText(data.totalEstimatedHoursText)})`.trim();
  };
  const right = [
    ...(disabled('start_date') ? [] : [{ label: t('field.startDate'), value: i.startDate ?? '-' }]),
    ...(disabled('due_date') ? [] : [{ label: t('field.dueDate'), value: i.dueDate ?? '-' }]),
    ...(disabled('done_ratio')
      ? []
      : [{ label: t('field.doneRatio'), value: <ProgressBar value={i.doneRatio ?? 0} ariaLabel={t('field.doneRatio')} /> }]),
    ...(disabled('estimated_hours') ? [] : [{ label: t('field.estimatedHours'), value: estimated() }]),
  ];
  const cfValue = (values: Value[]) =>
    values.length === 0 ? '-' : values.map((v, k) => <Fragment key={k}>{k > 0 && ', '}{show(v)}</Fragment>);
  const halfFields = data.customFields.filter((f) => !f.fullWidth);
  const fullFields = data.customFields.filter((f) => f.fullWidth);
  const journals = data.commentsInReverseOrder ? [...data.journals].reverse() : data.journals;
  const issueCell = (row: IssueRow, prefix?: ReactNode) => (
    <SpaceBetween direction="horizontal" size="xxs">
      {prefix}
      <Link href={url(issuePath(row.id))}>{issueLabel(row)}</Link>
      <span>: {row.subject}</span>
    </SpaceBetween>
  );
  function issueColumns<T extends { issue: IssueRow }>(): TableProps.ColumnDefinition<T>[] {
    return [
    { id: 'status', header: t('field.status'), cell: (r: T) => r.issue.status.name },
    { id: 'assignee', header: t('field.assignedTo'), cell: (r: T) => r.issue.assignedTo?.name ?? '' },
    { id: 'done', header: t('field.doneRatio'), cell: (r: T) => `${r.issue.doneRatio ?? 0}%` },
    ];
  }

  return (
    <Shell active="/projects" flash={flash} breadcrumbs={breadcrumbs}>
      <ContentLayout
        header={
          <Header
            variant="h1"
            actions={
              boot.readOnly ? undefined : (
                <SpaceBetween direction="horizontal" size="xs">
                  <Button iconName={data.watching ? 'star-filled' : 'star'}
                    onClick={() => (data.watching ? api.del(`/api/issues/${id}/watch`) : api.post(`/api/issues/${id}/watch`, {}))
                      .then(reload).catch((e) => push('error', errorText(e)))}>
                    {data.watching ? t('watch.unwatch') : t('watch.watch')}
                  </Button>
                  {data.canEdit && (
                    <Button iconName="edit" onClick={() => setEditing(!editing)}>
                      {t('issue.edit')}
                    </Button>
                  )}
                  {data.canViewTime && (
                    <Button href={url(`/projects/${encodeURIComponent(data.issue.project.identifier)}/time_entries?issue_id=~${id}`)}>
                      {t('timelog.spentTime')}
                    </Button>
                  )}
                  {data.canLogTime && (
                    <Button iconName="add-plus" href={url(`/issues/${id}/time_entries/new`)}>
                      {t('timelog.log')}
                    </Button>
                  )}
                  {menu?.can.copy && !boot.readOnly && (
                    <Button
                      iconName="copy"
                      href={url(`${projectPath(data.issue.project.identifier)}/issues/new?copy_from=${id}`)}
                    >
                      {t('issue.copy.action')}
                    </Button>
                  )}
                  {menu?.can.delete && (
                    <Button iconName="remove" onClick={() => setDeleting(true)}>
                      {t('common.delete')}
                    </Button>
                  )}
                </SpaceBetween>
              )
            }
            description={
              <>
                {t('issue.addedBy', { author: i.author?.name ?? '-', time: formatTime(i.createdOn) })}
                {i.updatedOn && i.updatedOn !== i.createdOn ? ` ${t('issue.updatedAt', { time: formatTime(i.updatedOn) })}` : ''}
              </>
            }
          >
            <SpaceBetween direction="horizontal" size="xs" alignItems="center">
              <span>{issueLabel(i)}</span>
              <Badge color={i.status.closed ? 'grey' : 'blue'}>{i.status.name}</Badge>
              {i.isPrivate && <Badge color="red">{t('field.private')}</Badge>}
            </SpaceBetween>
          </Header>
        }
      >
        <Grid gridDefinition={[{ colspan: { default: 12, l: 9 } }, { colspan: { default: 12, l: 3 } }]}>
          <SpaceBetween size="l">
            <Container header={<Header variant="h2">{i.subject}</Header>}>
              <SpaceBetween size="l">
                {i.parentId && (
                  <Box>
                    {t('field.parent')}: <Link href={url(issuePath(i.parentId))}>#{i.parentId}</Link>
                  </Box>
                )}
                <ColumnLayout columns={2} variant="text-grid">
                  <KeyValuePairs columns={1} items={left} />
                  <KeyValuePairs columns={1} items={right} />
                </ColumnLayout>
                {halfFields.length > 0 && (
                  <KeyValuePairs columns={2} items={halfFields.map((f) => ({ label: f.name, value: cfValue(f.values) }))} />
                )}
                {!disabled('description') && data.description ? (
                  <SpaceBetween size="xs">
                    <Box variant="awsui-key-label">{t('field.description')}</Box>
                    <WikiText html={data.descriptionHtml} />
                  </SpaceBetween>
                ) : null}
                {data.reaction && (
                  <ReactionButton key={`issue-${i.id}`} objectType="Issue" objectId={i.id} reaction={data.reaction} onError={(m) => push('error', m)} />
                )}
                {data.attachments.length > 0 && (
                  <SpaceBetween size="xs">
                    <Box variant="awsui-key-label">{t('issue.files')}</Box>
                    {data.attachments.map((a) => (
                      <Box key={a.id}>
                        <Link href={attachmentPath(a)}>{a.filename}</Link>
                        <Box variant="span" color="text-body-secondary">
                          {a.description ? ` - ${a.description}` : ''} ({size(a.filesize)}) {a.author?.name ?? ''},{' '}
                          {formatTime(a.createdOn)}
                        </Box>
                        <Button variant="inline-icon" iconName="download" ariaLabel={t('attachment.download')} href={downloadPath(a)} />
                        {data.canEditAttributes && !boot.readOnly && (
                          <Button variant="inline-icon" iconName="remove" ariaLabel={t('attachment.delete')}
                            onClick={() => {
                              if (!window.confirm(t('attachment.confirmDelete', { name: a.filename }))) return;
                              api.del(`/api/attachments/${a.id}`).then(reload).catch((e) => push('error', errorText(e)));
                            }} />
                        )}
                      </Box>
                    ))}
                    <Thumbnails attachments={data.attachments} settings={data.thumbnails} />
                  </SpaceBetween>
                )}
                {fullFields.map((f) => (
                  <SpaceBetween key={f.id} size="xs">
                    <Box variant="awsui-key-label">{f.name}</Box>
                    <div className="ttkt-pre">{f.values.map((v) => v.text).join('\n') || '-'}</div>
                  </SpaceBetween>
                ))}
              </SpaceBetween>
            </Container>

            {!data.leaf && (
              <Table
                header={<Header variant="h2" counter={`(${data.children.length})`}>{t('issue.subtasks')}</Header>}
                items={data.children}
                trackBy={(c) => String(c.issue.id)}
                columnDefinitions={[
                  {
                    id: 'subject',
                    header: t('field.subject'),
                    cell: (c) => issueCell(c.issue, <span style={{ display: 'inline-block', width: `${c.level * 1.5}rem` }} />),
                  },
                  ...issueColumns(),
                ]}
              />
            )}

            {(data.relations.length > 0 || (data.canManageRelations && !boot.readOnly)) && (
              <Table
                header={
                  <SpaceBetween size="s">
                    <Header variant="h2" counter={`(${data.relations.length})`}>{t('issue.relatedIssues')}</Header>
                    {data.canManageRelations && !boot.readOnly && (
                      <RelationForm issueId={id} onSaved={reload} />
                    )}
                  </SpaceBetween>
                }
                empty={<Box color="text-body-secondary">-</Box>}
                items={data.relations}
                trackBy="id"
                columnDefinitions={[
                  {
                    id: 'subject',
                    header: t('field.subject'),
                    cell: (r: IssueData["relations"][number]) =>
                      issueCell(
                        r.issue,
                        <span>
                          {t(`relation.${r.type}`)}
                          {r.delay ? ` (${t('issue.days', { n: r.delay })})` : ''}
                        </span>,
                      ),
                  },
                  ...issueColumns(),
                  ...(data.canManageRelations && !boot.readOnly
                    ? [{
                        id: 'remove',
                        header: '',
                        cell: (r: IssueData['relations'][number]) => (
                          <Button variant="inline-icon" iconName="remove" ariaLabel={t('relation.delete')}
                            onClick={() => api.del(`/api/issues/${id}/relations/${r.id}`).then(reload)
                              .catch((e) => push('error', errorText(e)))} />
                        ),
                      }]
                    : []),
                ]}
              />
            )}

            {editing && (
              <Container header={<Header variant="h2">{t('issue.edit')}</Header>}>
                <IssueForm
                  key={formKey}
                  issueId={id}
                  onSaved={() => {
                    setEditing(false);
                    setFormKey(formKey + 1);
                    push('success', t('issue.form.saved'));
                    reload();
                  }}
                  onCancel={() => setEditing(false)}
                />
              </Container>
            )}

            <Container header={<Header variant="h2">{t('issue.history')}</Header>}>
              {journals.length === 0 ? (
                <Box color="text-body-secondary">{t('issue.noHistory')}</Box>
              ) : (
                <SpaceBetween size="l">
                  {journals.map((j) => (
                    <JournalEntry key={j.id} j={j} issueId={id} canSetPrivate={data.canSetNotesPrivate} onSaved={reload}
                      attachments={data.attachments} thumbnails={data.thumbnails}
                      onError={(m) => push('error', m)} />
                  ))}
                </SpaceBetween>
              )}
            </Container>

            {data.changesets.length > 0 && (
              <Container header={<Header variant="h2">{t('repository.associated')}</Header>}>
                <SpaceBetween size="l">
                  {data.changesets.map((c) => (
                    <div key={c.id} id={`changeset-${c.id}`}>
                      <Box variant="small" color="text-body-secondary">
                        {c.user ? c.user.name : c.author} - {formatTime(c.committedOn)}
                      </Box>
                      <Box>
                        {c.project.id !== data.issue.project.id && `${c.project.name} - `}
                        <Link href={url(revisionPath(c.project.identifier, c.repository, c.identifier))}>
                          {`${t('repository.revision')} ${c.formatIdentifier}`}
                        </Link>
                      </Box>
                      <WikiText html={c.html ?? ''} />
                    </div>
                  ))}
                </SpaceBetween>
              </Container>
            )}
          </SpaceBetween>

          {data.watchers ? (
            <Container header={<Header variant="h3" counter={`(${data.watchers.length})`}>{t('issue.watchers')}</Header>}>
              {data.watchers.length === 0 ? (
                <Box color="text-body-secondary">-</Box>
              ) : (
                <SpaceBetween size="xxs">
                  {data.watchers.map((w) => (
                    <SpaceBetween key={w.id} direction="horizontal" size="xxs" alignItems="center">
                      <Box>{w.name}</Box>
                      {data.canDeleteWatchers && !boot.readOnly && (
                        <Button variant="inline-icon" iconName="remove" ariaLabel={t('watch.remove')}
                          onClick={() => api.del(`/api/issues/${id}/watchers/${w.id}`).then(reload)
                            .catch((e) => push('error', errorText(e)))} />
                      )}
                    </SpaceBetween>
                  ))}
                </SpaceBetween>
              )}
              {data.canAddWatchers && !boot.readOnly && (data.watcherCandidates ?? []).length > 0 && (
                <WatcherAdd issueId={id} candidates={data.watcherCandidates ?? []} onSaved={reload} />
              )}
            </Container>
          ) : (
            <div />
          )}
        </Grid>
      </ContentLayout>
      {deleting && menu && (
        <DeleteIssuesModal
          menu={menu}
          onClose={() => setDeleting(false)}
          onDeleted={() => {
            window.location.href = url(`${projectPath(data.issue.project.identifier)}/issues`);
          }}
        />
      )}
    </Shell>
  );
}

mount(<IssuePage />);

/** One entry of the history: changes, notes, and editing the notes when allowed (Redmine's journals#edit). */
function JournalEntry(props: {
  j: Journal;
  issueId: number;
  canSetPrivate: boolean;
  onSaved: () => void;
  onError: (m: string) => void;
  attachments: IssueData['attachments'];
  thumbnails: ThumbnailSettings;
}) {
  const { j } = props;
  // Journal#attachments: the files this change added that the issue still has
  const added = j.details.filter((d) => d.property === 'attachment' && d.new != null).map((d) => d.propKey);
  const journalFiles = added.map((k) => props.attachments.find((a) => String(a.id) === k)).filter((a) => a != null);
  const [editing, setEditing] = useState(false);
  const [notes, setNotes] = useState(j.notes ?? '');
  const [priv, setPriv] = useState(j.privateNotes);
  const [saving, setSaving] = useState(false);
  const save = () => {
    setSaving(true);
    api
      .put(`/api/journals/${j.id}`, props.canSetPrivate ? { notes, privateNotes: priv } : { notes })
      .then(() => {
        setEditing(false);
        props.onSaved();
      })
      .catch((e) => props.onError(errorText(e)))
      .finally(() => setSaving(false));
  };
  return (
    <div id={`note-${j.indice}`}>
      <span id={`change-${j.id}`} />
      <SpaceBetween size="xs">
        <SpaceBetween direction="horizontal" size="xs" alignItems="center">
          <Link href={`#note-${j.indice}`}>#{j.indice}</Link>
          <strong>{j.user?.name ?? t('issue.anonymous')}</strong>
          <Box variant="span" color="text-body-secondary">
            {formatTime(j.createdOn)}
            {j.updatedBy ? ` ${t('journal.updatedBy', { user: j.updatedBy.name, time: formatTime(j.updatedOn) })}` : ''}
          </Box>
          {j.privateNotes && <Badge color="red">{t('issue.privateNotes')}</Badge>}
          {j.editable && !boot.readOnly && !editing && j.notes && (
            <Button variant="inline-icon" iconName="edit" ariaLabel={t('journal.edit')} onClick={() => setEditing(true)} />
          )}
        </SpaceBetween>
        {j.details.length > 0 && (
          <ul className="ttkt-details">
            {j.details.map((d) => (
              <DetailLine key={d.id} d={d} />
            ))}
          </ul>
        )}
        <Thumbnails attachments={journalFiles} settings={props.thumbnails} />
        {editing ? (
          <SpaceBetween size="xs">
            <TextEditor value={notes} rows={5} onChange={setNotes} ariaLabel={t('issue.form.notes')} issueId={props.issueId} />
            {props.canSetPrivate && (
              <Checkbox checked={priv} onChange={(e) => setPriv(e.detail.checked)}>
                {t('issue.privateNotes')}
              </Checkbox>
            )}
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="primary" loading={saving} onClick={save}>
                {t('common.save')}
              </Button>
              <Button variant="link" onClick={() => setEditing(false)}>
                {t('common.cancel')}
              </Button>
            </SpaceBetween>
          </SpaceBetween>
        ) : j.notes ? (
          <WikiText html={j.notesHtml} />
        ) : null}
        {j.reaction && <ReactionButton objectType="Journal" objectId={j.id} reaction={j.reaction} onError={props.onError} />}
      </SpaceBetween>
    </div>
  );
}

const RELATION_TYPES = ['relates', 'duplicates', 'duplicated', 'blocks', 'blocked', 'precedes', 'follows', 'copied_to', 'copied_from'];

/** Adding related issues (Redmine's new-relation form): a type, issue numbers ("12, 13") and a delay for precedes / follows. */
function RelationForm(props: { issueId: number; onSaved: () => void }) {
  const [open, setOpen] = useState(false);
  const [type, setType] = useState('relates');
  const [to, setTo] = useState('');
  const [delay, setDelay] = useState('');
  const [errors, setErrors] = useState<string[]>([]);
  if (!open) {
    return (
      <Button iconName="add-plus" onClick={() => setOpen(true)}>
        {t('relation.add')}
      </Button>
    );
  }
  const save = () => {
    api
      .post<{ results: { issueTo: string; id: number | null; errors: Record<string, string> }[] }>(
        `/api/issues/${props.issueId}/relations`,
        { relation_type: type, issue_to_id: to, delay: type === 'precedes' || type === 'follows' ? delay : null },
      )
      .then((r) => {
        const failed = r.results.filter((x) => x.id === null);
        setErrors(failed.map((x) => `${x.issueTo ? `#${x.issueTo.replace(/^#/, '').trim()}: ` : ''}${Object.values(x.errors).map((k) => t(k)).join(', ')}`));
        if (failed.length < r.results.length) props.onSaved();
        if (failed.length === 0) {
          setTo('');
          setOpen(false);
        }
      })
      .catch((e) => setErrors([errorText(e)]));
  };
  return (
    <SpaceBetween size="xs">
      <SpaceBetween direction="horizontal" size="xs" alignItems="center">
        <Select
          selectedOption={{ value: type, label: t(`relation.${type}`) }}
          options={RELATION_TYPES.map((x) => ({ value: x, label: t(`relation.${x}`) }))}
          onChange={(e) => setType(e.detail.selectedOption.value ?? 'relates')}
        />
        <Input value={to} placeholder={t('relation.issues')} onChange={(e) => setTo(e.detail.value)} ariaLabel={t('relation.issues')} />
        {(type === 'precedes' || type === 'follows') && (
          <Input value={delay} type="number" placeholder={t('relation.delay')} onChange={(e) => setDelay(e.detail.value)}
            ariaLabel={t('relation.delay')} />
        )}
        <Button variant="primary" onClick={save}>
          {t('common.add')}
        </Button>
        <Button variant="link" onClick={() => setOpen(false)}>
          {t('common.cancel')}
        </Button>
      </SpaceBetween>
      {errors.map((e, k) => (
        <Box key={k} color="text-status-error">
          {e}
        </Box>
      ))}
    </SpaceBetween>
  );
}

/** Adding watchers (users and groups of the project). */
function WatcherAdd(props: { issueId: number; candidates: (Ref & { group: boolean })[]; onSaved: () => void }) {
  const [selected, setSelected] = useState<string[]>([]);
  const options = props.candidates.map((c) => ({ value: String(c.id), label: c.name, tags: c.group ? [t('watch.group')] : undefined }));
  return (
    <SpaceBetween size="xs">
      <Multiselect
        selectedOptions={options.filter((o) => selected.includes(o.value))}
        options={options}
        placeholder={t('watch.add')}
        filteringType="auto"
        onChange={(e) => setSelected(e.detail.selectedOptions.map((o) => o.value ?? ''))}
      />
      {selected.length > 0 && (
        <Button onClick={() => api.post(`/api/issues/${props.issueId}/watchers`, { user_ids: selected.map(Number) })
          .then(() => { setSelected([]); props.onSaved(); })}>
          {t('common.add')}
        </Button>
      )}
    </SpaceBetween>
  );
}
