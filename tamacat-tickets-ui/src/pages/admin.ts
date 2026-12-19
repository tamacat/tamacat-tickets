import type { Component } from 'svelte';

import { boot } from '../lib/boot';
import { id } from '../app/admin.ts';
import { segments } from '../app/crumbs.ts';
import { start } from '../app/start.ts';
import AdminIndex from './AdminIndex.svelte';
import AdminProjects from './AdminProjects.svelte';
import AuditLog from './AuditLog.svelte';
import AuthSourceForm from './AuthSourceForm.svelte';
import AuthSources from './AuthSources.svelte';
import CustomFieldForm from './CustomFieldForm.svelte';
import CustomFields from './CustomFields.svelte';
import CustomFieldValues from './CustomFieldValues.svelte';
import EnumerationForm from './EnumerationForm.svelte';
import Enumerations from './Enumerations.svelte';
import GroupForm from './GroupForm.svelte';
import Groups from './Groups.svelte';
import Info from './Info.svelte';
import RoleForm from './RoleForm.svelte';
import RolePermissions from './RolePermissions.svelte';
import Roles from './Roles.svelte';
import Settings from './Settings.svelte';
import StatusForm from './StatusForm.svelte';
import Statuses from './Statuses.svelte';
import TrackerFields from './TrackerFields.svelte';
import TrackerForm from './TrackerForm.svelte';
import Trackers from './Trackers.svelte';
import UserForm from './UserForm.svelte';
import Users from './Users.svelte';
import WorkflowCopy from './WorkflowCopy.svelte';
import WorkflowPermissions from './WorkflowPermissions.svelte';
import Workflows from './Workflows.svelte';

/** The lists and their forms; the other pages below them by the part of the address that names them. */
const LISTS: Record<string, { list: Component; form?: Component; pages?: Record<string, Component> }> = {
  admin: { list: AdminIndex, pages: { projects: AdminProjects, audit: AuditLog, info: Info } },
  users: { list: Users, form: UserForm },
  groups: { list: Groups, form: GroupForm },
  roles: { list: Roles, form: RoleForm, pages: { permissions: RolePermissions } },
  trackers: { list: Trackers, form: TrackerForm, pages: { fields: TrackerFields } },
  issue_statuses: { list: Statuses, form: StatusForm },
  workflows: { list: Workflows, pages: { permissions: WorkflowPermissions, copy: WorkflowCopy } },
  custom_fields: { list: CustomFields, form: CustomFieldForm },
  enumerations: { list: Enumerations, form: EnumerationForm },
  settings: { list: Settings },
  ...(boot.ldap ? { auth_sources: { list: AuthSources, form: AuthSourceForm } } : {}),
};

/** The page of an administration path (the paths of Redmine). */
function page(): Component {
  const [section, part = '', action] = segments;
  const s = LISTS[section];
  if (!s) return AdminIndex;
  if (section === 'custom_fields' && id !== null && action === 'enumerations') return CustomFieldValues;
  if (s.form && (part === 'new' || (id !== null && action === 'edit'))) return s.form;
  return s.pages?.[part] ?? s.list;
}

start(page());
