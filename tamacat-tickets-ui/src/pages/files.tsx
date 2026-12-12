// Files (T-604): Redmine's /projects/{id}/files and /projects/{id}/files/new.
import { useEffect, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import FileUpload from '@cloudscape-design/components/file-upload';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Link from '@cloudscape-design/components/link';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import Table, { type TableProps } from '@cloudscape-design/components/table';

import { api, errorText, uploadFile } from '../lib/api';
import { attachmentPath, downloadPath } from '../lib/attachments';
import { boot, t, url } from '../lib/boot';
import { formatTime } from '../lib/issues';
import { mount } from '../lib/mount';
import { projectPath } from '../lib/projects';
import { NEXT_FLASH, Shell, useFlash } from '../shell/Shell';

interface ProjectRef {
  id: number;
  identifier: string;
  name: string;
}

interface FileRow {
  id: number;
  filename: string;
  filesize: number;
  downloads: number;
  digestType: string;
  digest: string | null;
  description: string | null;
  author: string | null;
  createdOn: string | null;
}

interface FileContainer {
  type: 'Project' | 'Version';
  id: number;
  version: string | null;
  files: FileRow[];
}

interface IndexData {
  project: ProjectRef;
  containers: FileContainer[];
  sort: string;
  manage: boolean;
}

const filesPath = (project: string) => `${projectPath(project)}/files`;

/** number_to_human_size: Bytes, KB, MB, GB with up to 3 significant digits. */
function size(n: number): string {
  if (n < 1024) return `${n} ${n === 1 ? 'Byte' : 'Bytes'}`;
  const units = ['KB', 'MB', 'GB', 'TB'];
  let v = n / 1024;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024;
    i++;
  }
  return `${Number(v.toPrecision(3))} ${units[i]}`;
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
    { text: t('file.plural'), href: filesPath(project.identifier) },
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

// sort_header_tag: the file name ascends first, the others descend first
const DEFAULT_DESC: Record<string, boolean> = { filename: false, created_on: true, size: true, downloads: true };

function IndexPage({ project }: { project: string }) {
  const [data, setData] = useState<IndexData | null>(null);
  const [sort, setSort] = useState(new URLSearchParams(window.location.search).get('sort') ?? 'filename');
  const [flash, push] = useFlash();
  const load = (s: string) =>
    api
      .get<IndexData>(`/api/files?project=${encodeURIComponent(project)}&sort=${encodeURIComponent(s)}`)
      .then((d) => {
        setData(d);
        setSort(d.sort);
      })
      .catch((e) => push('error', errorText(e)));
  useEffect(() => {
    void load(sort);
  }, []);
  const [key, dir] = sort.split(':');
  const changeSort = (d: TableProps.SortingState<FileRow>) => {
    const field = d.sortingColumn.sortingField ?? 'filename';
    const next = field === key ? `${field}${d.isDescending ? ':desc' : ''}` : `${field}${DEFAULT_DESC[field] ? ':desc' : ''}`;
    window.history.replaceState(null, '', `?sort=${next}`);
    void load(next);
  };
  const deleteFile = (f: FileRow) => {
    if (!window.confirm(t('attachment.confirmDelete', { name: f.filename }))) return;
    api
      .del(`/api/attachments/${f.id}`)
      .then(() => load(sort))
      .catch((e) => push('error', errorText(e)));
  };
  const columns: TableProps.ColumnDefinition<FileRow>[] = [
    {
      id: 'filename',
      header: t('file.filename'),
      sortingField: 'filename',
      cell: (f) => (
        <span title={f.description ?? undefined}>
          <Link href={attachmentPath(f)}>{f.filename}</Link>
        </span>
      ),
    },
    { id: 'created_on', header: t('file.date'), sortingField: 'created_on', cell: (f) => formatTime(f.createdOn) },
    { id: 'size', header: t('file.size'), sortingField: 'size', cell: (f) => size(f.filesize) },
    { id: 'downloads', header: t('file.downloads'), sortingField: 'downloads', cell: (f) => f.downloads },
    {
      id: 'digest',
      header: t('file.digest'),
      cell: (f) => (
        <Box fontSize="body-s" variant="code">
          {f.digestType}: {f.digest ?? ''}
        </Box>
      ),
    },
    {
      id: 'buttons',
      header: '',
      minWidth: 128,
      cell: (f) => (
        <SpaceBetween direction="horizontal" size="xxs">
          <Button variant="icon" iconName="download" href={downloadPath(f)} ariaLabel={t('attachment.download')} />
          {data?.manage && !boot.readOnly && <Button variant="icon" iconName="remove" ariaLabel={t('common.delete')} onClick={() => deleteFile(f)} />}
        </SpaceBetween>
      ),
    },
  ];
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
                data.manage &&
                !boot.readOnly && (
                  <Button variant="primary" href={url(`${filesPath(project)}/new`)}>
                    {t('file.new')}
                  </Button>
                )
              }
            >
              {t('file.plural')}
            </Header>
          }
        >
          <SpaceBetween size="l">
            {data.containers.length === 0 && (
              <Container>
                <Box color="text-status-inactive">{t('common.noData')}</Box>
              </Container>
            )}
            {data.containers.map((c) => (
              <Table<FileRow>
                key={`${c.type}-${c.id}`}
                variant="container"
                header={
                  c.type === 'Version' ? (
                    <Header variant="h2">
                      <Link href={url(`/versions/${c.id}`)} fontSize="heading-m">
                        {c.version}
                      </Link>
                    </Header>
                  ) : undefined
                }
                columnDefinitions={columns}
                items={c.files}
                sortingColumn={columns.find((x) => x.sortingField === key)}
                sortingDescending={dir === 'desc'}
                onSortingChange={(e) => changeSort(e.detail)}
              />
            ))}
          </SpaceBetween>
        </ContentLayout>
      )}
    </Shell>
  );
}

