// The issue query filters (T-104, T-205), shared by the issue list, the calendar (T-605) and the Gantt chart.
import { t } from '../lib/boot';
import { type Ref } from '../lib/issues';

export interface Choice {
  value: string;
  label: string;
}

export interface Filter {
  field: string;
  operator: string;
  values: string[];
}


export interface CustomFieldFilter {
  id: string;
  name: string;
  type: string;
  format: string;
  values: { id: string; name: string }[];
}

export interface Options {
  statuses: (Ref & { closed: boolean })[];
  trackers: Ref[];
  /** positionName: Redmine's lowest, low2, default, high2, highest... (the colors of the list's rows) */
  priorities: (Ref & { positionName?: string })[];
  versions: Ref[];
  categories: Ref[];
  assignees: (Ref & { group: boolean })[];
  customFields: CustomFieldFilter[];
  groups: Ref[];
  roles: Ref[];
  projects: Ref[];
  groupable: string[];
  canPublish: boolean;
}

// ---- filters (Redmine's operators by filter type) ------------------------------------------

export type FieldType =
  | 'status'
  | 'list'
  | 'list_history'
  | 'list_optional'
  | 'list_optional_history'
  | 'text'
  | 'string'
  | 'date'
  | 'date_past'
  | 'number'
  | 'relation'
  | 'tree'
  | 'search';

export const OPERATORS: Record<FieldType, string[]> = {
  status: ['o', '=', '!', 'ev', '!ev', 'cf', 'c', '*'],
  list: ['=', '!'],
  list_history: ['=', '!', 'ev', '!ev', 'cf'],
  list_optional: ['=', '!', '!*', '*'],
  list_optional_history: ['=', '!', 'ev', '!ev', 'cf', '!*', '*'],
  string: ['~', '*~', '=', '!~', '!', '^', '$', '!*', '*'],
  relation: ['=', '!', '=p', '=!p', '!p', '*o', '!o', '!*', '*'],
  tree: ['=', '~', '!*', '*'],
  text: ['~', '*~', '!~', '^', '$', '!*', '*'],
  date: ['=', '>=', '<=', '><', '<t+', '>t+', '><t+', 't+', 'nd', 't', 'ld', 'nw', 'w', 'lw', 'l2w', 'nm', 'm', 'lm', 'y',
    '>t-', '<t-', '><t-', 't-', '!*', '*'],
  date_past: ['=', '>=', '<=', '><', '>t-', '<t-', '><t-', 't-', 't', 'ld', 'w', 'lw', 'l2w', 'm', 'lm', 'y', '!*', '*'],
  number: ['=', '>=', '<=', '><', '!*', '*'],
  search: ['~', '*~', '!~'],
};

/** operators without a value */
export const NO_VALUE = new Set(['o', 'c', '*', '!*', 't', 'ld', 'nd', 'w', 'lw', 'l2w', 'nw', 'm', 'lm', 'nm', 'y', '*o', '!o']);
/** operators with a number of days */
export const DAYS = new Set(['>t-', '<t-', '><t-', 't-', '<t+', '>t+', '><t+', 't+']);

export interface FieldDef {
  id: string;
  type: FieldType;
  label: string;
  options?: (o: Options) => Choice[];
  projectOnly?: boolean;
}

const me = (): Choice => ({ value: 'me', label: t('issues.me') });
export const refs = (list: Ref[]): Choice[] => list.map((r) => ({ value: String(r.id), label: r.name }));
const users = (o: Options, groups: boolean) => [me(), ...refs(o.assignees.filter((a) => groups || !a.group))];

const RELATIONS = ['relates', 'duplicates', 'duplicated', 'blocks', 'blocked', 'precedes', 'follows', 'copied_to', 'copied_from'];

