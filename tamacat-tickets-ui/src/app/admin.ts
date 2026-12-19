// What the administration pages share.
import { api, ApiError, errorText } from '../lib/api';
import { boot, t } from '../lib/boot';
import { ask } from './ask.svelte.ts';
import { segments } from './crumbs.ts';
import { flash } from './flash.svelte.ts';

/** The object the address names (/roles/3/edit); null for a new one. */
export const id = /^\d+$/.test(segments[1] ?? '') ? Number(segments[1]) : null;
export const writable = !boot.readOnly;

/** Text of a message key; "error.role.inUse:a, b" is the message followed by the details. */
export function msg(key: string): string {
  const i = key.indexOf(':');
  return i > 0 && key.startsWith('error.') ? `${t(key.substring(0, i))}: ${key.substring(i + 1)}` : t(key);
}

/** Label of a field of the administration forms. */
export const label = (field: string): string => boot.messages[`admin.field.${field}`] ?? boot.messages[`admin.setting.${field}`] ?? field;

/** "1" / "0" as Redmine's check boxes send them. */
export const flag = (b: boolean | null | undefined) => (b ? '1' : '0');

/** A list as Redmine's forms send it: the empty first value keeps an empty list. */
export const listOf = (values: readonly (string | number)[]) => ['', ...values.map(String)];

export const tick = (b: boolean | null | undefined) => (b ? '✓' : '');

/** Shows why a change was refused. */
export function failed(e: unknown): void {
  const key = e instanceof ApiError ? e.fields.base ?? e.fields.status : undefined;
  flash('bad', key ? msg(key) : errorText(e));
}

/** Runs a change and shows why it was refused. */
export async function act(run: () => Promise<unknown>): Promise<void> {
  try {
    await run();
  } catch (e) {
    failed(e);
  }
}

/** Asks before deleting. */
export function confirmDelete(name: string, run: () => Promise<unknown>, text = t('admin.confirmDelete')): void {
  ask({ title: `${t('common.delete')}: ${name}`, text, run: () => act(run) });
}

/** A list moved by its ↑ ↓ buttons. */
export const moveTo = (path: string, name: string, position: number, load: () => Promise<unknown>) =>
  act(async () => {
    await api.put(path, { [name]: { position } });
    await load();
  });

// ---- the objects that more than one page shows

export interface Named {
  id: number;
  name: string;
}

export interface IssueStatus extends Named {
  description: string | null;
  isClosed: boolean;
  position: number;
  defaultDoneRatio: number | null;
}

export interface Tracker {
  id: number;
  name: string | null;
  description: string | null;
  position: number;
  isInRoadmap: boolean;
  defaultStatusId: number | null;
  privateByDefault: boolean;
  disabledCoreFields: string[];
}

export interface Role {
  id: number;
  name: string | null;
  position: number | null;
  assignable: boolean | null;
  builtin: number;
  permissions: string[];
  issuesVisibility: string;
  usersVisibility: string;
  timeEntriesVisibility: string;
  allRolesManaged: boolean;
  permissionsAllTrackers: Record<string, string>;
  permissionsTrackerIds: Record<string, string[]>;
  defaultTimeEntryActivityId: number | null;
  managedRoleIds: number[];
}

export interface Permission {
  name: string;
  module: string | null;
}

export interface Group extends Named {
  type: string;
  twofaRequired: boolean;
  userIds: number[];
}

export const roleName = (r: { name: string | null; builtin: number }): string =>
  r.builtin === 1 ? t('admin.roleNonMember') : r.builtin === 2 ? t('admin.roleAnonymous') : r.name ?? '';

/** Label of a permission (its name when there is no message). */
export const permissionLabel = (name: string): string => boot.messages[`perm.${name}`] ?? name.replace(/_/g, ' ').replace(/^./, (c) => c.toUpperCase());

/** Label of a project module (none: the project itself). */
export const moduleLabel = (module: string | null): string => (module ? t(`module.${module}`) : t('admin.moduleProject'));

export function byModule(permissions: Permission[]): [string | null, Permission[]][] {
  const m = new Map<string | null, Permission[]>();
  for (const p of permissions) m.set(p.module, [...(m.get(p.module) ?? []), p]);
  return [...m];
}
