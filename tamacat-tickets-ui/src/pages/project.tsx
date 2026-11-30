import { useEffect, useState } from 'react';
import Alert from '@cloudscape-design/components/alert';
import Box from '@cloudscape-design/components/box';
import ColumnLayout from '@cloudscape-design/components/column-layout';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Header from '@cloudscape-design/components/header';
import KeyValuePairs from '@cloudscape-design/components/key-value-pairs';
import Link from '@cloudscape-design/components/link';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import Table from '@cloudscape-design/components/table';

import { api, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { mount } from '../lib/mount';
import { PROJECT_CLOSED, projectFromLocation, projectPath, type ProjectSummary } from '../lib/projects';
import { Shell, useFlash } from '../shell/Shell';

interface TrackerCount {
  id: number;
  name: string;
  open: number;
  closed: number;
  total: number;
}

interface Overview {
  project: ProjectSummary & { homepage: string | null; createdOn: string | null };
  ancestors: { identifier: string; name: string }[];
  subprojects: ProjectSummary[];
  members: { roleId: number; role: string; principals: { id: number; name: string; group: boolean }[] }[];
  issues: { withSubprojects: boolean; visible: boolean; trackers: TrackerCount[]; open: number; closed: number; total: number };
  wiki: boolean;
  timeEntries: boolean;
  roadmap: boolean;
  settings: boolean;
}

/** A project's overview (Redmine: /projects/{identifier}). */
function ProjectPage() {
  const identifier = projectFromLocation(boot.contextPath);
  const [data, setData] = useState<Overview | null>(null);
  const [flash, push] = useFlash();

  useEffect(() => {
    api
      .get<Overview>(`/api/projects/${encodeURIComponent(identifier)}`)
      .then(setData)
      .catch((e) => push('error', errorText(e)));
  }, []);

  const p = data?.project;
  const breadcrumbs = [
    { text: t('nav.projects'), href: '/projects' },
    ...(data?.ancestors ?? []).map((a) => ({ text: a.name, href: projectPath(a.identifier) })),
    ...(p ? [{ text: p.name, href: projectPath(p.identifier) }] : []),
  ];

  return (
    <Shell active="/projects" flash={flash} breadcrumbs={breadcrumbs}>
      {!data || !p ? (
        <Box textAlign="center" padding="xxl">
          <Spinner size="large" />
        </Box>
      ) : (
        <ContentLayout
          header={
            <Header
              variant="h1"
              description={p.identifier}
              actions={
                <SpaceBetween direction="horizontal" size="s">
                  <Link href={url(`${projectPath(p.identifier)}/activity`)}>{t('nav.activity')}</Link>
                  {data.issues.visible && <Link href={url(`${projectPath(p.identifier)}/issues`)}>{t('nav.issues')}</Link>}
                  {data.wiki && <Link href={url(`${projectPath(p.identifier)}/wiki`)}>{t('wiki.title')}</Link>}
                  {data.roadmap && <Link href={url(`${projectPath(p.identifier)}/roadmap`)}>{t('roadmap.title')}</Link>}
                  {data.timeEntries && <Link href={url(`${projectPath(p.identifier)}/time_entries`)}>{t('timelog.title')}</Link>}
                  {data.settings && <Link href={url(`${projectPath(p.identifier)}/settings`)}>{t('settings.title')}</Link>}
                  <Link href={url(`${projectPath(p.identifier)}/search`)}>{t('nav.search')}</Link>
                </SpaceBetween>
              }
            >
              {p.name}
            </Header>
          }
        >
          <SpaceBetween size="l">
            {p.status === PROJECT_CLOSED && <Alert type="info">{t('project.closedNotice')}</Alert>}
            <Container header={<Header variant="h2">{t('project.overview')}</Header>}>
              <SpaceBetween size="m">
                {p.description ? <div className="ttkt-pre">{p.description}</div> : null}
                <KeyValuePairs
                  columns={3}
                  items={[
                    {
                      label: t('field.homepage'),
                      value: p.homepage ? (
                        <Link href={p.homepage} external>
                          {p.homepage}
                        </Link>
                      ) : (
                        '-'
                      ),
                    },
                    { label: t('field.public'), value: p.isPublic ? t('common.yes') : t('common.no') },
                    { label: t('field.identifier'), value: p.identifier },
                  ]}
                />
              </SpaceBetween>
            </Container>

            <ColumnLayout columns={2}>
              {data.issues.visible ? (
                <Table
                  header={
                    <Header
                      variant="h2"
                      description={data.issues.withSubprojects ? t('project.issuesWithSubprojects') : undefined}
                    >
                      {t('project.issueTracking')}
                    </Header>
                  }
                  items={data.issues.trackers}
                  trackBy="id"
                  empty={<Box color="text-body-secondary">{t('project.noTrackers')}</Box>}
                  footer={
                    data.issues.trackers.length > 0 ? (
                      <Box>{t('project.totals', { open: data.issues.open, closed: data.issues.closed, total: data.issues.total })}</Box>
                    ) : undefined
                  }
                  columnDefinitions={[
                    { id: 'tracker', header: t('field.tracker'), cell: (c) => c.name },
                    { id: 'open', header: t('project.open'), cell: (c) => c.open },
                    { id: 'closed', header: t('project.closedIssues'), cell: (c) => c.closed },
                    { id: 'total', header: t('project.total'), cell: (c) => c.total },
                  ]}
                />
              ) : (
                <Container header={<Header variant="h2">{t('project.issueTracking')}</Header>}>
                  <Box color="text-body-secondary">{t('project.noIssueAccess')}</Box>
                </Container>
              )}

              <SpaceBetween size="l">
                <Container header={<Header variant="h2">{t('project.members')}</Header>}>
                  {data.members.length === 0 ? (
                    <Box color="text-body-secondary">{t('project.noMembers')}</Box>
                  ) : (
                    <KeyValuePairs
                      columns={1}
                      items={data.members.map((m) => ({
                        label: m.role,
                        value: m.principals.map((pr) => pr.name).join(', '),
                      }))}
                    />
                  )}
                </Container>
                {data.subprojects.length > 0 && (
                  <Container header={<Header variant="h2">{t('project.subprojects')}</Header>}>
                    <SpaceBetween size="xs">
                      {data.subprojects.map((s) => (
                        <Link key={s.id} href={url(projectPath(s.identifier))}>
                          {s.name}
                        </Link>
                      ))}
                    </SpaceBetween>
                  </Container>
                )}
              </SpaceBetween>
            </ColumnLayout>
          </SpaceBetween>
        </ContentLayout>
      )}
    </Shell>
  );
}

mount(<ProjectPage />);
