/** Project data from /api/projects. */
export interface ProjectSummary {
  id: number;
  identifier: string;
  name: string;
  description: string | null;
  isPublic: boolean;
  /** 1 active, 5 closed */
  status: number;
  parentId: number | null;
  depth?: number;
}

export const PROJECT_CLOSED = 5;

/** The URL of a project page (Redmine's /projects/{identifier}). */
export function projectPath(identifier: string): string {
  return `/projects/${encodeURIComponent(identifier)}`;
}

/** The project identifier of a /projects/{identifier} page. */
export function projectFromLocation(contextPath: string): string {
  const rest = window.location.pathname.substring(contextPath.length + '/projects/'.length);
  return decodeURIComponent(rest.split('/')[0] ?? '');
}

/** The first line of a description, for lists. */
export function excerpt(text: string | null, max = 120): string {
  if (!text) return '';
  const line = text.split(/\r?\n/).find((l) => l.trim() !== '') ?? '';
  return line.length > max ? line.substring(0, max) + '…' : line;
}
