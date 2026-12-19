// Versions as /api/versions gives them, and the paths of the version pages.
import { boot, t } from '../lib/boot';
import { projectPath } from '../lib/projects';

export interface ProjectRef {
  id: number;
  identifier: string;
  name: string;
}

export interface VersionData {
  id: number;
  projectId: number;
  name: string;
  status: string;
  sharing: string;
  description: string | null;
  effectiveDate: string | null;
  wikiPageTitle: string | null;
}

export interface IssueItem {
  id: number;
  project: ProjectRef;
  tracker: string;
  subject: string;
  status: string;
  closed: boolean;
  assignedTo: { id: number; name: string } | null;
}

export interface Item {
  version: VersionData;
  project: ProjectRef;
  completed: boolean;
  manageable: boolean;
  progress: { total: number; open: number; closed: number; closedPercent: number; completedPercent: number } | null;
  customValues: { name: string; value: string }[];
  wikiPageTitle: string | null;
  wikiHtml: string | null;
  issues?: IssueItem[];
}

/** Redmine's /projects/{id}/roadmap (and /versions), /projects/{id}/versions/new, /versions/{id}[/edit] */
export const route = ((): { view: 'roadmap' | 'new' | 'edit' | 'show'; project: string; id: number | null } => {
  const path = window.location.pathname.substring(boot.contextPath.length);
  let m = path.match(/^\/projects\/([^/]+)\/(?:roadmap|versions)\/?$/);
  if (m) return { view: 'roadmap', project: decodeURIComponent(m[1]), id: null };
  m = path.match(/^\/projects\/([^/]+)\/versions\/new$/);
  if (m) return { view: 'new', project: decodeURIComponent(m[1]), id: null };
  m = path.match(/^\/versions\/(\d+)\/edit$/);
  if (m) return { view: 'edit', project: '', id: Number(m[1]) };
  m = path.match(/^\/versions\/(\d+)$/);
  return { view: 'show', project: '', id: m ? Number(m[1]) : null };
})();

export function crumbs(project: ProjectRef | undefined | null, extra: { text: string; href: string }[] = []) {
  return [
    { text: t('nav.projects'), href: '/projects' },
    ...(project ? [{ text: project.name, href: projectPath(project.identifier) }, { text: t('roadmap.title'), href: `${projectPath(project.identifier)}/roadmap` }] : []),
    ...extra,
  ];
}

/** The version's name, with its project when it belongs to another one (format_version_name). */
export function versionName(v: VersionData, p: ProjectRef, current: ProjectRef | null): string {
  return current && p.id !== current.id ? `${p.name} - ${v.name}` : v.name;
}
