import { useEffect, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import ColumnLayout from '@cloudscape-design/components/column-layout';
import Container from '@cloudscape-design/components/container';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Select, { type SelectProps } from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import Textarea from '@cloudscape-design/components/textarea';

import { api, ApiError, errorText, fieldError } from '../lib/api';
import { t, url } from '../lib/boot';
import { mount } from '../lib/mount';
import { projectPath } from '../lib/projects';
import { NEXT_FLASH, Shell, useFlash } from '../shell/Shell';

interface Option {
  id: number;
  name: string;
}

/** GET /api/projects/new */
interface NewForm {
  identifier: string | null;
  isPublic: boolean;
  publicEditable: boolean;
  modulesEditable: boolean;
  inheritEditable: boolean;
  parentId: number | null;
  parents: { id: number | null; name: string; depth: number }[] | null;
  modules: string[];
  enabledModules: string[];
  trackers: Option[];
  trackerIds: number[];
  issueCustomFields: { id: number; name: string; forAll: boolean }[];
  issueCustomFieldIds: number[];
  customFields: { id: number; name: string; format: string; required: boolean; possibleValues: string[]; value: string | null }[];
}

const none = (): SelectProps.Option => ({ value: '', label: t('settings.none') });

function toggle<T>(list: T[], v: T, on: boolean): T[] {
  return on ? (list.includes(v) ? list : [...list, v]) : list.filter((x) => x !== v);
}

/** Redmine's identifier suggestion from the name (projects/_form: the identifier follows the name until edited). */
function suggestIdentifier(name: string): string {
  return name
    .toLowerCase()
    .normalize('NFD')
    .replace(/[̀-ͯ]/g, '')
    .replace(/[^a-z0-9_-]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .replace(/^(\d+)$/, '$1-')
    .substring(0, 100);
}

/** A new project (Redmine: /projects/new[?parent_id=]). */
function NewProjectPage() {
  const parentParam = new URLSearchParams(window.location.search).get('parent_id');
  const [form, setForm] = useState<NewForm | null>(null);
  const [flash, push] = useFlash();
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [identifier, setIdentifier] = useState('');
  const [identifierEdited, setIdentifierEdited] = useState(false);
  const [homepage, setHomepage] = useState('');
  const [isPublic, setIsPublic] = useState(true);
  const [parentId, setParentId] = useState('');
  const [inherit, setInherit] = useState(false);
  const [modules, setModules] = useState<string[]>([]);
  const [trackers, setTrackers] = useState<number[]>([]);
  const [cfs, setCfs] = useState<number[]>([]);
  const [values, setValues] = useState<Record<string, string>>({});
  const [error, setError] = useState<ApiError | null>(null);
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    api
      .get<NewForm>(`/api/projects/new${parentParam ? `?parent_id=${encodeURIComponent(parentParam)}` : ''}`)
      .then((f) => {
        setForm(f);
        if (f.identifier) {
          setIdentifier(f.identifier);
          setIdentifierEdited(true); // sequential identifiers: not derived from the name
        }
        setIsPublic(f.isPublic);
        setParentId(f.parentId === null ? '' : String(f.parentId));
        setModules(f.enabledModules);
        setTrackers(f.trackerIds);
        setCfs(f.issueCustomFieldIds);
        setValues(Object.fromEntries(f.customFields.map((c) => [String(c.id), c.value ?? ''])));
      })
      .catch((e) => push('error', errorText(e)));
  }, []);

  const parentOptions: SelectProps.Option[] = (form?.parents ?? []).map((x) => ({
    value: x.id === null ? '' : String(x.id),
    label: x.id === null ? ' ' : `${'  '.repeat(x.depth)}${x.depth > 0 ? '» ' : ''}${x.name}`,
  }));

  const save = (another: boolean) => {
    if (!form) return;
    const project: Record<string, unknown> = {
      name,
      description,
      identifier,
      homepage,
      parent_id: parentId,
      tracker_ids: [...trackers.map(String), ''],
      issue_custom_field_ids: [...cfs.map(String), ''],
    };
    if (form.publicEditable) project.is_public = isPublic ? '1' : '0';
    if (form.inheritEditable) project.inherit_members = inherit ? '1' : '0';
    if (form.modulesEditable) project.enabled_module_names = [...modules, ''];
    if (form.customFields.length > 0) project.custom_field_values = values;
    setSaving(true);
    setError(null);
    api
      .post<{ id: number; identifier: string }>('/api/projects', { project })
      .then((r) => {
        sessionStorage.setItem(NEXT_FLASH, t('admin.created'));
        // ProjectsController#create: the settings, or a new project again under the same parent ("Create and continue")
        window.location.href = another
          ? url(`/projects/new${parentId ? `?parent_id=${parentId}` : ''}`)
          : url(`${projectPath(r.identifier)}/settings`);
      })
      .catch((e) => {
        if (e instanceof ApiError && e.status === 400) setError(e);
        else push('error', errorText(e));
        setSaving(false);
      });
  };

  return (
    <Shell
      active="/projects"
      flash={flash}
      breadcrumbs={[
        { text: t('nav.projects'), href: '/projects' },
        { text: t('project.new'), href: '/projects/new' },
      ]}
    >
      {!form ? (
        <Box textAlign="center" padding="xxl">
          <Spinner size="large" />
        </Box>
      ) : (
        <Form
          header={<Header variant="h1">{t('project.new')}</Header>}
          errorText={error ? t('error.validation') : undefined}
          actions={
            <SpaceBetween direction="horizontal" size="xs">
              <Button href={url('/projects')}>{t('common.cancel')}</Button>
              <Button loading={saving} onClick={() => save(true)}>
                {t('common.createAndContinue')}
              </Button>
              <Button variant="primary" loading={saving} onClick={() => save(false)}>
                {t('common.create')}
              </Button>
            </SpaceBetween>
          }
        >
          <SpaceBetween size="l">
            <Container header={<Header variant="h2">{t('settings.tab.info')}</Header>}>
              <SpaceBetween size="l">
                <FormField label={`${t('settings.name')} *`} errorText={fieldError(error, 'name')}>
                  <Input
                    value={name}
                    onChange={(e) => {
                      setName(e.detail.value);
                      if (!identifierEdited) setIdentifier(suggestIdentifier(e.detail.value));
                    }}
                  />
                </FormField>
                <FormField label={t('field.description')}>
                  <Textarea value={description} rows={6} onChange={(e) => setDescription(e.detail.value)} />
                </FormField>
                <FormField
                  label={`${t('field.identifier')} *`}
                  description={t('project.identifierHint')}
                  errorText={fieldError(error, 'identifier')}
                >
                  <Input
                    value={identifier}
                    onChange={(e) => {
                      setIdentifier(e.detail.value);
                      setIdentifierEdited(true);
                    }}
                  />
                </FormField>
                <FormField label={t('field.homepage')} errorText={fieldError(error, 'homepage')}>
                  <Input value={homepage} onChange={(e) => setHomepage(e.detail.value)} />
                </FormField>
                {form.publicEditable && (
                  <Checkbox checked={isPublic} onChange={(e) => setIsPublic(e.detail.checked)}>
                    {t('field.public')}
                  </Checkbox>
                )}
                {form.parents && (
                  <FormField label={t('settings.parent')} errorText={fieldError(error, 'parent_id')}>
                    <Select
                      selectedOption={parentOptions.find((o) => o.value === parentId) ?? null}
                      options={parentOptions}
                      onChange={(e) => setParentId(e.detail.selectedOption.value ?? '')}
                    />
                  </FormField>
                )}
                {form.inheritEditable && (
                  <Checkbox checked={inherit} onChange={(e) => setInherit(e.detail.checked)}>
                    {t('settings.inheritMembers')}
                  </Checkbox>
                )}
                {form.customFields.map((f) => (
                  <FormField
                    key={f.id}
                    label={f.required ? `${f.name} *` : f.name}
                    errorText={fieldError(error, `custom_field_values.${f.id}`)}
                  >
                    {f.format === 'list' ? (
                      <Select
                        selectedOption={values[String(f.id)] ? { value: values[String(f.id)], label: values[String(f.id)] } : none()}
                        options={[none(), ...f.possibleValues.map((v) => ({ value: v, label: v }))]}
                        onChange={(e) => setValues({ ...values, [String(f.id)]: e.detail.selectedOption.value ?? '' })}
                      />
                    ) : (
                      <Input
                        value={values[String(f.id)] ?? ''}
                        onChange={(e) => setValues({ ...values, [String(f.id)]: e.detail.value })}
                      />
                    )}
                  </FormField>
                ))}
              </SpaceBetween>
            </Container>
            {form.modulesEditable && (
              <Container header={<Header variant="h2">{t('settings.modules')}</Header>}>
                <ColumnLayout columns={3}>
                  {form.modules.map((m) => (
                    <Checkbox key={m} checked={modules.includes(m)} onChange={(e) => setModules(toggle(modules, m, e.detail.checked))}>
                      {t(`module.${m}`)}
                    </Checkbox>
                  ))}
                </ColumnLayout>
              </Container>
            )}
            <Container header={<Header variant="h2">{t('settings.trackers')}</Header>}>
              <ColumnLayout columns={3}>
                {form.trackers.map((tr) => (
                  <Checkbox key={tr.id} checked={trackers.includes(tr.id)} onChange={(e) => setTrackers(toggle(trackers, tr.id, e.detail.checked))}>
                    {tr.name}
                  </Checkbox>
                ))}
              </ColumnLayout>
            </Container>
            {form.issueCustomFields.length > 0 && (
              <Container header={<Header variant="h2">{t('settings.customFields')}</Header>}>
                <ColumnLayout columns={3}>
                  {form.issueCustomFields.map((cf) => (
                    <Checkbox
                      key={cf.id}
                      disabled={cf.forAll}
                      checked={cf.forAll || cfs.includes(cf.id)}
                      onChange={(e) => setCfs(toggle(cfs, cf.id, e.detail.checked))}
                    >
                      {cf.name}
                    </Checkbox>
                  ))}
                </ColumnLayout>
              </Container>
            )}
          </SpaceBetween>
        </Form>
      )}
    </Shell>
  );
}

mount(<NewProjectPage />);
