import { useEffect, useState } from 'react';
import Badge from '@cloudscape-design/components/badge';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Header from '@cloudscape-design/components/header';
import Link from '@cloudscape-design/components/link';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Table from '@cloudscape-design/components/table';
import TextFilter from '@cloudscape-design/components/text-filter';

import { api, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { DeleteProjectModal } from '../lib/project-delete';
import { projectPath } from '../lib/projects';
import { AdminShell, useAdminFlash } from './common';

interface Row {
  id: number;
  name: string;
  identifier: string;
  isPublic: boolean;
  createdOn: string | null;
  status: number;
  parentId: number | null;
  depth: number;
}

const STATUSES: [string, string][] = [
  ['', 'admin.project.statusAll'],
  ['1', 'project.active'],
  ['5', 'project.closed'],
  ['9', 'admin.project.archived'],
  ['10', 'admin.project.scheduled'],
];

function statusText(status: number): string {
  const s = STATUSES.find(([v]) => v === String(status));
  return s ? t(s[1]) : String(status);
}

/** Redmine: /admin/projects (ProjectAdminQuery): by status (active by default) and name; archive, unarchive, delete. */
export function AdminProjectsPage() {
  const params = new URLSearchParams(window.location.search);
  const [status, setStatus] = useState(params.get('status') ?? '1');
  const [name, setName] = useState(params.get('name') ?? '');
  const [rows, setRows] = useState<Row[]>([]);
  const [loading, setLoading] = useState(true);
  const [deleting, setDeleting] = useState<Row | null>(null);
  const [flash, push] = useAdminFlash();

  const load = (st = status, n = name) => {
    setLoading(true);
    api
      .get<{ projects: Row[] }>(`/api/admin/projects?status=${encodeURIComponent(st)}&name=${encodeURIComponent(n)}`)
      .then((r) => setRows(r.projects))
      .catch((e) => push('error', errorText(e)))
      .finally(() => setLoading(false));
  };

  useEffect(() => load(), []);

  const action = (row: Row, what: 'archive' | 'unarchive') => {
    api
      .post(`/api/projects/${row.id}/${what}`, {})
      .then(() => {
        push('success', t('common.saved'));
        load();
      })
      .catch((e) => push('error', errorText(e)));
  };

  // the subprojects deleted with a project: those listed under it
  const descendants = (row: Row): string[] => {
    const i = rows.indexOf(row);
    const out: string[] = [];
    for (let j = i + 1; j < rows.length && rows[j].depth > row.depth; j++) out.push(rows[j].name);
    return out;
  };

  return (
    <AdminShell crumbs={[{ text: t('admin.projects'), href: '/admin/projects' }]} flash={flash} contentType="table">
      <Table
        variant="full-page"
        loading={loading}
        loadingText={t('common.loading')}
        items={rows}
        trackBy="id"
        header={
          <Header
            variant="awsui-h1-sticky"
            counter={loading ? undefined : `(${rows.length})`}
            actions={
              <Button href={url('/projects/new')} iconName="add-plus" disabled={boot.readOnly}>
                {t('project.new')}
              </Button>
            }
          >
            {t('admin.projects')}
          </Header>
        }
        filter={
          <SpaceBetween direction="horizontal" size="s">
            <Select
              selectedOption={{ value: status, label: t(STATUSES.find(([v]) => v === status)?.[1] ?? 'admin.project.statusAll') }}
              options={STATUSES.map(([v, k]) => ({ value: v, label: t(k) }))}
              onChange={(e) => {
                const v = e.detail.selectedOption.value ?? '';
                setStatus(v);
                load(v, name);
              }}
            />
            <TextFilter
              filteringText={name}
              filteringPlaceholder={t('projects.filter')}
              onChange={(e) => setName(e.detail.filteringText)}
              onDelayedChange={(e) => load(status, e.detail.filteringText)}
            />
          </SpaceBetween>
        }
        empty={<Box textAlign="center" color="text-body-secondary">{t('projects.none')}</Box>}
        columnDefinitions={[
          {
            id: 'name',
            header: t('field.name'),
            cell: (p) => (
              <div style={{ paddingLeft: `${p.depth * 20}px` }}>
                {p.status === 1 || p.status === 5 ? <Link href={url(projectPath(p.identifier))}>{p.name}</Link> : p.name}
              </div>
            ),
          },
          { id: 'identifier', header: t('field.identifier'), cell: (p) => p.identifier },
          { id: 'public', header: t('field.public'), cell: (p) => (p.isPublic ? t('common.yes') : t('common.no')) },
          { id: 'created', header: t('field.createdOn'), cell: (p) => (p.createdOn ? new Date(p.createdOn).toLocaleDateString() : '') },
          {
            id: 'status',
            header: t('field.status'),
            cell: (p) => <Badge color={p.status === 1 ? 'green' : p.status === 10 ? 'red' : 'grey'}>{statusText(p.status)}</Badge>,
          },
          {
            id: 'actions',
            header: '',
            cell: (p) =>
              p.status === 10 ? null : (
                <SpaceBetween direction="horizontal" size="xs">
                  {p.status === 9 ? (
                    <Button variant="inline-link" disabled={boot.readOnly} onClick={() => action(p, 'unarchive')}>
                      {t('admin.project.unarchive')}
                    </Button>
                  ) : (
                    <Button
                      variant="inline-link"
                      disabled={boot.readOnly}
                      onClick={() => window.confirm(t('admin.project.archiveConfirm')) && action(p, 'archive')}
                    >
                      {t('admin.project.archive')}
                    </Button>
                  )}
                  <Button variant="inline-link" disabled={boot.readOnly} onClick={() => setDeleting(p)}>
                    {t('common.delete')}
                  </Button>
                </SpaceBetween>
              ),
          },
        ]}
      />
      <DeleteProjectModal
        project={deleting}
        subprojects={deleting ? descendants(deleting) : []}
        onClose={() => setDeleting(null)}
        onDeleted={() => {
          setDeleting(null);
          push('success', t('project.deleteScheduled'));
          load();
        }}
        onError={(e) => {
          setDeleting(null);
          push('error', errorText(e));
        }}
      />
    </AdminShell>
  );
}
