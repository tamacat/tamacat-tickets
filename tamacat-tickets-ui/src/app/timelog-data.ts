// Time entries as /api/time_entries gives them, and the paths of their pages.
import { boot, t } from '../lib/boot';
import { projectPath } from '../lib/projects';

export interface Ref {
  id: number;
  name: string;
}

export interface ProjectRef extends Ref {
  identifier: string;
}

export interface Entry {
  id: number;
  project: ProjectRef;
  issue: { id: number; subject: string | null; tracker: string | null } | null;
  user: Ref;
  author: Ref | null;
  activity: Ref;
  hours: number;
  hoursText: string;
  comments: string | null;
  spentOn: string;
  createdOn: string | null;
  editable: boolean;
}

/** Redmine's /time_entries, /projects/{id}/time_entries[/new|/report], /issues/{id}/time_entries/new, /time_entries/{id}/edit */
export const route = ((): { view: string; project: string | null; issueId: number | null; id: number | null } => {
  const path = window.location.pathname.substring(boot.contextPath.length);
  let m = path.match(/^\/projects\/([^/]+)\/time_entries(?:\/(new|report))?\/?$/);
  if (m) return { view: m[2] ?? 'list', project: decodeURIComponent(m[1]), issueId: null, id: null };
  m = path.match(/^\/issues\/(\d+)\/time_entries\/new$/);
  if (m) return { view: 'new', project: null, issueId: Number(m[1]), id: null };
  m = path.match(/^\/time_entries\/(\d+)\/edit$/);
  if (m) return { view: 'edit', project: null, issueId: null, id: Number(m[1]) };
  m = path.match(/^\/time_entries\/(new|report)$/);
  if (m) return { view: m[1], project: null, issueId: null, id: null };
  return { view: 'list', project: null, issueId: null, id: null };
})();

/** The list's path. */
export const base = route.project ? `${projectPath(route.project)}/time_entries` : '/time_entries';

export function crumbs(project: ProjectRef | undefined | null, extra: { text: string; href: string }[] = []) {
  return [
    ...(project ? [{ text: t('nav.projects'), href: '/projects' }, { text: project.name, href: projectPath(project.identifier) }] : []),
    { text: t('timelog.title'), href: project ? `${projectPath(project.identifier)}/time_entries` : '/time_entries' },
    ...extra,
  ];
}

/** The parameters of the page with its project, for the server. */
export function parameters(): URLSearchParams {
  const p = new URLSearchParams(window.location.search);
  if (route.project) p.set('project', route.project);
  return p;
}