function NewPage({ project }: { project: string }) {
  const [data, setData] = useState<{ project: ProjectRef; versions: { id: number; name: string }[] } | null>(null);
  const [version, setVersion] = useState<string>('');
  const [files, setFiles] = useState<File[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | undefined>();
  const [flash, push] = useFlash();
  useEffect(() => {
    api
      .get<typeof data>(`/api/files/new?project=${encodeURIComponent(project)}`)
      .then(setData)
      .catch((e) => push('error', errorText(e)));
  }, []);
  const submit = async () => {
    setBusy(true);
    setError(undefined);
    try {
      const uploads = [];
      for (const f of files) {
        const u = await uploadFile(f);
        uploads.push({ token: u.token, filename: f.name });
      }
      await api.post(`/api/files?project=${encodeURIComponent(project)}`, { version_id: version ? Number(version) : null, uploads });
      sessionStorage.setItem(NEXT_FLASH, t('file.added'));
      window.location.href = url(filesPath(project));
    } catch (e) {
      setError(errorText(e));
      setBusy(false);
    }
  };
  const none = { value: '', label: ' ' };
  const options = [none, ...(data?.versions ?? []).map((v) => ({ value: String(v.id), label: v.name }))];
  return (
    <Shell active="/projects" flash={flash} breadcrumbs={crumbs(data?.project, [{ text: t('file.new'), href: `${filesPath(project)}/new` }])}>
      {!data ? (
        <Loading />
      ) : (
        <Form
          header={<Header variant="h1">{t('file.new')}</Header>}
          errorText={error}
          actions={
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" href={url(filesPath(project))}>
                {t('common.cancel')}
              </Button>
              <Button variant="primary" loading={busy} disabled={files.length === 0} onClick={() => void submit()}>
                {t('common.add')}
              </Button>
            </SpaceBetween>
          }
        >
          <Container>
            <SpaceBetween size="l">
              {data.versions.length > 0 && (
                <FormField label={t('file.version')}>
                  <Select selectedOption={options.find((o) => o.value === version) ?? none} options={options} onChange={(e) => setVersion(e.detail.selectedOption.value ?? '')} />
                </FormField>
              )}
              <FormField label={t('file.plural')}>
                <FileUpload multiple value={files} onChange={(e) => setFiles(e.detail.value)} showFileSize i18nStrings={fileUploadStrings()} />
              </FormField>
            </SpaceBetween>
          </Container>
        </Form>
      )}
    </Shell>
  );
}

function FilesPage() {
  const seg = window.location.pathname.substring(boot.contextPath.length).split('/').filter(Boolean).map(decodeURIComponent);
  if (seg[3] === 'new') return <NewPage project={seg[1]} />;
  return <IndexPage project={seg[1]} />;
}

mount(<FilesPage />);
