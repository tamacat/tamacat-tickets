// Documents (T-603): Redmine's /projects/{id}/documents, /projects/{id}/documents/new,
// /documents/{id} and /documents/{id}/edit.
import { useEffect, useState } from 'react';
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
import KeyValuePairs from '@cloudscape-design/components/key-value-pairs';
import Link from '@cloudscape-design/components/link';
import SegmentedControl from '@cloudscape-design/components/segmented-control';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';

import { api, ApiError, errorText, fieldError, uploadFile } from '../lib/api';
import { attachmentPath, downloadPath, Thumbnails, type ThumbnailSettings } from '../lib/attachments';
import { boot, t, url } from '../lib/boot';
import { formatTime } from '../lib/issues';
import { mount } from '../lib/mount';
import { projectPath } from '../lib/projects';
import { TextEditor, WikiText } from '../lib/TextEditor';
import { NEXT_FLASH, Shell, useFlash } from '../shell/Shell';

interface ProjectRef {
  id: number;
  identifier: string;
  name: string;
}

interface Doc {
  id: number;
  title: string;
  description: string;
  categoryId: number;
  category: string;
  categoryPosition: number | null;
  createdOn: string | null;
  updatedOn: string | null;
  lastAuthor: { id: number; name: string } | null;
  html?: string;
}

interface Field {
  id: number;
  name: string;
  format: string;
  required: boolean;
  possibleValues: string[];
  value: string | null;
}

interface Category {
  id: number;
  name: string;
  active: boolean;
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

interface Rights {
  add: boolean;
  edit: boolean;
  delete: boolean;
}

const documentsPath = (project: string) => `${projectPath(project)}/documents`;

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
    { text: t('document.plural'), href: documentsPath(project.identifier) },
    ...extra,
  ];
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

function fieldText(f: Field): string {
  if (f.format === 'bool') return f.value === '1' ? t('common.yes') : f.value === '0' ? t('common.no') : '';
  return f.value ?? '';
}

// ---- the documents of a project -------------------------------------------------------------------

type SortBy = 'category' | 'date' | 'title' | 'author';

