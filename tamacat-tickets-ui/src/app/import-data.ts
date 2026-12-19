// The imports (Redmine's IssueImport, TimeEntryImport and UserImport) as /api/imports gives them.
import { api } from '../lib/api';
import { t } from '../lib/boot';

export type Kind = 'issues' | 'time_entries' | 'users';

export interface Settings {
  separator: string;
  wrapper: string;
  newline: string;
  encoding: string;
  dateFormat: string;
  notifications: boolean;
}

export interface Defaults {
  settings: Settings;
  mapping: Record<string, string>;
  encodings: string[];
  dateFormats: string[];
  maxFileSize: number;
}

export interface Opt {
  id: string;
  name: string;
}

export interface MappingData extends Defaults {
  total: number;
  headers: string[];
  preview: string[][];
  projects: { id: number; name: string; level: number }[];
  projectId: number | null;
  customFields: Opt[];
  // issues
  trackers?: Opt[];
  canCreateCategories?: boolean;
  canCreateVersions?: boolean;
  // time entries
  activities?: Opt[];
  users?: Opt[];
  otherUsers?: boolean;
  currentUserId?: number;
  // users
  authSources?: boolean;
}

export interface Progress {
  id: string;
  current: number;
  total: number;
  finished: boolean;
}

/** The fields of the mapping page (IssueImport), in Redmine's order. */
export const ISSUE_FIELDS: [string, string][] = [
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

export const RELATIONS = ['duplicates', 'duplicated', 'blocks', 'blocked', 'relates', 'precedes', 'follows', 'copied_to', 'copied_from'];

/** The fields of the time entries' mapping page (TimeEntryImport), in Redmine's order. */
export const ENTRY_FIELDS: [string, string][] = [
  ['issue_id', 'timelog.issue'],
  ['spent_on', 'timelog.date'],
  ['hours', 'timelog.hours'],
  ['comments', 'timelog.comments'],
];

/** The fields of the users' mapping page (UserImport), in Redmine's order. */
export const USER_FIELDS = ['login', 'firstname', 'lastname', 'mail', 'language', 'admin', 'auth_source', 'password', 'must_change_passwd', 'status'];

export const title = (kind: Kind) => t(kind === 'issues' ? 'import.issues' : kind === 'users' ? 'import.users' : 'import.timeEntries');

/** The fields that must be mapped. */
export function requiredFields(kind: Kind, data: MappingData | null): string[] {
  if (kind === 'users') return ['login', 'firstname', 'lastname'];
  if (kind === 'issues') return ['tracker', 'subject'];
  return ['activity', ...(data?.otherUsers ? ['user'] : []), 'spent_on', 'hours'];
}

/** The mapping with every field: like Redmine's form, from now on nothing is mapped automatically again. */
export function completeMapping(kind: Kind, d: MappingData): Record<string, string> {
  const keys = kind === 'users' ? USER_FIELDS.filter((k) => k !== 'auth_source' || d.authSources)
    : kind === 'issues' ? ['project_id', 'tracker', 'status', 'parent_issue_id', 'unique_id', ...ISSUE_FIELDS.map((f) => f[0]), ...RELATIONS.map((r) => `relation_${r}`)]
    : ['project_id', 'activity', ...(d.otherUsers ? ['user'] : []), ...ENTRY_FIELDS.map((f) => f[0])];
  const m = { ...Object.fromEntries([...keys, ...d.customFields.map((f) => `cf_${f.id}`)].map((k) => [k, ''])), ...d.mapping };
  // the user: the importing user unless chosen (mapping_select_tag's default_value)
  if (kind === 'time_entries' && d.otherUsers && !d.mapping.user) m.user = `value:${d.currentUserId}`;
  if (d.projectId != null) m.project_id = String(d.projectId);
  return m;
}

/** The file as Base64 (it is sent with each request: nothing is kept on the server). */
export async function base64(file: File): Promise<string> {
  const bytes = new Uint8Array(await file.arrayBuffer());
  let s = '';
  for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(s);
}

/** A date format of the settings with today's date ({@code date_format_options}). */
export function sampleDate(format: string): string {
  const d = new Date();
  const pad = (n: number) => String(n).padStart(2, '0');
  return format.replace('%Y', String(d.getFullYear())).replace('%m', pad(d.getMonth() + 1)).replace('%d', pad(d.getDate()));
}

/** Runs the import until it is finished, the browser sending the file each time. */
export async function runAll(first: Promise<Progress>, file: string, onprogress: (p: Progress) => void): Promise<Progress> {
  let p = await first;
  onprogress(p);
  while (!p.finished) {
    p = await api.post<Progress>(`/api/imports/${p.id}/run`, { file });
    onprogress(p);
  }
  return p;
}
