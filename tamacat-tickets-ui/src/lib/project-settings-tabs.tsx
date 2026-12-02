import { useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import ColumnLayout from '@cloudscape-design/components/column-layout';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Modal from '@cloudscape-design/components/modal';
import Multiselect from '@cloudscape-design/components/multiselect';
import Select, { type SelectProps } from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Table from '@cloudscape-design/components/table';
import Textarea from '@cloudscape-design/components/textarea';

import { api, ApiError, errorText, fieldError } from './api';
import { boot, t } from './boot';

interface Option {
  id: number;
  name: string;
}

export interface MemberRole {
  id: number;
  name: string;
  inherited: boolean;
  inheritedFrom: string[];
  editable: boolean;
}

export interface Member {
  id: number;
  principalId: number;
  name: string;
  type: string;
  roles: MemberRole[];
  deletable: boolean;
}

/** GET /api/projects/{id}/settings */
export interface SettingsData {
  project: {
    id: number;
    identifier: string;
    name: string;
    description: string | null;
    homepage: string | null;
    isPublic: boolean;
    parentId: number | null;
    inheritMembers: boolean;
    status: number;
  };
  tabs: string[];
  publicEditable: boolean;
  modulesEditable: boolean;
  inheritEditable: boolean;
  parents: { id: number | null; name: string; depth: number }[] | null;
  modules: string[];
  enabledModules: string[];
  trackers: Option[];
  trackerIds: number[];
  issueCustomFields: { id: number; name: string; forAll: boolean }[];
  issueCustomFieldIds: number[];
  defaultVersionId: number | null;
  versions: Option[];
  defaultAssignedToId: number | null;
  assignables: Option[];
  defaultIssueQueryId: number | null;
  globalQueries: Option[];
  projectQueries: Option[];
  customFields: { id: number; name: string; format: string; required: boolean; possibleValues: string[]; value: string | null }[];
  members: Member[];
  roles: Option[];
  managedRoleIds: number[];
  principals: Option[];
}

type Push = (type: 'success' | 'error', content: string) => void;

const none = (): SelectProps.Option => ({ value: '', label: t('settings.none') });

function toggle<T>(list: T[], v: T, on: boolean): T[] {
  return on ? (list.includes(v) ? list : [...list, v]) : list.filter((x) => x !== v);
}

// ---- information --------------------------------------------------------------------------------

/** The project's information (Redmine: the "info" tab, projects/_form). */
export function InfoTab({ data, push, onSaved }: { data: SettingsData; push: Push; onSaved: () => void }) {
  const p = data.project;
  const [name, setName] = useState(p.name);
  const [description, setDescription] = useState(p.description ?? '');
  const [homepage, setHomepage] = useState(p.homepage ?? '');
  const [isPublic, setIsPublic] = useState(p.isPublic);
  const [parentId, setParentId] = useState(p.parentId === null ? '' : String(p.parentId));
  const [inherit, setInherit] = useState(p.inheritMembers);
  const [values, setValues] = useState<Record<string, string>>(
    Object.fromEntries(data.customFields.map((f) => [String(f.id), f.value ?? ''])),
  );
  const [modules, setModules] = useState<string[]>(data.enabledModules);
  const [error, setError] = useState<ApiError | null>(null);
  const [saving, setSaving] = useState(false);

  const parentOptions: SelectProps.Option[] = (data.parents ?? []).map((x) => ({
    value: x.id === null ? '' : String(x.id),
    label: x.id === null ? ' ' : `${'  '.repeat(x.depth)}${x.depth > 0 ? '» ' : ''}${x.name}`,
  }));

  const save = () => {
    const project: Record<string, unknown> = { name, description, homepage };
    if (data.publicEditable) project.is_public = isPublic ? '1' : '0';
    if (data.parents) project.parent_id = parentId;
    if (data.inheritEditable) project.inherit_members = inherit ? '1' : '0';
    if (data.customFields.length > 0) project.custom_field_values = values;
    if (data.modulesEditable) project.enabled_module_names = [...modules, ''];
    if (
      !boot.user?.admin &&
      data.inheritEditable &&
      p.inheritMembers &&
      !inherit &&
      p.parentId !== null &&
      !window.confirm(t('settings.confirmStopInherit'))
    ) {
      return;
    }
    setSaving(true);
    setError(null);
    api
      .put(`/api/projects/${encodeURIComponent(p.identifier)}`, { project })
      .then(() => {
        push('success', t('common.saved'));
        onSaved();
      })
      .catch((e) => {
        if (e instanceof ApiError && e.status === 400) setError(e);
        else push('error', errorText(e));
      })
      .finally(() => setSaving(false));
  };

  return (
    <Form
      actions={
        <Button variant="primary" loading={saving} onClick={save}>
          {t('common.save')}
        </Button>
      }
    >
      <SpaceBetween size="l">
        <FormField label={t('settings.name')} errorText={fieldError(error, 'name')}>
          <Input value={name} onChange={(e) => setName(e.detail.value)} />
        </FormField>
        <FormField label={t('field.description')}>
          <Textarea value={description} rows={6} onChange={(e) => setDescription(e.detail.value)} />
        </FormField>
        <FormField label={t('field.identifier')}>
          <Input value={p.identifier} disabled />
        </FormField>
        <FormField label={t('field.homepage')} errorText={fieldError(error, 'homepage')}>
          <Input value={homepage} onChange={(e) => setHomepage(e.detail.value)} />
        </FormField>
        <Checkbox checked={isPublic} disabled={!data.publicEditable} onChange={(e) => setIsPublic(e.detail.checked)}>
          {t('field.public')}
        </Checkbox>
        {data.parents && (
          <FormField label={t('settings.parent')} errorText={fieldError(error, 'parent_id')}>
            <Select
              selectedOption={parentOptions.find((o) => o.value === parentId) ?? null}
              options={parentOptions}
              onChange={(e) => setParentId(e.detail.selectedOption.value ?? '')}
            />
          </FormField>
        )}
        {data.inheritEditable && (
          <Checkbox checked={inherit} onChange={(e) => setInherit(e.detail.checked)}>
            {t('settings.inheritMembers')}
          </Checkbox>
        )}
        {data.customFields.map((f) => (
          <FormField
            key={f.id}
            label={f.required ? `${f.name} *` : f.name}
            errorText={fieldError(error, `custom_field_values.${f.id}`)}
          >
            {f.format === 'list' ? (
              <Select
                selectedOption={
                  values[String(f.id)] ? { value: values[String(f.id)], label: values[String(f.id)] } : none()
                }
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
        {data.modulesEditable && (
          <FormField label={t('settings.modules')}>
            <ColumnLayout columns={3}>
              {data.modules.map((m) => (
                <Checkbox key={m} checked={modules.includes(m)} onChange={(e) => setModules(toggle(modules, m, e.detail.checked))}>
                  {t(`module.${m}`)}
                </Checkbox>
              ))}
            </ColumnLayout>
          </FormField>
        )}
      </SpaceBetween>
    </Form>
  );
}

// ---- issue tracking -----------------------------------------------------------------------------

/** Trackers, issue custom fields and defaults (Redmine: the "issues" tab). */
export function IssuesTab({ data, push, onSaved }: { data: SettingsData; push: Push; onSaved: () => void }) {
  const [trackers, setTrackers] = useState<number[]>(data.trackerIds);
  const [cfs, setCfs] = useState<number[]>(data.issueCustomFieldIds);
  const [version, setVersion] = useState(data.defaultVersionId === null ? '' : String(data.defaultVersionId));
  const [assignee, setAssignee] = useState(data.defaultAssignedToId === null ? '' : String(data.defaultAssignedToId));
  const [query, setQuery] = useState(data.defaultIssueQueryId === null ? '' : String(data.defaultIssueQueryId));
  const [saving, setSaving] = useState(false);

  const opts = (list: Option[]): SelectProps.Option[] => [none(), ...list.map((o) => ({ value: String(o.id), label: o.name }))];
  const queryOptions: SelectProps.OptionGroup[] = [
    { label: t('settings.queriesForAll'), options: data.globalQueries.map((o) => ({ value: String(o.id), label: o.name })) },
    { label: t('settings.queriesForProject'), options: data.projectQueries.map((o) => ({ value: String(o.id), label: o.name })) },
  ];
  const allQueries = [...data.globalQueries, ...data.projectQueries];

  const save = () => {
    setSaving(true);
    api
      .put(`/api/projects/${encodeURIComponent(data.project.identifier)}`, {
        project: {
          tracker_ids: [...trackers.map(String), ''],
          issue_custom_field_ids: [...cfs.map(String), ''],
          default_version_id: version,
          default_assigned_to_id: assignee,
          default_issue_query_id: query,
        },
      })
      .then(() => {
        push('success', t('common.saved'));
        onSaved();
      })
      .catch((e) => push('error', errorText(e)))
      .finally(() => setSaving(false));
  };

  return (
    <Form
      actions={
        <Button variant="primary" loading={saving} onClick={save}>
          {t('common.save')}
        </Button>
      }
    >
      <SpaceBetween size="l">
        <FormField label={t('settings.trackers')}>
          <ColumnLayout columns={3}>
            {data.trackers.map((tr) => (
              <Checkbox key={tr.id} checked={trackers.includes(tr.id)} onChange={(e) => setTrackers(toggle(trackers, tr.id, e.detail.checked))}>
                {tr.name}
              </Checkbox>
            ))}
          </ColumnLayout>
        </FormField>
        {data.issueCustomFields.length > 0 && (
          <FormField label={t('settings.customFields')}>
            <ColumnLayout columns={3}>
              {data.issueCustomFields.map((cf) => (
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
          </FormField>
        )}
        <FormField label={t('version.defaultVersion')}>
          <Select
            selectedOption={opts(data.versions).find((o) => o.value === version) ?? none()}
            options={opts(data.versions)}
            onChange={(e) => setVersion(e.detail.selectedOption.value ?? '')}
          />
        </FormField>
        <FormField label={t('settings.defaultAssignee')}>
          <Select
            selectedOption={opts(data.assignables).find((o) => o.value === assignee) ?? none()}
            options={opts(data.assignables)}
            onChange={(e) => setAssignee(e.detail.selectedOption.value ?? '')}
          />
        </FormField>
        <FormField label={t('settings.defaultQuery')} description={t('settings.defaultQueryInfo')}>
          <Select
            selectedOption={
              query
                ? { value: query, label: allQueries.find((q) => String(q.id) === query)?.name ?? query }
                : none()
            }
            options={[none(), ...queryOptions]}
            onChange={(e) => setQuery(e.detail.selectedOption.value ?? '')}
          />
        </FormField>
      </SpaceBetween>
    </Form>
  );
}

// ---- members ------------------------------------------------------------------------------------

function principalLabel(m: { name: string; type: string }): string {
  if (m.type === 'GroupNonMember') return t('settings.groupNonMember');
  if (m.type === 'GroupAnonymous') return t('settings.groupAnonymous');
  return m.name;
}

function RoleChecks({ data, selected, onChange, fixed }: { data: SettingsData; selected: number[]; onChange: (v: number[]) => void; fixed?: MemberRole[] }) {
  return (
    <SpaceBetween size="xs">
      {data.roles.map((r) => {
        const inherited = fixed?.find((x) => x.id === r.id && x.inherited);
        const managed = data.managedRoleIds.includes(r.id);
        return (
          <Checkbox
            key={r.id}
            checked={selected.includes(r.id) || !!inherited}
            disabled={!managed || !!inherited}
            onChange={(e) => onChange(toggle(selected, r.id, e.detail.checked))}
          >
            {r.name}
          </Checkbox>
        );
      })}
    </SpaceBetween>
  );
}

/** The members of the project (Redmine: the "members" tab). */
export function MembersTab({ data, push, onSaved }: { data: SettingsData; push: Push; onSaved: () => void }) {
  const [adding, setAdding] = useState(false);
  const [principals, setPrincipals] = useState<readonly SelectProps.Option[]>([]);
  const [roles, setRoles] = useState<number[]>([]);
  const [editing, setEditing] = useState<Member | null>(null);
  const [editRoles, setEditRoles] = useState<number[]>([]);

  const add = () => {
    api
      .post<{ created: (number | null)[] }>(`/api/projects/${encodeURIComponent(data.project.identifier)}/memberships`, {
        user_ids: principals.map((p) => p.value),
        role_ids: roles.map(String),
      })
      .then((r) => {
        if (r.created.some((x) => x === null)) push('error', t('settings.memberNotAdded'));
        setAdding(false);
        setPrincipals([]);
        setRoles([]);
        onSaved();
      })
      .catch((e) => push('error', errorText(e)));
  };

  const update = () => {
    if (!editing) return;
    api
      .put(`/api/memberships/${editing.id}`, { role_ids: editRoles.map(String) })
      .then(() => {
        setEditing(null);
        onSaved();
      })
      .catch((e) => push('error', errorText(e)));
  };

  const remove = (m: Member) => {
    if (!window.confirm(t('settings.confirmRemoveMember', { name: principalLabel(m) }))) return;
    api
      .del(`/api/memberships/${m.id}`)
      .then(onSaved)
      .catch((e) => push('error', errorText(e)));
  };

  return (
    <>
      <Table
        variant="embedded"
        items={data.members}
        trackBy="id"
        header={
          <Header
            actions={
              <Button variant="primary" onClick={() => setAdding(true)}>
                {t('settings.newMember')}
              </Button>
            }
          />
        }
        empty={<Box color="text-body-secondary">{t('settings.noMembers')}</Box>}
        columnDefinitions={[
          { id: 'name', header: t('settings.userOrGroup'), cell: (m) => principalLabel(m) },
          {
            id: 'roles',
            header: t('settings.roles'),
            cell: (m) =>
              m.roles
                .map((r) => (r.inherited && r.inheritedFrom.length > 0 ? `${r.name} (${r.inheritedFrom.join(', ')})` : r.name))
                .join(', '),
          },
          {
            id: 'actions',
            header: '',
            cell: (m) => (
              <SpaceBetween direction="horizontal" size="xs">
                <Button
                  variant="inline-link"
                  disabled={data.managedRoleIds.length === 0}
                  onClick={() => {
                    setEditing(m);
                    setEditRoles(m.roles.filter((r) => !r.inherited).map((r) => r.id));
                  }}
                >
                  {t('common.edit')}
                </Button>
                {m.deletable && (
                  <Button variant="inline-link" onClick={() => remove(m)}>
                    {t('common.delete')}
                  </Button>
                )}
              </SpaceBetween>
            ),
          },
        ]}
      />
      <Modal
        visible={adding}
        onDismiss={() => setAdding(false)}
        header={t('settings.newMember')}
        footer={
          <Box float="right">
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" onClick={() => setAdding(false)}>
                {t('common.cancel')}
              </Button>
              <Button variant="primary" disabled={principals.length === 0 || roles.length === 0} onClick={add}>
                {t('common.add')}
              </Button>
            </SpaceBetween>
          </Box>
        }
      >
        <SpaceBetween size="m">
          <FormField label={t('settings.userOrGroup')}>
            <Multiselect
              selectedOptions={principals}
              options={data.principals.map((p) => ({ value: String(p.id), label: p.name }))}
              filteringType="auto"
              onChange={(e) => setPrincipals(e.detail.selectedOptions)}
            />
          </FormField>
          <FormField label={t('settings.roles')}>
            <RoleChecks data={data} selected={roles} onChange={setRoles} />
          </FormField>
        </SpaceBetween>
      </Modal>
      <Modal
        visible={editing !== null}
        onDismiss={() => setEditing(null)}
        header={editing ? principalLabel(editing) : ''}
        footer={
          <Box float="right">
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" onClick={() => setEditing(null)}>
                {t('common.cancel')}
              </Button>
              <Button variant="primary" onClick={update}>
                {t('common.save')}
              </Button>
            </SpaceBetween>
          </Box>
        }
      >
        {editing && <RoleChecks data={data} selected={editRoles} onChange={setEditRoles} fixed={editing.roles} />}
      </Modal>
    </>
  );
}