/** A local date for the "date" groups (the times are shown in the browser's zone). */
function dayOf(s: string | null): string {
  if (!s) return '';
  const d = new Date(s);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

/** DocumentsController#index: the groups, in Redmine's order. */
function groups(docs: Doc[], sortBy: SortBy): { key: string; label: string; items: Doc[] }[] {
  const map = new Map<string, { key: string; label: string; order: string | number; items: Doc[] }>();
  let list = docs;
  if (sortBy === 'date') list = [...docs].sort((a, b) => (b.updatedOn ?? '').localeCompare(a.updatedOn ?? ''));
  if (sortBy === 'author') list = docs.filter((d) => d.lastAuthor !== null);
  for (const d of list) {
    let key: string;
    let label: string;
    let order: string | number;
    switch (sortBy) {
      case 'date':
        key = label = order = dayOf(d.updatedOn);
        break;
      case 'title':
        key = label = order = (Array.from(d.title)[0] ?? '').toUpperCase();
        break;
      case 'author':
        key = String(d.lastAuthor!.id);
        label = d.lastAuthor!.name;
        order = label.toLowerCase();
        break;
      default:
        key = String(d.categoryId);
        label = d.category;
        order = d.categoryPosition ?? 0;
    }
    if (!map.has(key)) map.set(key, { key, label, order, items: [] });
    map.get(key)!.items.push(d);
  }
  const out = [...map.values()].sort((a, b) =>
    typeof a.order === 'number' && typeof b.order === 'number' ? a.order - b.order : String(a.order).localeCompare(String(b.order)),
  );
  return sortBy === 'date' ? out.reverse() : out;
}

function IndexPage({ project }: { project: string }) {
  const [data, setData] = useState<{ project: ProjectRef; documents: Doc[]; rights: Rights } | null>(null);
  const initial = new URLSearchParams(window.location.search).get('sort_by');
  const [sortBy, setSortBy] = useState<SortBy>(['category', 'date', 'title', 'author'].includes(initial ?? '') ? (initial as SortBy) : 'category');
  const [flash, push] = useFlash();
  useEffect(() => {
    api
      .get<typeof data>(`/api/documents?project=${encodeURIComponent(project)}`)
      .then(setData)
      .catch((e) => push('error', errorText(e)));
  }, []);
  const change = (v: SortBy) => {
    setSortBy(v);
    window.history.replaceState(null, '', `?sort_by=${v}`);
  };
  return (
    <Shell active="/projects" flash={flash} breadcrumbs={crumbs(data?.project)}>
      {!data ? (
        <Loading />
      ) : (
        <ContentLayout
          header={
            <Header
              variant="h1"
              actions={
                data.rights.add &&
                !boot.readOnly && (
                  <Button variant="primary" href={url(`${documentsPath(project)}/new`)}>
                    {t('document.new')}
                  </Button>
                )
              }
            >
              {t('document.plural')}
            </Header>
          }
        >
          <SpaceBetween size="l">
            <SegmentedControl
              label={t('document.sortBy')}
              selectedId={sortBy}
              onChange={(e) => change(e.detail.selectedId as SortBy)}
              options={[
                { id: 'category', text: t('document.category') },
                { id: 'date', text: t('document.date') },
                { id: 'title', text: t('field.title') },
                { id: 'author', text: t('field.author') },
              ]}
            />
            {groups(data.documents, sortBy).length === 0 && <Box color="text-body-secondary">{t('common.noData')}</Box>}
            {groups(data.documents, sortBy).map((g) => (
              <Container key={g.key} header={<Header variant="h2">{g.label}</Header>}>
                <SpaceBetween size="l">
                  {g.items.map((d) => (
                    <SpaceBetween key={d.id} size="xxs">
                      <Link href={url(`/documents/${d.id}`)} fontSize="heading-s">
                        {d.title}
                      </Link>
                      <Box variant="small" color="text-body-secondary">
                        {formatTime(d.updatedOn)}
                      </Box>
                      <WikiText html={d.html ?? ''} />
                    </SpaceBetween>
                  ))}
                </SpaceBetween>
              </Container>
            ))}
          </SpaceBetween>
        </ContentLayout>
      )}
    </Shell>
  );
}

// ---- a document ---------------------------------------------------------------------------------

interface ShowData {
  document: Doc;
  project: ProjectRef;
  fields: Field[];
  attachments: Attachment[];
  thumbnails: ThumbnailSettings;
  rights: Rights;
  addFiles: boolean;
}

function ShowPage({ id }: { id: number }) {
  const [data, setData] = useState<ShowData | null>(null);
  const [files, setFiles] = useState<File[]>([]);
  const [busy, setBusy] = useState(false);
  const [flash, push] = useFlash();
  const load = () =>
    api
      .get<ShowData>(`/api/documents/${id}`)
      .then(setData)
      .catch((e) => push('error', errorText(e)));
  useEffect(() => {
    void load();
  }, []);
  const destroy = () => {
    if (!window.confirm(t('news.confirmDelete'))) return;
    api
      .del<{ project: string }>(`/api/documents/${id}`)
      .then((r) => {
        sessionStorage.setItem(NEXT_FLASH, t('common.deleted'));
        go(documentsPath(r.project));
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
  const addFiles = async () => {
    setBusy(true);
    try {
      const r = await api.post<{ failedUploads: number }>(`/api/documents/${id}/attachments`, { uploads: await uploads(files) });
      setFiles([]);
      if (r.failedUploads > 0) push('error', t('document.uploadFailed', { count: r.failedUploads }));
      await load();
    } catch (e) {
      push('error', errorText(e));
    } finally {
      setBusy(false);
    }
  };
  const d = data?.document;
  return (
    <Shell active="/projects" flash={flash} breadcrumbs={crumbs(data?.project)}>
      {!data || !d ? (
        <Loading />
      ) : (
        <ContentLayout
          header={
            <Header
              variant="h1"
              description={`${d.category} · ${formatTime(d.createdOn)}`}
              actions={
                <SpaceBetween direction="horizontal" size="xs">
                  {data.rights.edit && !boot.readOnly && <Button href={url(`/documents/${id}/edit`)}>{t('common.edit')}</Button>}
                  {data.rights.delete && !boot.readOnly && <Button onClick={destroy}>{t('common.delete')}</Button>}
                </SpaceBetween>
              }
            >
              {d.title}
            </Header>
          }
        >
          <SpaceBetween size="l">
            <Container>
              <SpaceBetween size="m">
                {data.fields.length > 0 && (
                  <KeyValuePairs columns={2} items={data.fields.map((f) => ({ label: f.name, value: fieldText(f) }))} />
                )}
                <WikiText html={d.html ?? ''} />
              </SpaceBetween>
            </Container>
            <Container header={<Header variant="h2">{t('wiki.files')}</Header>}>
              <SpaceBetween size="s">
                {data.attachments.length === 0 && <Box color="text-body-secondary">{t('common.noData')}</Box>}
                {data.attachments.map((a) => (
                  <Box key={a.id}>
                    <Link href={attachmentPath(a)}>{a.filename}</Link>
                    {a.description ? ` - ${a.description}` : ''} ({size(a.filesize)}){' '}
                    <Box variant="small" color="text-body-secondary" display="inline">
                      {a.author ?? ''} {formatTime(a.createdOn)}
                    </Box>{' '}
                    <Button variant="inline-icon" iconName="download" ariaLabel={t('attachment.download')} href={downloadPath(a)} />
                    {data.rights.delete && !boot.readOnly && (
                      <Button variant="inline-icon" iconName="remove" ariaLabel={t('attachment.delete')} onClick={() => deleteFile(a)} />
                    )}
                  </Box>
                ))}
                <Thumbnails attachments={data.attachments} settings={data.thumbnails} />
                {data.addFiles && !boot.readOnly && (
                  <SpaceBetween size="xs">
                    <FormField label={t('document.newFile')}>
                      <FileUpload multiple value={files} onChange={(e) => setFiles(e.detail.value)} showFileSize i18nStrings={fileUploadStrings()} />
                    </FormField>
                    {files.length > 0 && (
                      <Button loading={busy} onClick={() => void addFiles()}>
                        {t('common.add')}
                      </Button>
                    )}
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

interface FormData {
  project: ProjectRef;
  categories: Category[];
  fields: Field[];
  defaultCategoryId?: number | null;
  document?: Doc;
}

function DocumentForm({ project, id }: { project?: string; id?: number }) {
  const [data, setData] = useState<FormData | null>(null);
  const [category, setCategory] = useState('');
  const [title, setTitle] = useState('');
  const [description, setDescription] = useState('');
  const [custom, setCustom] = useState<Record<string, string>>({});
  const [files, setFiles] = useState<File[]>([]);
  const [error, setError] = useState<unknown>(null);
  const [saving, setSaving] = useState(false);
  const [flash, push] = useFlash();
  useEffect(() => {
    api
      .get<FormData>(id ? `/api/documents/${id}/edit` : `/api/documents/new?project=${encodeURIComponent(project ?? '')}`)
      .then((d) => {
        setData(d);
        setCategory(String(d.document?.categoryId ?? d.defaultCategoryId ?? ''));
        setTitle(d.document?.title ?? '');
        setDescription(d.document?.description ?? '');
        setCustom(Object.fromEntries(d.fields.map((f) => [String(f.id), f.value ?? ''])));
      })
      .catch((e) => push('error', errorText(e)));
  }, []);
  const save = async () => {
    setSaving(true);
    setError(null);
    try {
      const document: Record<string, unknown> = { category_id: category, title, description, custom_field_values: custom };
      if (id) {
        await api.put(`/api/documents/${id}`, { document });
        sessionStorage.setItem(NEXT_FLASH, t('common.updated'));
        go(`/documents/${id}`);
      } else {
        document.uploads = await uploads(files);
        await api.post(`/api/documents?project=${encodeURIComponent(project ?? '')}`, { document });
        sessionStorage.setItem(NEXT_FLASH, t('common.created'));
        go(documentsPath(project ?? ''));
      }
    } catch (e) {
      setError(e);
      setSaving(false);
    }
  };
  // DocumentCategory.active, and the document's own when it is no longer active
  const options = (data?.categories ?? [])
    .filter((c) => c.active || String(c.id) === category)
    .map((c) => ({ value: String(c.id), label: c.name }));
  const cancel = id ? `/documents/${id}` : documentsPath(project ?? '');
  return (
    <Shell active="/projects" flash={flash} contentType="form" breadcrumbs={crumbs(data?.project)}>
      {!data ? (
        <Loading />
      ) : (
        <Form
          header={<Header variant="h1">{id ? t('document.document') : t('document.new')}</Header>}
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
              <FormField label={t('document.category')} errorText={fieldError(error, 'category_id')}>
                <Select
                  selectedOption={options.find((o) => o.value === category) ?? null}
                  options={options}
                  onChange={(e) => setCategory(e.detail.selectedOption.value ?? '')}
                />
              </FormField>
              <FormField label={t('field.title')} errorText={fieldError(error, 'title')} stretch>
                <Input value={title} onChange={(e) => setTitle(e.detail.value)} />
              </FormField>
              <FormField label={t('field.description')} stretch>
                <TextEditor value={description} onChange={setDescription} rows={15} ariaLabel={t('field.description')} project={data.project.identifier} />
              </FormField>
              {data.fields.map((f) => {
                const key = String(f.id);
                const v = custom[key] ?? '';
                const set = (x: string) => setCustom({ ...custom, [key]: x });
                const err = fieldError(error, `custom_field_values.${f.id}`);
                const label = f.required ? `${f.name} *` : f.name;
                if (f.format === 'bool') {
                  return (
                    <FormField key={key} label={label} errorText={err}>
                      <Checkbox checked={v === '1'} onChange={(e) => set(e.detail.checked ? '1' : '0')} />
                    </FormField>
                  );
                }
                if (f.format === 'list') {
                  const opts = [{ value: '', label: ' ' }, ...f.possibleValues.map((p) => ({ value: p, label: p }))];
                  return (
                    <FormField key={key} label={label} errorText={err}>
                      <Select selectedOption={opts.find((o) => o.value === v) ?? null} options={opts} onChange={(e) => set(e.detail.selectedOption.value ?? '')} />
                    </FormField>
                  );
                }
                return (
                  <FormField key={key} label={label} errorText={err}>
                    <Input value={v} onChange={(e) => set(e.detail.value)} />
                  </FormField>
                );
              })}
              {!id && (
                <FormField label={t('wiki.files')}>
                  <FileUpload multiple value={files} onChange={(e) => setFiles(e.detail.value)} showFileSize i18nStrings={fileUploadStrings()} />
                </FormField>
              )}
            </SpaceBetween>
          </Container>
        </Form>
      )}
    </Shell>
  );
}

function DocumentsPage() {
  const seg = window.location.pathname.substring(boot.contextPath.length).split('/').filter(Boolean).map(decodeURIComponent);
  if (seg[0] === 'projects') {
    if (seg[3] === 'new') return <DocumentForm project={seg[1]} />;
    return <IndexPage project={seg[1]} />;
  }
  if (seg[2] === 'edit') return <DocumentForm id={Number(seg[1])} />;
  return <ShowPage id={Number(seg[1])} />;
}

mount(<DocumentsPage />);
