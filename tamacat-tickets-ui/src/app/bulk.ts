// Operations on several issues (T-206): Redmine's context menu and bulk update.
import { api, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';

/** {@code GET /api/issues/context_menu}: what the selected issues allow (Redmine's context menu, T-206). */
export interface ContextMenuData {
  ids: number[];
  projectId: number | null;
  can: { edit: boolean; delete: boolean; logTime: boolean; copy: boolean };
  watched: boolean;
  statuses: Opt[];
  trackers: Opt[];
  priorities: Opt[];
  priorityDerived: boolean;
  versions: (Opt & { project?: string | null })[];
  assignables: Opt[];
  assignableMe: boolean;
  categories: Opt[];
  doneRatios: number[];
  doneRatioDerived: boolean;
  customFields: { id: number; name: string; required: boolean; options: Opt[] }[];
  selected?: Record<string, string | null>;
  descendants: number;
  hours: number;
  me?: number;
}

interface Opt {
  id: string;
  name: string;
}

/** One entry of the menu: an action, or a folder of actions. */
export interface MenuItem {
  id: string;
  text: string;
  disabled?: boolean;
  checked?: boolean;
  href?: string;
  items?: MenuItem[];
}

/** The menu of Redmine's context_menus/issues view, as items whose ids name the action. */
export function menuItems(m: ContextMenuData, listPath: string): MenuItem[] {
  const single = m.ids.length === 1;
  const sel = m.selected ?? {};
  const noEdit = !m.can.edit || boot.readOnly;
  const set = (field: string, value: string, text: string, extra: Partial<MenuItem> = {}): MenuItem => ({
    id: `set:${field}:${value}`,
    text,
    disabled: noEdit,
    checked: single && (sel[field] ?? '') === (value === 'none' ? '' : value),
    ...extra,
  });
  const items: MenuItem[] = [];
  if (single) items.push({ id: 'edit', text: t('issue.edit'), href: url(`/issues/${m.ids[0]}`), disabled: noEdit });
  if (m.statuses.length) {
    items.push({ id: 'status', text: t('field.status'), items: m.statuses.map((s) => set('status_id', s.id, s.name)) });
  }
  if (m.trackers.length) {
    items.push({ id: 'tracker', text: t('field.tracker'), items: m.trackers.map((s) => set('tracker_id', s.id, s.name)) });
  }
  if (m.priorities.length) {
    items.push({
      id: 'priority',
      text: t('field.priority'),
      items: m.priorities.map((s) => set('priority_id', s.id, s.name, { disabled: noEdit || m.priorityDerived })),
    });
  }
  if (m.versions.length) {
    items.push({
      id: 'version',
      text: t('field.fixedVersion'),
      items: [
        ...m.versions.map((v) => set('fixed_version_id', v.id, v.project ? `${v.project} - ${v.name}` : v.name)),
        set('fixed_version_id', 'none', t('bulk.none')),
      ],
    });
  }
  if (m.assignables.length) {
    items.push({
      id: 'assignee',
      text: t('field.assignedTo'),
      items: [
        ...(m.assignableMe && m.me ? [{ ...set('assigned_to_id', String(m.me), t('issues.me')), id: 'set:assigned_to_id:me', checked: false }] : []),
        ...m.assignables.map((u) => set('assigned_to_id', u.id, u.name)),
        set('assigned_to_id', 'none', t('bulk.nobody')),
      ],
    });
  }
  if (m.categories.length) {
    items.push({
      id: 'category',
      text: t('field.category'),
      items: [...m.categories.map((c) => set('category_id', c.id, c.name)), set('category_id', 'none', t('bulk.none'))],
    });
  }
  if (m.doneRatios.length) {
    items.push({
      id: 'done',
      text: t('field.doneRatio'),
      items: m.doneRatios.map((p) => set('done_ratio', String(p), `${p}%`, { disabled: noEdit || m.doneRatioDerived })),
    });
  }
  for (const f of m.customFields) {
    const cf = (value: string, text: string): MenuItem => ({
      id: `cf:${f.id}:${value}`,
      text,
      disabled: noEdit,
      checked: single && (sel[`cf_${f.id}`] ?? '') === (value === '__none__' ? '' : value),
    });
    items.push({
      id: `cf${f.id}`,
      text: f.name,
      items: [...f.options.map((o) => cf(o.id, o.name)), ...(f.required ? [] : [cf('__none__', t('bulk.none'))])],
    });
  }
  if (boot.user && !boot.readOnly) {
    items.push({ id: m.watched ? 'unwatch' : 'watch', text: m.watched ? t('watch.unwatch') : t('watch.watch') });
  }
  if (!single) {
    const p = new URLSearchParams({ set_filter: '1', status_id: '*', issue_id: m.ids.join(',') });
    items.push({ id: 'filter', text: t('bulk.filter'), href: url(`${listPath}?${p.toString()}`) });
  }
  if (single && m.can.copy && m.projectId !== null && !boot.readOnly) {
    items.push({ id: 'copy', text: t('issue.copy.action'), href: url(`/projects/${m.projectId}/issues/new?copy_from=${m.ids[0]}`) });
  }
  if (single && m.can.logTime && !boot.readOnly) {
    items.push({ id: 'log', text: t('timelog.log'), href: url(`/issues/${m.ids[0]}/time_entries/new`) });
  }
  items.push({ id: 'delete', text: single ? t('bulk.delete') : t('bulk.deletePlural'), disabled: !m.can.delete || boot.readOnly });
  return items;
}

/** The body of a bulk update for an action id ("set:status_id:3", "cf:5:a"). */
export function bulkBody(id: string, ids: number[]): { ids: number[]; issue: Record<string, unknown> } | null {
  const [kind, key, ...rest] = id.split(':');
  const value = rest.join(':');
  if (kind === 'set') return { ids, issue: { [key]: value === 'me' ? 'me' : value } };
  if (kind === 'cf') return { ids, issue: { custom_field_values: { [key]: value } } };
  return null;
}

interface BulkResponse {
  saved: number[];
  unsaved: { id: number; fields: Record<string, string> }[];
}

/**
 * Runs a menu action on the issues: a bulk update, watching, or asks to delete (onDelete).
 * Calls done(message, ok) when the list should reload.
 */
export function runAction(
  id: string,
  m: ContextMenuData,
  done: (message: string, ok: boolean) => void,
  onDelete: () => void,
): void {
  if (id === 'delete') {
    onDelete();
    return;
  }
  if (id === 'watch' || id === 'unwatch') {
    api
      .post('/api/issues/watch', { ids: m.ids, watch: id === 'watch' })
      .then(() => done(t('bulk.saved'), true))
      .catch((e) => done(errorText(e), false));
    return;
  }
  const body = bulkBody(id, m.ids);
  if (!body) return;
  api
    .post<BulkResponse>('/api/issues/bulk_update', body)
    .then((r) =>
      r.unsaved.length
        ? done(
            t('bulk.failed', {
              n: r.unsaved.length,
              total: m.ids.length,
              ids: r.unsaved.map((u) => `#${u.id}`).join(', '),
            }) +
              ' ' +
              [...new Set(r.unsaved.flatMap((u) => Object.values(u.fields).map((k) => t(k))))].join(' '),
            false,
          )
        : done(t('bulk.saved'), true),
    )
    .catch((e) => done(errorText(e), false));
}

/** Loads what the issues allow. */
export function loadMenu(ids: number[]): Promise<ContextMenuData> {
  const p = new URLSearchParams();
  ids.forEach((i) => p.append('ids[]', String(i)));
  return api.get<ContextMenuData>(`/api/issues/context_menu?${p.toString()}`);
}
