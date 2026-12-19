// The address of the page, and the path shown above it.
import { boot, t } from '../lib/boot';
import { projectPath } from '../lib/projects';

export interface ProjectRef {
  id: number;
  identifier: string;
  name: string;
}

export interface Crumb {
  text: string;
  href: string;
}

/** The parts of the address below the context path. */
export const segments = window.location.pathname.substring(boot.contextPath.length).split('/').filter(Boolean).map(decodeURIComponent);

export function param(name: string): string | null {
  return new URLSearchParams(window.location.search).get(name);
}

/** The projects, the project, one of its sections ("boards") and the pages in it. */
export function projectCrumbs(project: ProjectRef | null | undefined, title: string, section: string, ...pages: Crumb[]): Crumb[] {
  return [
    { text: t('nav.projects'), href: '/projects' },
    ...(project ? [{ text: project.name, href: projectPath(project.identifier) }, { text: title, href: `${projectPath(project.identifier)}/${section}` }, ...pages] : []),
  ];
}
