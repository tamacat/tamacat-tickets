// Repositories' revisions (T-607): shared types and paths.
import { t } from './boot';
import { projectPath } from './projects';

export interface Repo {
  id: number;
  identifier: string | null;
  identifierParam: string;
  isDefault: boolean;
  scm: string;
  name: string | null;
}

export interface Changeset {
  id: number;
  revision: string;
  identifier: string;
  formatIdentifier: string;
  scmid?: string | null;
  committedOn: string | null;
  author: string;
  user?: { id: number; name: string };
  html?: string;
}

/** Repository#name: the identifier, else "Main repository", else the SCM. */
export const repoName = (r: Repo) => r.name ?? t('repository.main');

/** /projects/{project}/repository/{identifier_param}/revisions[/{identifier}] */
export const revisionsPath = (project: string, repo: Repo) => `${projectPath(project)}/repository/${encodeURIComponent(repo.identifierParam)}/revisions`;
export const revisionPath = (project: string, repo: Repo, identifier: string) =>
  `${revisionsPath(project, repo)}/${encodeURIComponent(identifier)}`;
