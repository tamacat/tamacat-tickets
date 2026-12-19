// The wiki as /api/wiki gives it, and Redmine's paths of its pages:
// /projects/{id}/wiki/{title}[/edit|history|diff|rename], /wiki/index, /wiki/date_index.
import { t } from '../lib/boot';
import { projectPath } from '../lib/projects';
import type { Attachment, ThumbnailSettings } from './attachments.ts';
import { projectCrumbs, segments, type Crumb, type ProjectRef } from './crumbs.ts';

export interface Rights {
  viewEdits: boolean;
  edit: boolean;
  rename: boolean;
  delete: boolean;
  protect: boolean;
  manage: boolean;
  deleteAttachments: boolean;
}

export interface PageRow {
  id: number;
  title: string;
  prettyTitle: string;
  protected: boolean;
  parentId: number | null;
  parentTitle?: string | null;
  version: number | null;
  updatedOn: string | null;
  createdOn: string | null;
}

export interface PageData {
  project: ProjectRef;
  newPage: boolean;
  redirected?: boolean;
  page: PageRow;
  ancestors?: { title: string; prettyTitle: string }[];
  children?: { title: string; prettyTitle: string }[];
  content?: {
    version: number;
    current: boolean;
    author: string | null;
    comments: string | null;
    updatedOn: string | null;
    previous: number | null;
    next: number | null;
  };
  text: string;
  html?: string;
  attachments?: Attachment[];
  thumbnails?: ThumbnailSettings;
  rights: Rights;
  isStartPage?: boolean;
  parentCandidates: { id: number; title: string; prettyTitle: string }[];
  wikis?: { id: number; projectId: number; name: string }[];
}

type Query = Record<string, string | number | null | undefined>;

export const identifier = segments[1];
export const wikiBase = `${projectPath(identifier)}/wiki`;

/** What the address asks for: the view and the page's title ('' is the start page). */
export const route = ((): { view: string; title: string } => {
  const seg = segments.slice(3);
  if (seg.length === 0) return { view: 'show', title: '' };
  if (seg.length === 1 && (seg[0] === 'index' || seg[0] === 'date_index')) return { view: seg[0], title: '' };
  return { view: seg[1] ?? 'show', title: seg[0] };
})();

function params(query: Query): string {
  const q = new URLSearchParams();
  for (const [k, v] of Object.entries(query)) if (v !== null && v !== undefined && v !== '') q.set(k, String(v));
  return q.toString();
}

export function wikiPath(title?: string, action?: string, query: Query = {}): string {
  const q = params(query);
  return `${wikiBase}${title === undefined ? '' : `/${encodeURIComponent(title)}`}${action ? `/${action}` : ''}${q ? `?${q}` : ''}`;
}

export const apiPath = (action: string, title: string, query: Query = {}) =>
  `/api/wiki/${encodeURIComponent(identifier)}/${action}?${new URLSearchParams({ title })}${params(query) ? `&${params(query)}` : ''}`;

export const crumbs = (project: ProjectRef | undefined, ...pages: Crumb[]) => projectCrumbs(project, t('wiki.title'), 'wiki', ...pages);
export const pageCrumb = (p: { title: string; prettyTitle: string }): Crumb => ({ text: p.prettyTitle, href: wikiPath(p.title) });
