import { useEffect, useState } from 'react';
import Badge from '@cloudscape-design/components/badge';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Header from '@cloudscape-design/components/header';
import Link from '@cloudscape-design/components/link';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Table from '@cloudscape-design/components/table';
import TextFilter from '@cloudscape-design/components/text-filter';
import Toggle from '@cloudscape-design/components/toggle';

import { api, errorText } from '../lib/api';
import { t, url } from '../lib/boot';
import { mount } from '../lib/mount';
import { excerpt, PROJECT_CLOSED, projectPath, type ProjectSummary } from '../lib/projects';
import { Shell, useFlash } from '../shell/Shell';

/** The projects the user may see, as a tree (Redmine: /projects). Active ones by default. */
function ProjectsPage() {
  const [projects, setProjects] = useState<ProjectSummary[]>([]);
  const [creatable, setCreatable] = useState(false);
  const [loading, setLoading] = useState(true);
  const [closed, setClosed] = useState(false);
  const [filter, setFilter] = useState('');
  const [flash, push] = useFlash();

  useEffect(() => {
    setLoading(true);
    api
      .get<{ projects: ProjectSummary[]; creatable: boolean }>(`/api/projects${closed ? '?closed=1' : ''}`)
      .then((r) => {
        setProjects(r.projects);
        setCreatable(r.creatable);
      })
      .catch((e) => push('error', errorText(e)))
      .finally(() => setLoading(false));
  }, [closed]);

  const f = filter.trim().toLowerCase();
  const items = f
    ? projects.filter((p) => p.name.toLowerCase().includes(f) || p.identifier.toLowerCase().includes(f))
    : projects;

  return (
    <Shell active="/projects" flash={flash} contentType="table">
      <Table
        variant="full-page"
        loading={loading}
        loadingText={t('common.loading')}
        items={items}
        trackBy="id"
        header={
          <Header
            variant="awsui-h1-sticky"
            counter={loading ? undefined : `(${items.length})`}
            actions={
              <SpaceBetween direction="horizontal" size="m" alignItems="center">
                <Toggle checked={closed} onChange={(e) => setClosed(e.detail.checked)}>
                  {t('projects.showClosed')}
                </Toggle>
                {creatable && (
                  <Button href={url('/projects/new')} iconName="add-plus">
                    {t('project.new')}
                  </Button>
                )}
              </SpaceBetween>
            }
          >
            {t('nav.projects')}
          </Header>
        }
        filter={
          <TextFilter
            filteringText={filter}
            filteringPlaceholder={t('projects.filter')}
            onChange={(e) => setFilter(e.detail.filteringText)}
          />
        }
        empty={<Box textAlign="center" color="text-body-secondary">{t('projects.none')}</Box>}
        columnDefinitions={[
          {
            id: 'name',
            header: t('field.name'),
            cell: (p) => (
              // indentation shows the tree; not while filtering
              <Box padding={{ left: f ? 'n' : (['n', 'l', 'xxl', 'xxxl'][Math.min(p.depth ?? 0, 3)] as 'n') }}>
                <SpaceBetween direction="horizontal" size="xs">
                  <Link href={url(projectPath(p.identifier))}>{p.name}</Link>
                  {p.status === PROJECT_CLOSED && <Badge color="grey">{t('project.closed')}</Badge>}
                </SpaceBetween>
              </Box>
            ),
          },
          { id: 'identifier', header: t('field.identifier'), cell: (p) => p.identifier },
          { id: 'description', header: t('field.description'), cell: (p) => excerpt(p.description) },
          {
            id: 'public',
            header: t('field.public'),
            cell: (p) => (p.isPublic ? t('common.yes') : t('common.no')),
          },
        ]}
      />
    </Shell>
  );
}

mount(<ProjectsPage />);
