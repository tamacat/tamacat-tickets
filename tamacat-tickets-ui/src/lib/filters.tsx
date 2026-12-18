// The issue query filters (T-104, T-205), shared by the issue list, the calendar (T-605) and the Gantt chart.
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Input from '@cloudscape-design/components/input';
import Multiselect from '@cloudscape-design/components/multiselect';
import Select, { type SelectProps } from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';

import { t } from './boot';
import { type Ref } from './issues';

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
const DAYS = new Set(['>t-', '<t-', '><t-', 't-', '<t+', '>t+', '><t+', 't+']);

export interface FieldDef {
  id: string;
  type: FieldType;
  label: string;
  options?: (o: Options) => SelectProps.Option[];
  projectOnly?: boolean;
}

const me = (): SelectProps.Option => ({ value: 'me', label: t('issues.me') });
export const refs = (list: Ref[]): SelectProps.Option[] => list.map((r) => ({ value: String(r.id), label: r.name }));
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

function Values(props: { filter: Filter; def?: FieldDef; options: Options | null; onChange: (v: string[]) => void }) {
  const { filter: f, def, options, onChange } = props;
  if (NO_VALUE.has(f.operator)) return null;
  if (def?.type === 'relation' && ['=p', '=!p', '!p'].includes(f.operator)) {
    const projects = refs(options?.projects ?? []);
    return (
      <div style={{ minWidth: '16rem' }}>
        <Select
          selectedOption={projects.find((o) => o.value === f.values[0]) ?? null}
          options={projects}
          placeholder={t('issues.choose')}
          onChange={(e) => onChange([e.detail.selectedOption.value ?? ''])}
        />
      </div>
    );
  }
  if (def?.options && (f.operator === '=' || f.operator === '!' || f.operator === 'ev' || f.operator === '!ev' || f.operator === 'cf')) {
    const all = options ? def.options(options) : [];
    return (
      <div style={{ minWidth: '16rem' }}>
        <Multiselect
          selectedOptions={all.filter((o) => f.values.includes(o.value ?? ''))}
          options={all}
          placeholder={t('issues.choose')}
          statusType={options ? 'finished' : 'loading'}
          tokenLimit={3}
          onChange={(e) => onChange(e.detail.selectedOptions.map((o) => o.value ?? ''))}
        />
      </div>
    );
  }
  const between = f.operator === '><';
  const days = DAYS.has(f.operator);
  const isDate = !days && (def?.type === 'date' || def?.type === 'date_past');
  const input = (i: number) => (
    <Input
      key={i}
      value={f.values[i] ?? ''}
      type={days || def?.type === 'number' ? 'number' : 'text'}
      placeholder={isDate ? 'YYYY-MM-DD' : undefined}
      ariaLabel={t('issues.value')}
      onChange={(e) => {
        const v = [...f.values];
        v[i] = e.detail.value;
        onChange(v);
      }}
    />
  );
  return (
    <SpaceBetween direction="horizontal" size="xs" alignItems="center">
      {input(0)}
      {between && input(1)}
      {days && <Box>{t('issues.days')}</Box>}
    </SpaceBetween>
  );
}


/** The filter rows and the "add filter" list. */
export function FilterRows(props: { draft: Filter[]; setDraft: (f: Filter[]) => void; options: Options | null; inProject: boolean }) {
  const { draft, setDraft, options } = props;
  const available = [...FIELDS, ...customFields(options)].filter(
    (f) => (props.inProject || !f.projectOnly) && !draft.some((d) => d.field === f.id),
  );
  const update = (i: number, f: Partial<Filter>) => setDraft(draft.map((d, j) => (j === i ? { ...d, ...f } : d)));
  return (
    <SpaceBetween size="s">
      {draft.map((f, i) => {
        const def = fieldDef(f.field);
        const ops = def ? OPERATORS[def.type] : [f.operator];
        return (
          <SpaceBetween key={f.field} direction="horizontal" size="xs" alignItems="center">
            <Box variant="awsui-key-label">
              <span style={{ display: 'inline-block', minWidth: '10rem' }}>{def ? fieldLabel(def) : f.field}</span>
            </Box>
            <Select
              selectedOption={{ value: f.operator, label: t(`op.${f.operator}`) }}
              options={ops.map((o) => ({ value: o, label: t(`op.${o}`) }))}
              ariaLabel={t('issues.operator')}
              onChange={(e) => {
                const op = e.detail.selectedOption.value ?? '=';
                update(i, { operator: op, values: NO_VALUE.has(op) ? [''] : f.values.filter((v) => v !== '') });
              }}
            />
            <Values filter={f} def={def} options={options} onChange={(values) => update(i, { values })} />
            <Button variant="icon" iconName="close" ariaLabel={t('issues.removeFilter')} onClick={() => setDraft(draft.filter((_, j) => j !== i))} />
          </SpaceBetween>
        );
      })}
      <div style={{ maxWidth: '20rem' }}>
        <Select
          selectedOption={null}
          placeholder={t('issues.addFilter')}
          options={available.map((f) => ({ value: f.id, label: fieldLabel(f) }))}
          onChange={(e) => {
            const def = fieldDef(e.detail.selectedOption.value ?? '');
            if (!def) return;
            const op = OPERATORS[def.type][0];
            setDraft([...draft, { field: def.id, operator: op, values: NO_VALUE.has(op) ? [''] : [] }]);
          }}
        />
      </div>
    </SpaceBetween>
  );
}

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
