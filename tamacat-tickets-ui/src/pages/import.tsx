import { useEffect, useState } from 'react';

import Alert from '@cloudscape-design/components/alert';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import ColumnLayout from '@cloudscape-design/components/column-layout';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import FileUpload from '@cloudscape-design/components/file-upload';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Link from '@cloudscape-design/components/link';
import ProgressBar from '@cloudscape-design/components/progress-bar';
import Select, { SelectProps } from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import Table from '@cloudscape-design/components/table';
import Wizard from '@cloudscape-design/components/wizard';

import { api, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { issuePath } from '../lib/issues';
import { mount } from '../lib/mount';
import { projectPath } from '../lib/projects';
import { Shell } from '../shell/Shell';

interface Settings {
  separator: string;
  wrapper: string;
  newline: string;
  encoding: string;
  dateFormat: string;
  notifications: boolean;
}

interface Defaults {
  settings: Settings;
  mapping: Record<string, string>;
  encodings: string[];
  dateFormats: string[];
  maxFileSize: number;
}

interface Opt {
  id: string;
  name: string;
}

interface MappingData extends Defaults {
  total: number;
  headers: string[];
  preview: string[][];
  projects: { id: number; name: string; level: number }[];
  projectId: number | null;
  trackers: Opt[];
  customFields: Opt[];
  canCreateCategories: boolean;
  canCreateVersions: boolean;
}

interface Progress {
  id: string;
  current: number;
  total: number;
  finished: boolean;
}

interface Result {
  id: string;
  total: number;
  finished: boolean;
  saved: { position: number; id: number; tracker: string; status: string; subject: string }[];
  failed: { position: number; message: string }[];
}

/** The core fields of the mapping page (IssueImport), in Redmine's order. */
const FIELDS: [string, string][] = [
  ['subject', 'field.subject'],
  ['description', 'field.description'],
  ['priority', 'field.priority'],
  ['category', 'field.category'],
  ['assigned_to', 'field.assignedTo'],
  ['fixed_version', 'field.fixedVersion'],
  ['is_private', 'field.isPrivate'],
  ['start_date', 'field.startDate'],
  ['due_date', 'field.dueDate'],
  ['estimated_hours', 'field.estimatedHours'],
  ['done_ratio', 'field.doneRatio'],
];

const RELATIONS = ['duplicates', 'duplicated', 'blocks', 'blocked', 'relates', 'precedes', 'follows', 'copied_to', 'copied_from'];

/** The file as Base64 (it is sent with each request: nothing is kept on the server). */
async function base64(file: File): Promise<string> {
  const bytes = new Uint8Array(await file.arrayBuffer());
  let s = '';
  for (let i = 0; i < bytes.length; i += 0x8000) {
    s += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  }
  return btoa(s);
}

/** A date format of the settings with today's date ({@code date_format_options}). */
function sampleDate(format: string): string {
  const d = new Date();
  const pad = (n: number) => String(n).padStart(2, '0');
  return format.replace('%Y', String(d.getFullYear())).replace('%m', pad(d.getMonth() + 1)).replace('%d', pad(d.getDate()));
}

/** Runs the import until it is finished, the browser sending the file each time. */
async function runAll(first: Promise<Progress>, file: string, onProgress: (p: Progress) => void): Promise<Progress> {
  let p = await first;
  onProgress(p);
  while (!p.finished) {
    p = await api.post<Progress>(`/api/imports/${p.id}/run`, { file });
    onProgress(p);
  }
  return p;
}

function ImportWizard({ project }: { project?: string }) {
  const [files, setFiles] = useState<File[]>([]);
  const [file, setFile] = useState<string>('');
  const [defaults, setDefaults] = useState<Defaults | null>(null);
  const [settings, setSettings] = useState<Settings | null>(null);
  const [mapping, setMapping] = useState<Record<string, string>>({});
  const [data, setData] = useState<MappingData | null>(null);
  const [step, setStep] = useState(0);
  const [error, setError] = useState<string>('');
  const [loading, setLoading] = useState(false);
  const [progress, setProgress] = useState<Progress | null>(null);

  const chooseFile = async (chosen: File[]) => {
    setFiles(chosen);
    setError('');
    setFile('');
    setData(null);
    const f = chosen[0];
    if (!f) return;
    if (defaults && f.size > defaults.maxFileSize) {
      setError(t('error.import.tooLarge'));
      return;
    }
    setLoading(true);
    try {
      const b64 = await base64(f);
      const d = await api.post<Defaults>('/api/imports/issues/defaults', { file: b64, project });
      setFile(b64);
      setDefaults(d);
      setSettings(d.settings);
      setMapping(d.mapping);
    } catch (e) {
      setError(errorText(e));
    } finally {
      setLoading(false);
    }
  };

  // the encodings and date formats, before a file is chosen
  useEffect(() => {
    if (!defaults) {
      setDefaults({
        settings: { separator: ',', wrapper: '"', newline: '', encoding: 'UTF-8', dateFormat: '%Y-%m-%d', notifications: false },
        mapping: {},
        encodings: [],
        dateFormats: [],
        maxFileSize: 5 * 1024 * 1024,
      });
    }
  }, [defaults]);

  /** The mapping page for the current settings and mapping (project or tracker changed: its fields). */
  const loadMapping = async (m: Record<string, string>): Promise<boolean> => {
    setLoading(true);
    setError('');
    try {
      const d = await api.post<MappingData>('/api/imports/issues/mapping', { file, settings, mapping: m });
      // like Redmine's form, every field is in the mapping from now on (no automatic mapping again)
      const all: Record<string, string> = {};
      for (const k of ['project_id', 'tracker', 'status', 'parent_issue_id', 'unique_id', ...FIELDS.map((f) => f[0]),
        ...RELATIONS.map((r) => `relation_${r}`), ...d.customFields.map((f) => `cf_${f.id}`)]) {
        all[k] = '';
      }
      const next = { ...all, ...d.mapping };
      if (d.projectId != null) next.project_id = String(d.projectId);
      setMapping(next);
      setData(d);
      return true;
    } catch (e) {
      setError(errorText(e));
      return false;
    } finally {
      setLoading(false);
    }
  };

  const columns: SelectProps.Option[] = [
    { value: '', label: ' ' },
    ...(data?.headers ?? []).map((h, i) => ({ value: String(i), label: h || `#${i + 1}` })),
  ];
  const column = (key: string, label: string, required = false) => (
    <FormField key={key} label={label} errorText={required && step === 1 && error && !mapping[key] ? t('error.blank') : undefined}>
      <Select
        selectedOption={columns.find((o) => o.value === (mapping[key] ?? '')) ?? columns[0]}
        options={columns}
        onChange={(e) => setMapping({ ...mapping, [key]: e.detail.selectedOption.value ?? '' })}
      />
    </FormField>
  );
  const trackerOptions: SelectProps.OptionGroup[] = [
    { label: t('field.tracker'), options: (data?.trackers ?? []).map((tr) => ({ value: `value:${tr.id}`, label: tr.name })) },
    { label: t('import.column'), options: columns.slice(1) },
  ];
  const trackerSelected = [...trackerOptions[0].options, ...columns.slice(1)].find((o) => o.value === mapping.tracker);

  const option = (value: string, label: string) => ({ value, label });
  const separators = [option(',', t('import.comma')), option(';', t('import.semicolon'))];
  const wrappers = [option('"', t('import.doubleQuote')), option("'", t('import.quote'))];
  const encodings = (defaults?.encodings ?? []).map((e) => option(e, e));
  const formats = (defaults?.dateFormats ?? []).map((f) => option(f, sampleDate(f)));

  const navigate = async (requested: number) => {
    if (requested <= step) {
      setStep(requested);
      setError('');
      return;
    }
    if (step === 0) {
      if (!file) {
        setError(t('error.import.noFile'));
        return;
      }
      if (await loadMapping(mapping)) setStep(1);
    } else if (step === 1) {
      if (!mapping.tracker || !mapping.subject) {
        setError(t('import.required'));
        return;
      }
      setError('');
      setStep(2);
    }
  };

  const submit = async () => {
    setLoading(true);
    setError('');
    try {
      const p = await runAll(api.post<Progress>('/api/imports/issues', { file, settings, mapping }), file, setProgress);
      window.location.href = url(`/imports/${p.id}`);
    } catch (e) {
      setError(errorText(e));
      setLoading(false);
    }
  };

  const cancelPath = project ? `${projectPath(project)}/issues` : '/issues';

  return (
    <Wizard
      activeStepIndex={step}
      isLoadingNextStep={loading}
      onNavigate={(e) => void navigate(e.detail.requestedStepIndex)}
      onCancel={() => (window.location.href = url(cancelPath))}
      onSubmit={() => void submit()}
      submitButtonText={t('import.run')}
      i18nStrings={{
        stepNumberLabel: (n) => t('import.step', { n }),
        collapsedStepsLabel: (n, c) => t('import.stepOf', { n, count: c }),
        navigationAriaLabel: t('import.issues'),
        cancelButton: t('common.cancel'),
        previousButton: t('import.previous'),
        nextButton: t('import.next'),
        optional: '',
      }}
      steps={[
        {
          title: t('import.file'),
          errorText: step === 0 && error ? error : undefined,
          content: (
            <SpaceBetween size="l">
              <Container>
                <FormField label={t('import.file')} description={t('import.fileHint', { size: Math.round((defaults?.maxFileSize ?? 0) / 1048576) })}>
                  <FileUpload
                    value={files}
                    accept=".csv,text/csv,text/plain"
                    onChange={(e) => void chooseFile(e.detail.value)}
                    showFileSize
                    i18nStrings={{
                      uploadButtonText: () => t('import.chooseFile'),
                      dropzoneText: () => t('attachment.drop'),
                      removeFileAriaLabel: () => t('attachment.remove'),
                      limitShowFewer: t('attachment.fewer'),
                      limitShowMore: t('attachment.more'),
                      errorIconAriaLabel: t('error.internal'),
                    }}
                  />
                </FormField>
              </Container>
              {settings && file && (
                <Container header={<Header variant="h2">{t('import.options')}</Header>}>
                  <ColumnLayout columns={2}>
                    <FormField label={t('import.separator')}>
                      <Select selectedOption={separators.find((o) => o.value === settings.separator) ?? separators[0]} options={separators}
                        onChange={(e) => setSettings({ ...settings, separator: e.detail.selectedOption.value ?? ',' })} />
                    </FormField>
                    <FormField label={t('import.wrapper')}>
                      <Select selectedOption={wrappers.find((o) => o.value === settings.wrapper) ?? wrappers[0]} options={wrappers}
                        onChange={(e) => setSettings({ ...settings, wrapper: e.detail.selectedOption.value ?? '"' })} />
                    </FormField>
                    <FormField label={t('import.encoding')}>
                      <Select selectedOption={encodings.find((o) => o.value === settings.encoding) ?? null} options={encodings} filteringType="auto"
                        onChange={(e) => setSettings({ ...settings, encoding: e.detail.selectedOption.value ?? 'UTF-8' })} />
                    </FormField>
                    <FormField label={t('import.dateFormat')}>
                      <Select selectedOption={formats.find((o) => o.value === settings.dateFormat) ?? null} options={formats}
                        onChange={(e) => setSettings({ ...settings, dateFormat: e.detail.selectedOption.value ?? '%Y-%m-%d' })} />
                    </FormField>
                  </ColumnLayout>
                </Container>
              )}
            </SpaceBetween>
          ),
        },
        {
          title: t('import.mapping'),
          errorText: step === 1 && error ? error : undefined,
          content: data && (
            <SpaceBetween size="l">
              <Container header={<Header variant="h2">{t('import.mapping')}</Header>}>
                <SpaceBetween size="m">
                  <ColumnLayout columns={2}>
                    <FormField label={t('field.project')}>
                      <Select
                        selectedOption={(() => {
                          const p = data.projects.find((x) => String(x.id) === mapping.project_id);
                          return p ? { value: String(p.id), label: p.name } : null;
                        })()}
                        options={data.projects.map((p) => ({ value: String(p.id), label: `${'  '.repeat(p.level)}${p.level ? '» ' : ''}${p.name}` }))}
                        onChange={(e) => void loadMapping({ ...mapping, project_id: e.detail.selectedOption.value ?? '' })}
                      />
                    </FormField>
                    <FormField label={t('field.tracker')} errorText={error && !mapping.tracker ? t('error.blank') : undefined}>
                      <Select
                        selectedOption={trackerSelected ?? null}
                        options={trackerOptions}
                        placeholder={t('issues.choose')}
                        onChange={(e) => void loadMapping({ ...mapping, tracker: e.detail.selectedOption.value ?? '' })}
                      />
                    </FormField>
                    {column('status', t('field.status'))}
                  </ColumnLayout>
                  <ColumnLayout columns={2}>
                    <SpaceBetween size="s">
                      {FIELDS.slice(0, 6).map(([k, label]) => (
                        <SpaceBetween key={k} size="xxs">
                          {column(k, t(label), k === 'subject')}
                          {k === 'category' && data.canCreateCategories && (
                            <Checkbox checked={mapping.create_categories === '1'}
                              onChange={(e) => setMapping({ ...mapping, create_categories: e.detail.checked ? '1' : '' })}>
                              {t('import.createMissing')}
                            </Checkbox>
                          )}
                          {k === 'fixed_version' && data.canCreateVersions && (
                            <Checkbox checked={mapping.create_versions === '1'}
                              onChange={(e) => setMapping({ ...mapping, create_versions: e.detail.checked ? '1' : '' })}>
                              {t('import.createMissing')}
                            </Checkbox>
                          )}
                        </SpaceBetween>
                      ))}
                    </SpaceBetween>
                    <SpaceBetween size="s">
                      {FIELDS.slice(6).map(([k, label]) => column(k, t(label)))}
                      {data.customFields.map((f) => column(`cf_${f.id}`, f.name))}
                    </SpaceBetween>
                  </ColumnLayout>
                </SpaceBetween>
              </Container>
              <Container header={<Header variant="h2">{t('import.relations')}</Header>}>
                <ColumnLayout columns={2}>
                  {column('parent_issue_id', t('field.parent'))}
                  {column('unique_id', t('import.uniqueId'))}
                  {RELATIONS.map((r) => column(`relation_${r}`, t(`relation.${r}`)))}
                </ColumnLayout>
              </Container>
              <Table
                header={<Header variant="h2" counter={`(${data.total})`}>{t('import.preview')}</Header>}
                variant="container"
                wrapLines
                items={data.preview.slice(1).map((row, i) => ({ i, row }))}
                columnDefinitions={data.headers.map((h, c) => ({ id: String(c), header: h, cell: (x: { i: number; row: string[] }) => x.row[c] ?? '' }))}
              />
            </SpaceBetween>
          ),
        },
        {
          title: t('import.run'),
          errorText: step === 2 && error ? error : undefined,
          content: (
            <Container>
              <SpaceBetween size="m">
                <Box>{t('import.confirm', { total: data?.total ?? 0 })}</Box>
                {settings && (
                  <Checkbox checked={settings.notifications} disabled={loading}
                    onChange={(e) => setSettings({ ...settings, notifications: e.detail.checked })}>
                    {t('import.notifications')}
                  </Checkbox>
                )}
                {progress && (
                  <ProgressBar
                    value={progress.total ? Math.round((progress.current * 100) / progress.total) : 0}
                    label={t('import.issues')}
                    description={t('import.running', { current: progress.current, total: progress.total })}
                  />
                )}
              </SpaceBetween>
            </Container>
          ),
        },
      ]}
    />
  );
}

/** {@code imports#show}: the saved issues and the rows that failed; an unfinished import runs on with its file. */
function ImportResult({ id }: { id: string }) {
  const [result, setResult] = useState<Result | null>(null);
  const [error, setError] = useState('');
  const [files, setFiles] = useState<File[]>([]);
  const [progress, setProgress] = useState<Progress | null>(null);
  const [running, setRunning] = useState(false);

  const load = () =>
    api.get<Result>(`/api/imports/${id}`).then(setResult).catch((e) => setError(errorText(e)));
  useEffect(() => {
    void load();
  }, [id]);

  const resume = async () => {
    const f = files[0];
    if (!f) return;
    setRunning(true);
    setError('');
    try {
      const b64 = await base64(f);
      await runAll(api.post<Progress>(`/api/imports/${id}/run`, { file: b64 }), b64, setProgress);
      await load();
    } catch (e) {
      setError(errorText(e));
    } finally {
      setRunning(false);
    }
  };

  if (error && !result) return <Alert type="error">{error}</Alert>;
  if (!result) return <Spinner />;
  const done = result.saved.length;
  return (
    <SpaceBetween size="l">
      {error && <Alert type="error">{error}</Alert>}
      {!result.finished ? (
        <Container>
          <SpaceBetween size="m">
            <Alert type="info">{t('import.unfinished')}</Alert>
            <FileUpload
              value={files}
              accept=".csv,text/csv,text/plain"
              onChange={(e) => setFiles(e.detail.value)}
              showFileSize
              i18nStrings={{
                uploadButtonText: () => t('import.chooseFile'),
                dropzoneText: () => t('attachment.drop'),
                removeFileAriaLabel: () => t('attachment.remove'),
                limitShowFewer: t('attachment.fewer'),
                limitShowMore: t('attachment.more'),
                errorIconAriaLabel: t('error.internal'),
              }}
            />
            {progress && running && (
              <ProgressBar value={progress.total ? Math.round((progress.current * 100) / progress.total) : 0}
                description={t('import.running', { current: progress.current, total: progress.total })} />
            )}
            <Button variant="primary" disabled={!files.length} loading={running} onClick={() => void resume()}>{t('import.resume')}</Button>
          </SpaceBetween>
        </Container>
      ) : result.failed.length === 0 ? (
        <Alert type="success">{t('import.finished', { count: done })}</Alert>
      ) : (
        <Alert type="warning">{t('import.failed', { count: result.failed.length, total: result.total })}</Alert>
      )}
      {result.failed.length > 0 && (
        <Table
          header={<Header variant="h2" counter={`(${result.failed.length})`}>{t('import.failedRows')}</Header>}
          variant="container"
          wrapLines
          items={result.failed}
          columnDefinitions={[
            { id: 'position', header: t('import.position'), cell: (f) => f.position, width: 90 },
            { id: 'message', header: t('import.message'), cell: (f) => <span style={{ whiteSpace: 'pre-line' }}>{f.message}</span> },
          ]}
        />
      )}
      {done > 0 && (
        <Table
          header={<Header variant="h2" counter={`(${done})`}>{t('import.saved')}</Header>}
          variant="container"
          wrapLines
          items={result.saved}
          columnDefinitions={[
            { id: 'id', header: '#', cell: (s) => <Link href={url(issuePath(s.id))}>{s.id}</Link>, width: 90 },
            { id: 'tracker', header: t('field.tracker'), cell: (s) => s.tracker },
            { id: 'status', header: t('field.status'), cell: (s) => s.status },
            { id: 'subject', header: t('field.subject'), cell: (s) => s.subject },
          ]}
        />
      )}
    </SpaceBetween>
  );
}

/** Redmine's imports pages: /issues/imports/new, /projects/{id}/issues/imports/new, /imports/{id}. */
function ImportPage() {
  const seg = window.location.pathname.substring(boot.contextPath.length).split('/').filter(Boolean).map(decodeURIComponent);
  const project = seg[0] === 'projects' ? seg[1] : undefined;
  const importId = seg[0] === 'imports' ? seg[1] : undefined;
  const breadcrumbs = project
    ? [
        { text: t('nav.projects'), href: '/projects' },
        { text: project, href: projectPath(project) },
        { text: t('nav.issues'), href: `${projectPath(project)}/issues` },
        { text: t('import.issues'), href: `${projectPath(project)}/issues/imports/new` },
      ]
    : [
        { text: t('nav.issues'), href: '/issues' },
        { text: t('import.issues'), href: importId ? `/imports/${importId}` : '/issues/imports/new' },
      ];
  return (
    <Shell active={project ? '/projects' : '/issues'} breadcrumbs={breadcrumbs} contentType={importId ? 'default' : 'form'}>
      {importId ? (
        <ContentLayout header={<Header variant="h1">{t('import.issues')}</Header>}>
          <ImportResult id={importId} />
        </ContentLayout>
      ) : (
        <ImportWizard project={project} />
      )}
    </Shell>
  );
}

mount(<ImportPage />);
