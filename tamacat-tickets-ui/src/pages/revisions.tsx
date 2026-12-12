// The revisions of a repository (T-607): Redmine's /projects/{id}/repository/{repository}/revisions.
import { useEffect, useState } from 'react';
import Alert from '@cloudscape-design/components/alert';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Link from '@cloudscape-design/components/link';
import Pagination from '@cloudscape-design/components/pagination';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import Table from '@cloudscape-design/components/table';

import { api, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { formatTime } from '../lib/issues';
import { mount } from '../lib/mount';
import { projectPath } from '../lib/projects';
import { type Changeset, type Repo, repoName, revisionPath, revisionsPath } from '../lib/repository';
import { WikiText } from '../lib/TextEditor';
import { Shell, useFlash } from '../shell/Shell';

interface Data {
  project: { id: number; identifier: string; name: string };
  repository: Repo;
  repositories: Repo[];
  revisions: Changeset[];
  count: number;
  page: number;
  perPage: number;
  perPageOptions: number[];
}

/** /projects/{project}/repository/{repository}/revisions */
function location(): { project: string; repository: string } | null {
  const m = window.location.pathname.substring(boot.contextPath.length).match(/^\/projects\/([^/]+)\/repository\/([^/]+)\/revisions\/?$/);
  return m ? { project: decodeURIComponent(m[1]), repository: decodeURIComponent(m[2]) } : null;
}

/** String#truncate(30) of the committer */
const truncate = (s: string, n = 30) => (Array.from(s).length > n ? `${Array.from(s).slice(0, n - 3).join('')}...` : s);

function RevisionsPage() {
  const loc = location();
  const [data, setData] = useState<Data | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [rev, setRev] = useState('');
  const [flash] = useFlash();

  useEffect(() => {
    if (!loc) return;
    const p = new URLSearchParams(window.location.search);
    p.set('project', loc.project);
    p.set('repository', loc.repository);
    api
      .get<Data>(`/api/repository/revisions?${p.toString()}`)
      .then(setData)
      .catch((e) => setError(errorText(e)));
  }, []);

  const go = (params: Record<string, string>) => {
    const p = new URLSearchParams(window.location.search);
    Object.entries(params).forEach(([k, v]) => p.set(k, v));
    window.location.href = `${window.location.pathname}?${p.toString()}`;
  };

  const crumbs = data
    ? [
        { text: t('nav.projects'), href: '/projects' },
        { text: data.project.name, href: projectPath(data.project.identifier) },
        { text: t('repository.revisions'), href: revisionsPath(data.project.identifier, data.repository) },
      ]
    : [];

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
              counter={`(${data.count})`}
              actions={
                <SpaceBetween direction="horizontal" size="xs" alignItems="center">
                  {data.repositories.length > 1 && (
                    <Select
                      selectedOption={{ value: data.repository.identifierParam, label: repoName(data.repository) }}
                      options={data.repositories.map((r) => ({ value: r.identifierParam, label: repoName(r) }))}
                      ariaLabel={t('repository.repository')}
                      onChange={(e) => {
                        const r = data.repositories.find((x) => x.identifierParam === e.detail.selectedOption.value);
                        if (r) window.location.href = url(revisionsPath(data.project.identifier, r));
                      }}
                    />
                  )}
                  <Box variant="awsui-key-label">{t('repository.revision')}</Box>
                  <form
                    onSubmit={(e) => {
                      e.preventDefault();
                      window.location.href = url(
                        `${projectPath(data.project.identifier)}/repository/${encodeURIComponent(data.repository.identifierParam)}/revision?rev=${encodeURIComponent(rev)}`,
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
              {t('repository.revisions')}
            </Header>
          }
        >
          <SpaceBetween size="s">
            <Table
              variant="container"
              items={data.revisions}
              trackBy="id"
              empty={<Box color="text-body-secondary">{t('activity.noData')}</Box>}
              columnDefinitions={[
                {
                  id: 'id',
                  header: '#',
                  cell: (c) => (
                    <Link href={url(revisionPath(data.project.identifier, data.repository, c.identifier))}>
                      <span title={t('repository.revisionId', { value: c.formatIdentifier })}>{c.formatIdentifier}</span>
                    </Link>
                  ),
                },
                { id: 'date', header: t('repository.date'), cell: (c) => formatTime(c.committedOn) },
                {
                  id: 'author',
                  header: t('repository.author'),
                  cell: (c) => (c.user ? <Link href={url(`/users/${c.user.id}`)}>{c.user.name}</Link> : truncate(c.author)),
                },
                { id: 'comments', header: t('repository.comments'), cell: (c) => <WikiText html={c.html ?? ''} /> },
              ]}
            />
            <Pagination
              currentPageIndex={data.page}
              pagesCount={Math.max(1, Math.ceil(data.count / data.perPage))}
              onChange={(e) => go({ page: String(e.detail.currentPageIndex) })}
            />
            <Box fontSize="body-s" color="text-body-secondary">
              {t('repository.inRedmine')}
            </Box>
          </SpaceBetween>
        </ContentLayout>
      )}
    </Shell>
  );
}

mount(<RevisionsPage />);