export const FIELDS: FieldDef[] = [
  { id: 'status_id', type: 'status', label: 'field.status', options: (o) => refs(o.statuses) },
  { id: 'tracker_id', type: 'list_history', label: 'field.tracker', options: (o) => refs(o.trackers) },
  { id: 'priority_id', type: 'list_history', label: 'field.priority', options: (o) => refs(o.priorities) },
  { id: 'author_id', type: 'list', label: 'field.author', options: (o) => users(o, false) },
  { id: 'author.group', type: 'list', label: 'filter.authorGroup', options: (o) => refs(o.groups) },
  { id: 'author.role', type: 'list', label: 'filter.authorRole', options: (o) => refs(o.roles) },
  { id: 'assigned_to_id', type: 'list_optional_history', label: 'field.assignedTo', options: (o) => users(o, true) },
  { id: 'member_of_group', type: 'list_optional', label: 'filter.memberOfGroup', options: (o) => refs(o.groups) },
  { id: 'assigned_to_role', type: 'list_optional', label: 'filter.assignedToRole', options: (o) => refs(o.roles) },
  { id: 'fixed_version_id', type: 'list_optional_history', label: 'field.fixedVersion', options: (o) => refs(o.versions), projectOnly: true },
  { id: 'fixed_version.due_date', type: 'date', label: 'filter.versionDueDate' },
  { id: 'fixed_version.status', type: 'list', label: 'filter.versionStatus', options: () =>
    ['open', 'locked', 'closed'].map((s) => ({ value: s, label: t(`version.status.${s}`) })) },
  { id: 'category_id', type: 'list_optional_history', label: 'field.category', options: (o) => refs(o.categories), projectOnly: true },
  { id: 'subject', type: 'text', label: 'field.subject' },
  { id: 'description', type: 'text', label: 'field.description' },
  { id: 'notes', type: 'text', label: 'filter.notes' },
  { id: 'attachment', type: 'text', label: 'filter.attachment' },
  { id: 'attachment_description', type: 'text', label: 'filter.attachmentDescription' },
  { id: 'any_searchable', type: 'search', label: 'filter.anySearchable' },
  { id: 'last_updated_by', type: 'list', label: 'filter.lastUpdatedBy', options: (o) => users(o, false) },
  { id: 'project.status', type: 'list', label: 'field.projectStatus', options: () => [
    { value: '1', label: t('project.active') },
    { value: '5', label: t('project.closed') },
  ] },
  { id: 'watcher_id', type: 'list', label: 'field.watcher', options: () => [me()] },
  { id: 'updated_by', type: 'list', label: 'field.updatedBy', options: (o) => users(o, false) },
  { id: 'is_private', type: 'list', label: 'field.private', options: () => [
    { value: '1', label: t('common.yes') },
    { value: '0', label: t('common.no') },
  ] },
  { id: 'start_date', type: 'date', label: 'field.startDate' },
  { id: 'due_date', type: 'date', label: 'field.dueDate' },
  { id: 'created_on', type: 'date_past', label: 'field.createdOn' },
  { id: 'updated_on', type: 'date_past', label: 'field.updatedOn' },
  { id: 'closed_on', type: 'date_past', label: 'field.closedOn' },
  { id: 'done_ratio', type: 'number', label: 'field.doneRatio' },
  { id: 'estimated_hours', type: 'number', label: 'field.estimatedHours' },
  { id: 'spent_time', type: 'number', label: 'filter.spentTime' },
  ...RELATIONS.map((r): FieldDef => ({ id: r, type: 'relation', label: `filter.${r}` })),
  { id: 'parent_id', type: 'tree', label: 'filter.parent' },
  { id: 'child_id', type: 'tree', label: 'filter.child' },
  { id: 'issue_id', type: 'number', label: 'filter.issue' },
];

/** The custom field filters of the options, as field definitions (their names are not message keys). */
export function customFields(o: Options | null): FieldDef[] {
  return (o?.customFields ?? []).map((cf) => ({
    id: cf.id,
    type: cf.type === 'integer' || cf.type === 'float' ? 'number' : cf.type === 'list_optional' ? 'list_optional' : (cf.type as FieldType),
    label: cf.name,
    options: cf.values.length ? () => cf.values.map((v) => ({ value: v.id, label: v.name })) : undefined,
  }));
}

let currentOptions: Options | null = null;
/** The options the custom field filters come from (set when they are loaded). */
export function setCurrentOptions(o: Options | null): void {
  currentOptions = o;
}
export const fieldDef = (id: string) => FIELDS.find((f) => f.id === id) ?? customFields(currentOptions).find((f) => f.id === id);
/** A field's label: a message key, or a custom field's own name. */
export const fieldLabel = (f: FieldDef) => (f.id.startsWith('cf_') ? f.label : t(f.label));

/** Redmine's query parameters: set_filter, f[], op[field], v[field][]. */
export function filterParams(p: URLSearchParams, filters: Filter[]): void {
  p.append('set_filter', '1');
  if (filters.length === 0) p.append('f[]', '');
  for (const f of filters) {
    p.append('f[]', f.field);
    p.append(`op[${f.field}]`, f.operator);
    for (const v of f.values) p.append(`v[${f.field}][]`, v);
  }
}
