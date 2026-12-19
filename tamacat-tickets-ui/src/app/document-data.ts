// Documents (T-603) as /api/documents gives them. Redmine's /projects/{id}/documents[/new], /documents/{id}[/edit].
import { t } from '../lib/boot';
import { dateText } from '../lib/dates';
import type { CustomField } from './CustomFields.svelte';
import { projectCrumbs, segments, type Crumb, type ProjectRef } from './crumbs.ts';

export interface Doc {
  id: number;
  title: string;
  description: string;
  categoryId: number;
  category: string;
  categoryPosition: number | null;
  createdOn: string | null;
  updatedOn: string | null;
  lastAuthor: { id: number; name: string } | null;
  html?: string;
}

export interface DocField extends CustomField {
  value: string | null;
}

export interface Rights {
  add: boolean;
  edit: boolean;
  delete: boolean;
}

export const route = ((): { view: 'list' | 'show' | 'form'; project: string; id: number } =>
  segments[0] === 'projects'
    ? { view: segments[3] === 'new' ? 'form' : 'list', project: segments[1], id: 0 }
    : { view: segments[2] === 'edit' ? 'form' : 'show', project: '', id: Number(segments[1]) })();

export const crumbs = (project: ProjectRef | null | undefined, ...pages: Crumb[]) => projectCrumbs(project, t('document.plural'), 'documents', ...pages);

export const SORTS = { category: 'document.category', date: 'document.date', title: 'field.title', author: 'field.author' };
export type SortBy = keyof typeof SORTS;

/** A local date for the "date" groups (the times are shown in the browser's zone). */
function dayOf(s: string | null): string {
  if (!s) return '';
  const d = new Date(s);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

/** DocumentsController#index: the groups, in Redmine's order. */
export function groups(docs: Doc[], sortBy: SortBy): { key: string; label: string; items: Doc[] }[] {
  const map = new Map<string, { key: string; label: string; order: string | number; items: Doc[] }>();
  let list = docs;
  if (sortBy === 'date') list = [...docs].sort((a, b) => (b.updatedOn ?? '').localeCompare(a.updatedOn ?? ''));
  if (sortBy === 'author') list = docs.filter((d) => d.lastAuthor);
  for (const d of list) {
    let key: string;
    let label: string;
    let order: string | number;
    if (sortBy === 'date') {
      key = order = dayOf(d.updatedOn);
      label = dateText(key);
    } else if (sortBy === 'title') key = label = order = (Array.from(d.title)[0] ?? '').toUpperCase();
    else if (sortBy === 'author') {
      key = String(d.lastAuthor!.id);
      label = d.lastAuthor!.name;
      order = label.toLowerCase();
    } else {
      key = String(d.categoryId);
      label = d.category;
      order = d.categoryPosition ?? 0;
    }
    if (!map.has(key)) map.set(key, { key, label, order, items: [] });
    map.get(key)!.items.push(d);
  }
  const out = [...map.values()].sort((a, b) =>
    typeof a.order === 'number' && typeof b.order === 'number' ? a.order - b.order : String(a.order).localeCompare(String(b.order)));
  return sortBy === 'date' ? out.reverse() : out;
}
