// A revision (T-607): Redmine's /projects/{id}/repository/{repository}/revisions/{rev} (and .../revision?rev=).
import { type ReactNode, useEffect, useState } from 'react';
import Alert from '@cloudscape-design/components/alert';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import KeyValuePairs from '@cloudscape-design/components/key-value-pairs';
import Link from '@cloudscape-design/components/link';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';

import { api, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { formatTime, issuePath } from '../lib/issues';
import { mount } from '../lib/mount';
import { projectPath } from '../lib/projects';
import { type Changeset, type Repo, repoName, revisionPath, revisionsPath } from '../lib/repository';
import { WikiText } from '../lib/TextEditor';
import { Shell, useFlash } from '../shell/Shell';

interface Change {
  action: 'A' | 'M' | 'D' | 'C' | 'R';
  path: string;
  fromPath?: string | null;
  fromRevision?: string | null;
  revision?: string | null;
}

interface Data {
  project: { id: number; identifier: string; name: string };
  repository: Repo;
  repositories: Repo[];
  browse: boolean;
  changeset: Changeset;
  previous?: Changeset;
  next?: Changeset;
  parents: Changeset[];
  children: Changeset[];
  issues: { id: number; tracker: string; subject: string; closed: boolean }[];
  changes?: Change[];
}

/** /projects/{project}/repository/{repository}/revisions/{rev} or .../revision?rev= */
function location(): { project: string; repository: string; rev: string } | null {
  const path = window.location.pathname.substring(boot.contextPath.length);
  let m = path.match(/^\/projects\/([^/]+)\/repository\/([^/]+)\/revisions\/([^/]+)\/?$/);
  if (m) return { project: decodeURIComponent(m[1]), repository: decodeURIComponent(m[2]), rev: decodeURIComponent(m[3]) };
  m = path.match(/^\/projects\/([^/]+)\/repository\/([^/]+)\/revision\/?$/);
  if (m) return { project: decodeURIComponent(m[1]), repository: decodeURIComponent(m[2]), rev: new URLSearchParams(window.location.search).get('rev') ?? '' };
  return null;
}

/** render_changeset_changes: a tree by directory (keys are the paths so far), sorted by path. */
interface Node {
  sub?: Map<string, Node>;
  change?: Change;
}
function changeTree(changes: Change[]): Map<string, Node> {
  const root: Node = {};
  for (const c of changes) {
    let p = root;
    let path = '';
    for (const dir of c.path.split('/').filter((d) => d.trim() !== '')) {
      path += `/${dir}`;
      p.sub ??= new Map();
      if (!p.sub.has(path)) p.sub.set(path, {});
      p = p.sub.get(path)!;
    }
    p.change = c;
  }
  return root.sub ?? new Map();
}

const ACTION_COLOR: Record<string, string> = { A: '#2f9e44', M: '#1971c2', C: '#9c36b5', R: '#e8590c', D: '#c92a2a' };

function Tree({ tree }: { tree: Map<string, Node> }): ReactNode {
  const keys = [...tree.keys()].sort();
  return (
    <ul style={{ listStyle: 'none', paddingLeft: '1.2rem', margin: 0 }}>
      {keys.map((key) => {
        const node = tree.get(key)!;
        const name = key.substring(key.lastIndexOf('/') + 1);
        if (node.sub) {
          return (
            <li key={key}>
              <span aria-hidden>📂 </span>
              {name}
              <Tree tree={node.sub} />
            </li>
          );
        }
        const c = node.change!;
        return (
          <li key={key}>
            <span
              title={t(`repository.action.${c.action}`)}
              style={{ display: 'inline-block', width: '1.2rem', fontWeight: 'bold', color: ACTION_COLOR[c.action] }}
            >
              {c.action}
            </span>
            <span style={{ textDecoration: c.action === 'D' ? 'line-through' : undefined }}>{name}</span>
            {c.revision ? ` - ${c.revision}` : ''}
            {c.fromPath ? (
              <Box variant="span" color="text-body-secondary">
                {' '}
                {c.fromPath}
              </Box>
            ) : null}
          </li>
        );
      })}
    </ul>
  );
}

function RevisionPage() {
  const loc = location();
  const [data, setData] = useState<Data | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [rev, setRev] = useState(loc?.rev ?? '');
  const [flash] = useFlash();

  useEffect(() => {
    if (!loc) return;
    const p = new URLSearchParams({ project: loc.project, repository: loc.repository, rev: loc.rev });
    api
      .get<Data>(`/api/repository/revision?${p.toString()}`)
      .then(setData)
      .catch((e) => setError(errorText(e)));
  }, []);

  const project = data?.project.identifier ?? loc?.project ?? '';
  const crumbs = data
    ? [
        { text: t('nav.projects'), href: '/projects' },
        { text: data.project.name, href: projectPath(project) },
        { text: t('repository.revisions'), href: revisionsPath(project, data.repository) },
        { text: `${t('repository.revision')} ${data.changeset.formatIdentifier}`, href: '#' },
      ]
    : [];
  const link = (c: Changeset, text?: string) =>
    data && (
      <Link href={url(revisionPath(project, data.repository, c.identifier))}>
        <span title={t('repository.revisionId', { value: c.formatIdentifier })}>{text ?? c.formatIdentifier}</span>
      </Link>
    );
  const join = (list: Changeset[]) =>
    list.map((c, i) => (
      <span key={c.id}>
        {i > 0 && ', '}
        {link(c)}
      </span>
    ));

  return (
    <Shell active="/projects" flash={flash} breadcrumbs={crumbs}>
      {error ? (
        <Alert type="error">{error}</Alert>
      ) : !data ? (
        <Box textAlign="center" padding="xxl">
          <Spinner size="large" />
        </Box>
      ) : (
        <ContentLayout
          header={
            <Header
              variant="h1"
              description={data.repositories.length > 1 ? repoName(data.repository) : undefined}
              actions={
                <SpaceBetween direction="horizontal" size="xs" alignItems="center">
                  <span>
                    {'« '}
                    {data.previous ? link(data.previous, t('repository.previous')) : t('repository.previous')}
                    {' | '}
                    {data.next ? link(data.next, t('repository.next')) : t('repository.next')}
                    {' »'}
                  </span>
                  <form
                    onSubmit={(e) => {
                      e.preventDefault();
                      window.location.href = url(
                        `${projectPath(project)}/repository/${encodeURIComponent(data.repository.identifierParam)}/revision?rev=${encodeURIComponent(rev)}`,
                      );
                    }}
                  >
                    <SpaceBetween direction="horizontal" size="xs">
                      <div style={{ width: '8rem' }}>
                        <Input value={rev} onChange={(e) => setRev(e.detail.value)} ariaLabel={t('repository.revision')} />
                      </div>
                      <Button formAction="submit">{t('repository.view')}</Button>
                    </SpaceBetween>
                  </form>
                </SpaceBetween>
              }
            >
              {`${t('repository.revision')} ${data.changeset.formatIdentifier}`}
            </Header>
          }
        >
          <SpaceBetween size="m">
            <Container>
              <SpaceBetween size="m">
                <KeyValuePairs
                  columns={3}
                  items={[
                    {
                      label: t('repository.author'),
                      value: data.changeset.user ? (
                        <Link href={url(`/users/${data.changeset.user.id}`)}>{data.changeset.user.name}</Link>
                      ) : (
                        data.changeset.author
                      ),
                    },
                    { label: t('repository.date'), value: formatTime(data.changeset.committedOn) },
                    ...(data.changeset.scmid ? [{ label: 'ID', value: <code>{data.changeset.scmid}</code> }] : []),
                    ...(data.parents.length > 0 ? [{ label: t('repository.parent'), value: <>{join(data.parents)}</> }] : []),
                    ...(data.children.length > 0 ? [{ label: t('repository.child'), value: <>{join(data.children)}</> }] : []),
                  ]}
                />
                <WikiText html={data.changeset.html ?? ''} />
              </SpaceBetween>
            </Container>
            {data.issues.length > 0 && (
              <Container header={<Header variant="h2">{t('repository.relatedIssues')}</Header>}>
                <ul style={{ margin: 0 }}>
                  {data.issues.map((i) => (
                    <li key={i.id}>
                      <Link href={url(issuePath(i.id))}>
                        <span style={{ textDecoration: i.closed ? 'line-through' : undefined }}>{`${i.tracker} #${i.id}`}</span>
                      </Link>
                      {`: ${i.subject}`}
                    </li>
                  ))}
                </ul>
              </Container>
            )}
            {data.changes && (
              <Container
                header={<Header variant="h2">{t('repository.changes')}</Header>}
                footer={
                  <Box fontSize="body-s" color="text-body-secondary">
                    <SpaceBetween direction="horizontal" size="m">
                      {(['A', 'M', 'C', 'R', 'D'] as const).map((a) => (
                        <span key={a}>
                          <b style={{ color: ACTION_COLOR[a] }}>{a}</b> {t(`repository.action.${a}`)}
                        </span>
                      ))}
                      <span>{t('repository.inRedmine')}</span>
                    </SpaceBetween>
                  </Box>
                }
              >
                <div style={{ marginLeft: '-1.2rem' }}>
                  <Tree tree={changeTree(data.changes)} />
                </div>
              </Container>
            )}
          </SpaceBetween>
        </ContentLayout>
      )}
    </Shell>
  );
}

mount(<RevisionPage />);
