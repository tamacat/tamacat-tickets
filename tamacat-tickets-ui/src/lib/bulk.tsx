import { useEffect, useRef, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import ButtonDropdown, { type ButtonDropdownProps } from '@cloudscape-design/components/button-dropdown';
import FormField from '@cloudscape-design/components/form-field';
import Input from '@cloudscape-design/components/input';
import Modal from '@cloudscape-design/components/modal';
import RadioGroup from '@cloudscape-design/components/radio-group';
import SpaceBetween from '@cloudscape-design/components/space-between';
import { api, ApiError, errorText, fieldError } from './api';
import { boot, t, url } from './boot';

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

/** Cloudscape's dropdown items: folders become expandable groups, selected values checked. */
export function dropdownItems(items: MenuItem[]): ButtonDropdownProps.ItemOrGroup[] {
  return items.map((i) =>
    i.items
      ? { id: i.id, text: i.text, items: dropdownItems(i.items) as ButtonDropdownProps.Item[] }
      : i.checked !== undefined && !i.href
        ? { id: i.id, text: i.text, disabled: i.disabled, itemType: 'checkbox' as const, checked: i.checked }
        : { id: i.id, text: i.text, disabled: i.disabled, href: i.href },
  );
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

/** The "Actions" button of the selected issues. */
export function BulkActions(props: { menu: ContextMenuData | null; loading: boolean; listPath: string; onItem: (id: string) => void }) {
  return (
    <ButtonDropdown
      expandableGroups
      disabled={!props.menu && !props.loading}
      loading={props.loading}
      items={props.menu ? dropdownItems(menuItems(props.menu, props.listPath)) : []}
      onItemClick={(e) => {
        if (!e.detail.href) props.onItem(e.detail.id);
      }}
    >
      {t('bulk.actions')}
    </ButtonDropdown>
  );
}

/** A right-click menu at the mouse position, with Redmine's submenus on hover. */
export function ContextMenuPopup(props: {
  x: number;
  y: number;
  menu: ContextMenuData | null;
  listPath: string;
  onItem: (id: string) => void;
  onClose: () => void;
}) {
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const close = (e: Event) => {
      if (ref.current && e.target instanceof Node && ref.current.contains(e.target)) return;
      props.onClose();
    };
    const key = (e: KeyboardEvent) => e.key === 'Escape' && props.onClose();
    document.addEventListener('mousedown', close);
    document.addEventListener('keydown', key);
    window.addEventListener('scroll', props.onClose, true);
    return () => {
      document.removeEventListener('mousedown', close);
      document.removeEventListener('keydown', key);
      window.removeEventListener('scroll', props.onClose, true);
    };
  }, []);
  // kept in the window: moved up when it would pass the bottom
  const [top, setTop] = useState(props.y);
  useEffect(() => {
    const h = ref.current?.firstElementChild?.getBoundingClientRect().height ?? 0;
    setTop(Math.max(8, Math.min(props.y, window.innerHeight - h - 8)));
  }, [props.menu, props.y]);
  const left = Math.min(props.x, window.innerWidth - 240);
  const render = (items: MenuItem[]) => (
    <ul>
      {items.map((i) => (
        <li key={i.id} className={i.items ? 'ttkt-cm-folder' : undefined}>
          {i.items ? (
            <>
              <span className="ttkt-cm-item">{i.text}</span>
              {render(i.items)}
            </>
          ) : i.disabled ? (
            <span className="ttkt-cm-item ttkt-cm-disabled">{i.text}</span>
          ) : i.href ? (
            <a className="ttkt-cm-item" href={i.href}>
              {i.text}
            </a>
          ) : (
            <button
              type="button"
              className={'ttkt-cm-item' + (i.checked ? ' ttkt-cm-checked' : '')}
              onClick={() => {
                props.onClose();
                props.onItem(i.id);
              }}
            >
              {i.text}
            </button>
          )}
        </li>
      ))}
    </ul>
  );
  return (
    <div ref={ref} className="ttkt-cm" style={{ left, top }} role="menu">
      {props.menu ? render(menuItems(props.menu, props.listPath)) : <span className="ttkt-cm-item">{t('common.loading')}</span>}
    </div>
  );
}

/** Deletes the issues, asking what to do with their spent time (Redmine's issues/destroy). */
export function DeleteIssuesModal(props: { menu: ContextMenuData; onClose: () => void; onDeleted: () => void }) {
  const m = props.menu;
  const [todo, setTodo] = useState('destroy');
  const [reassign, setReassign] = useState('');
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const submit = () => {
    setBusy(true);
    setError(null);
    api
      .post('/api/issues/destroy', { ids: m.ids, ...(m.hours > 0 ? { todo, reassign_to_id: todo === 'reassign' ? reassign : undefined } : {}) })
      .then(() => props.onDeleted())
      .catch((e) => setError(e))
      .finally(() => setBusy(false));
  };
  return (
    <Modal
      visible
      onDismiss={props.onClose}
      header={m.ids.length > 1 ? t('bulk.deletePlural') : t('bulk.delete')}
      footer={
        <Box float="right">
          <SpaceBetween direction="horizontal" size="xs">
            <Button variant="link" onClick={props.onClose}>
              {t('common.cancel')}
            </Button>
            <Button variant="primary" loading={busy} onClick={submit}>
              {t('common.delete')}
            </Button>
          </SpaceBetween>
        </Box>
      }
    >
      <SpaceBetween size="m">
        <Box>
          {t('bulk.confirmDelete')}
          {m.descendants > 0 && <Box>{t('bulk.descendants', { n: m.descendants })}</Box>}
        </Box>
        {m.hours > 0 && (
          <FormField label={t('bulk.hours', { hours: m.hours.toFixed(2) })} errorText={fieldError(error, 'reassign_to_id') ?? fieldError(error, 'issue_id')}>
            <SpaceBetween size="xs">
              <RadioGroup
                value={todo}
                onChange={(e) => setTodo(e.detail.value)}
                items={[
                  { value: 'destroy', label: t('bulk.todoDestroy') },
                  { value: 'nullify', label: t('bulk.todoNullify') },
                  ...(m.projectId !== null ? [{ value: 'reassign', label: t('bulk.todoReassign') }] : []),
                ]}
              />
              {todo === 'reassign' && (
                <Input value={reassign} onChange={(e) => setReassign(e.detail.value)} inputMode="numeric" ariaLabel={t('bulk.todoReassign')} />
              )}
            </SpaceBetween>
          </FormField>
        )}
        {error !== null && !(error instanceof ApiError && Object.keys(error.fields).length) && (
          <Box color="text-status-error">{errorText(error)}</Box>
        )}
      </SpaceBetween>
    </Modal>
  );
}

/** Loads the context menu of the ids (null while none are selected). */
export function useContextMenu(ids: number[]): [ContextMenuData | null, boolean, () => void] {
  const [menu, setMenu] = useState<ContextMenuData | null>(null);
  const [loading, setLoading] = useState(false);
  const [version, setVersion] = useState(0);
  const key = [...ids].sort((a, b) => a - b).join(',');
  useEffect(() => {
    setMenu(null);
    if (!key) return;
    let live = true;
    setLoading(true);
    const p = new URLSearchParams();
    key.split(',').forEach((i) => p.append('ids[]', i));
    api
      .get<ContextMenuData>(`/api/issues/context_menu?${p.toString()}`)
      .then((m) => live && setMenu(m))
      .catch(() => live && setMenu(null))
      .finally(() => live && setLoading(false));
    return () => {
      live = false;
    };
  }, [key, version]);
  return [menu, loading, () => setVersion((v) => v + 1)];
}
