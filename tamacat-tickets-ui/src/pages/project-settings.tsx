import { useEffect, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Container from '@cloudscape-design/components/container';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Icon from '@cloudscape-design/components/icon';
import Input from '@cloudscape-design/components/input';
import Link from '@cloudscape-design/components/link';
import Modal from '@cloudscape-design/components/modal';
import RadioGroup from '@cloudscape-design/components/radio-group';
import Select, { type SelectProps } from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import Table from '@cloudscape-design/components/table';
import Tabs from '@cloudscape-design/components/tabs';

import { api, errorText, fieldError } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { mount } from '../lib/mount';
import { projectPath } from '../lib/projects';
import { InfoTab, IssuesTab, MembersTab, type SettingsData } from '../lib/project-settings-tabs';
import { Shell, useFlash } from '../shell/Shell';

interface ProjectRef {
  id: number;
  identifier: string;
  name: string;
}

interface VersionRow {
  version: { id: number; name: string; status: string; sharing: string; description: string | null; effectiveDate: string | null; wikiPageTitle: string | null };
  project: ProjectRef;
  shared: boolean;
  isDefault: boolean;
  wikiLink: boolean;
  wikiTitle: string;
  editable: boolean;
  deletable: boolean;
}

interface Category {
  id: number;
  name: string;
  issueCount: number;
  assignedTo: { id: number; name: string } | null;
}

interface Ref {
  id: number;
  name: string;
}

// ---- routes: /projects/{id}/settings[/versions|/categories], /projects/{id}/issue_categories/new, /issue_categories/{id}/edit

function route(): { view: string; project: string | null; tab: string | null; id: number | null } {
  const path = window.location.pathname.substring(boot.contextPath.length);
  let m = path.match(/^\/projects\/([^/]+)\/settings(?:\/([a-z_]+))?\/?$/);
  if (m) return { view: 'settings', project: decodeURIComponent(m[1]), tab: m[2] ?? new URLSearchParams(window.location.search).get('tab'), id: null };
  m = path.match(/^\/projects\/([^/]+)\/issue_categories\/new$/);
  if (m) return { view: 'category', project: decodeURIComponent(m[1]), tab: null, id: null };
  m = path.match(/^\/issue_categories\/(\d+)\/edit$/);
  return { view: 'category', project: null, tab: null, id: m ? Number(m[1]) : null };
}

const r = route();

function go(path: string): void {
  window.location.href = url(path);
}

function Loading() {
  return (
    <Box textAlign="center" padding="xxl">
      <Spinner size="large" />
    </Box>
  );
}

function crumbs(project: ProjectRef | null | undefined, extra: { text: string; href: string }[] = []) {
  return [
    { text: t('nav.projects'), href: '/projects' },
    ...(project
      ? [
          { text: project.name, href: projectPath(project.identifier) },
          { text: t('settings.title'), href: `${projectPath(project.identifier)}/settings` },
        ]
      : []),
    ...extra,
  ];
}

// ---- the versions tab ---------------------------------------------------------------------------------

function VersionsTab({ project, push }: { project: string; push: (type: 'success' | 'error', c: string) => void }) {
  const q = new URLSearchParams(window.location.search);
  const [status, setStatus] = useState(q.get('version_status') ?? 'open');
  const [name, setName] = useState(q.get('version_name') ?? '');
  const [rows, setRows] = useState<VersionRow[] | null>(null);

  const load = (s: string, n: string) => {
    const p = new URLSearchParams({ project, version_status: s, version_name: n });
    api
      .get<{ versions: VersionRow[] }>(`/api/versions/settings?${p.toString()}`)
      .then((d) => setRows(d.versions))
      .catch((e) => push('error', errorText(e)));
  };
  useEffect(() => load(status, name), []);

  const apply = (s: string, n: string) => {
    const p = new URLSearchParams({ version_status: s, version_name: n });
    window.history.replaceState(null, '', `${url(`${projectPath(project)}/settings/versions`)}?${p.toString()}`);
    load(s, n);
  };

  const remove = (v: VersionRow) => {
    if (!window.confirm(t('version.confirmDelete'))) return;
    api
      .del(`/api/versions/${v.version.id}`)
      .then(() => load(status, name))
      .catch((e) => push('error', errorText(e)));
  };

  const closeCompleted = () => {
    api
      .post('/api/versions/close_completed', { project })
      .then(() => load(status, name))
      .catch((e) => push('error', errorText(e)));
  };

  const statusOptions: SelectProps.Option[] = [
    { value: '', label: t('settings.all') },
    ...['open', 'locked', 'closed'].map((s) => ({ value: s, label: t(`version.status.${s}`) })),
  ];
  return (
    <Table
      loading={!rows}
      items={rows ?? []}
      variant="embedded"
      header={
        <Header
          actions={
            <SpaceBetween direction="horizontal" size="xs">
              {rows && rows.length > 0 && <Button onClick={closeCompleted}>{t('version.closeCompleted')}</Button>}
              <Button variant="primary" onClick={() => go(`${projectPath(project)}/versions/new`)}>
                {t('version.new')}
              </Button>
            </SpaceBetween>
          }
        >
          <SpaceBetween direction="horizontal" size="s" alignItems="end">
            <FormField label={t('settings.statusFilter')}>
              <Select
                selectedOption={statusOptions.find((o) => o.value === status) ?? statusOptions[0]}
                options={statusOptions}
                onChange={(e) => {
                  const s = e.detail.selectedOption.value ?? '';
                  setStatus(s);
                  apply(s, name);
                }}
              />
            </FormField>
            <FormField label={t('version.name')}>
              <Input value={name} onChange={(e) => setName(e.detail.value)} onKeyDown={(e) => e.detail.key === 'Enter' && apply(status, name)} />
            </FormField>
            <Button onClick={() => apply(status, name)}>{t('common.apply')}</Button>
            <Button
              variant="link"
              onClick={() => {
                setStatus('open');
                setName('');
                apply('open', '');
              }}
            >
              {t('common.clear')}
            </Button>
          </SpaceBetween>
        </Header>
      }
      empty={<Box color="text-body-secondary">{t('roadmap.noData')}</Box>}
      columnDefinitions={[
        {
          id: 'name',
          header: t('version.name'),
          cell: (v) => (
            <SpaceBetween direction="horizontal" size="xxs">
              {v.shared && <Icon name="share" ariaLabel={t('settings.shared')} />}
              <Link href={url(`/versions/${v.version.id}`)}>{v.shared ? `${v.project.name} - ${v.version.name}` : v.version.name}</Link>
            </SpaceBetween>
          ),
        },
        { id: 'default', header: t('version.defaultVersion'), cell: (v) => (v.isDefault ? <Icon name="check" /> : '') },
        { id: 'date', header: t('version.effectiveDate'), cell: (v) => v.version.effectiveDate ?? '' },
        { id: 'description', header: t('field.description'), cell: (v) => v.version.description ?? '' },
        { id: 'status', header: t('field.status'), cell: (v) => t(`version.status.${v.version.status}`) },
        { id: 'sharing', header: t('version.sharing'), cell: (v) => t(`version.sharing.${v.version.sharing}`) },
        {
          id: 'wiki',
          header: t('version.wikiPage'),
          cell: (v) =>
            v.wikiLink ? (
              <Link href={url(`${projectPath(v.project.identifier)}/wiki/${encodeURIComponent(v.wikiTitle)}`)}>{v.version.wikiPageTitle}</Link>
            ) : (
              v.version.wikiPageTitle ?? ''
            ),
        },
        {
          id: 'actions',
          header: '',
          cell: (v) =>
            v.editable && (
              <SpaceBetween direction="horizontal" size="xs">
                <Button variant="inline-link" onClick={() => go(`/versions/${v.version.id}/edit`)}>
                  {t('common.edit')}
                </Button>
                <Button variant="inline-link" disabled={!v.deletable} onClick={() => remove(v)}>
                  {t('common.delete')}
                </Button>
              </SpaceBetween>
            ),
        },
      ]}
    />
  );
}

// ---- the categories tab -------------------------------------------------------------------------------

function CategoriesTab({ project, push }: { project: string; push: (type: 'success' | 'error', c: string) => void }) {
  const [items, setItems] = useState<Category[] | null>(null);
  const [deleting, setDeleting] = useState<Category | null>(null);
  const [todo, setTodo] = useState('nullify');
  const [reassign, setReassign] = useState('');

  const load = () => {
    api
      .get<{ categories: Category[] }>(`/api/issue_categories?project=${encodeURIComponent(project)}`)
      .then((d) => setItems(d.categories))
      .catch((e) => push('error', errorText(e)));
  };
  useEffect(load, []);

  const destroy = (c: Category, withTodo: boolean) => {
    const p = new URLSearchParams();
    if (withTodo) {
      p.set('todo', todo);
      if (todo === 'reassign') p.set('reassign_to_id', reassign);
    }
    api
      .del(`/api/issue_categories/${c.id}${withTodo ? `?${p.toString()}` : ''}`)
      .then(() => {
        setDeleting(null);
        load();
      })
      .catch((e) => push('error', errorText(e)));
  };

  const remove = (c: Category) => {
    if (c.issueCount > 0) {
      setTodo('nullify');
      setReassign(String(items?.find((x) => x.id !== c.id)?.id ?? ''));
      setDeleting(c);
    } else if (window.confirm(t('category.confirmDelete'))) {
      destroy(c, false);
    }
  };

  const others: SelectProps.Option[] = (items ?? []).filter((x) => x.id !== deleting?.id).map((x) => ({ value: String(x.id), label: x.name }));
  return (
    <>
      <Table
        loading={!items}
        items={items ?? []}
        variant="embedded"
        header={
          <Header
            actions={
              <Button variant="primary" onClick={() => go(`${projectPath(project)}/issue_categories/new`)}>
                {t('category.new')}
              </Button>
            }
          />
        }
        empty={<Box color="text-body-secondary">{t('roadmap.noData')}</Box>}
        columnDefinitions={[
          { id: 'name', header: t('category.name'), cell: (c) => c.name },
          { id: 'assignee', header: t('field.assignedTo'), cell: (c) => c.assignedTo?.name ?? '' },
          {
            id: 'actions',
            header: '',
            cell: (c) => (
              <SpaceBetween direction="horizontal" size="xs">
                <Button variant="inline-link" onClick={() => go(`/issue_categories/${c.id}/edit`)}>
                  {t('common.edit')}
                </Button>
                <Button variant="inline-link" onClick={() => remove(c)}>
                  {t('common.delete')}
                </Button>
              </SpaceBetween>
            ),
          },
        ]}
      />
      <Modal
        visible={deleting !== null}
        onDismiss={() => setDeleting(null)}
        header={`${t('category.delete')}: ${deleting?.name ?? ''}`}
        footer={
          <Box float="right">
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" onClick={() => setDeleting(null)}>
                {t('common.cancel')}
              </Button>
              <Button variant="primary" onClick={() => deleting && destroy(deleting, true)}>
                {t('common.apply')}
              </Button>
            </SpaceBetween>
          </Box>
        }
      >
        <SpaceBetween size="m">
          <Box>{t('category.deleteQuestion', { count: deleting?.issueCount ?? 0 })}</Box>
          <RadioGroup
            value={todo}
            onChange={(e) => setTodo(e.detail.value)}
            items={[
              { value: 'nullify', label: t('category.nullify') },
              ...(others.length > 0 ? [{ value: 'reassign', label: t('category.reassign') }] : []),
            ]}
          />
          {todo === 'reassign' && (
            <Select
              selectedOption={others.find((o) => o.value === reassign) ?? null}
              options={others}
              onChange={(e) => setReassign(e.detail.selectedOption.value ?? '')}
            />
          )}
        </SpaceBetween>
      </Modal>
    </>
  );
}

// ---- the forums tab (T-602) ---------------------------------------------------------------------------

interface BoardRow {
  id: number;
  name: string;
  description: string;
  parentId: number | null;
  position: number | null;
  level: number;
}

function BoardsTab({ project, push }: { project: string; push: (type: 'success' | 'error', c: string) => void }) {
  const [items, setItems] = useState<BoardRow[] | null>(null);
  const load = () => {
    api
      .get<{ boards: BoardRow[] }>(`/api/boards?project=${encodeURIComponent(project)}`)
      .then((d) => setItems(d.boards))
      .catch((e) => push('error', errorText(e)));
  };
  useEffect(load, []);
  // acts_as_positioned among the siblings: up and down swap with the neighbour
  const siblings = (b: BoardRow) => (items ?? []).filter((x) => x.parentId === b.parentId);
  const move = (b: BoardRow, delta: number) => {
    const list = siblings(b);
    const other = list[list.findIndex((x) => x.id === b.id) + delta];
    if (!other) return;
    api
      .put(`/api/boards/${b.id}`, { board: { position: other.position } })
      .then(load)
      .catch((e) => push('error', errorText(e)));
  };
  const remove = (b: BoardRow) => {
    if (!window.confirm(t('board.confirmDelete'))) return;
    api
      .del(`/api/boards/${b.id}`)
      .then(load)
      .catch((e) => push('error', errorText(e)));
  };
  return (
    <Table
      loading={!items}
      items={items ?? []}
      variant="embedded"
      header={
        <Header
          actions={
            <Button variant="primary" onClick={() => go(`${projectPath(project)}/boards/new`)}>
              {t('board.new')}
            </Button>
          }
        />
      }
      empty={<Box color="text-body-secondary">{t('roadmap.noData')}</Box>}
      columnDefinitions={[
        {
          id: 'name',
          header: t('board.board'),
          cell: (b) => <div style={{ paddingLeft: `${b.level * 16}px` }}>{b.name}</div>,
        },
        { id: 'description', header: t('board.description'), cell: (b) => b.description },
        {
          id: 'order',
          header: '',
          cell: (b) => {
            const list = siblings(b);
            const i = list.findIndex((x) => x.id === b.id);
            return (
              <SpaceBetween direction="horizontal" size="xxs">
                <Button variant="inline-icon" iconName="angle-up" ariaLabel={t('board.moveUp')} disabled={i <= 0} onClick={() => move(b, -1)} />
                <Button
                  variant="inline-icon"
                  iconName="angle-down"
                  ariaLabel={t('board.moveDown')}
                  disabled={i >= list.length - 1}
                  onClick={() => move(b, 1)}
                />
              </SpaceBetween>
            );
          },
        },
        {
          id: 'actions',
          header: '',
          cell: (b) => (
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="inline-link" onClick={() => go(`${projectPath(project)}/boards/${b.id}/edit`)}>
                {t('common.edit')}
              </Button>
              <Button variant="inline-link" onClick={() => remove(b)}>
                {t('common.delete')}
              </Button>
            </SpaceBetween>
          ),
        },
      ]}
    />
  );
}

// ---- the settings page -------------------------------------------------------------------------------

function SettingsPage() {
  const [flash, push] = useFlash();
  const [data, setData] = useState<SettingsData | null>(null);
  const key = r.project ?? '';

  const load = () =>
    api
      .get<SettingsData>(`/api/projects/${encodeURIComponent(key)}/settings`)
      .then(setData)
      .catch((e) => push('error', errorText(e)));
  useEffect(() => {
    void load();
  }, []);

  const tabs = data?.tabs ?? null;
  const [selected, setSelected] = useState<string | null>(r.tab);
  const active = tabs && selected && tabs.includes(selected) ? selected : tabs?.[0];
  const content = (id: string) => {
    if (!data) return null;
    switch (id) {
      case 'info':
        return <InfoTab key={`info-${data.project.name}`} data={data} push={push} onSaved={load} />;
      case 'members':
        return <MembersTab data={data} push={push} onSaved={load} />;
      case 'issues':
        return <IssuesTab data={data} push={push} onSaved={load} />;
      case 'versions':
        return <VersionsTab project={key} push={push} />;
      case 'boards':
        return <BoardsTab project={key} push={push} />;
      default:
        return <CategoriesTab project={key} push={push} />;
    }
  };
  return (
    <Shell active="/projects" flash={flash} breadcrumbs={crumbs(data?.project ?? null)}>
      {!tabs ? (
        <Loading />
      ) : (
        <SpaceBetween size="l">
          <Header variant="h1">{t('settings.title')}</Header>
          <Container>
            <Tabs
              activeTabId={active}
              onChange={(e) => {
                setSelected(e.detail.activeTabId);
                window.history.replaceState(null, '', url(`${projectPath(key)}/settings/${e.detail.activeTabId}`));
              }}
              tabs={tabs.map((id) => ({ id, label: t(`settings.tab.${id}`), content: content(id) }))}
            />
          </Container>
        </SpaceBetween>
      )}
    </Shell>
  );
}

// ---- new / edit category ------------------------------------------------------------------------------

function CategoryForm() {
  const [flash, push] = useFlash();
  const [project, setProject] = useState<ProjectRef | null>(null);
  const [assignable, setAssignable] = useState<Ref[] | null>(null);
  const [name, setName] = useState('');
  const [assignee, setAssignee] = useState('');
  const [error, setError] = useState<unknown>(null);
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    const req = r.id
      ? api.get<{ category: Category; project: ProjectRef; assignable: Ref[] }>(`/api/issue_categories/${r.id}`).then((d) => {
          setName(d.category.name);
          setAssignee(d.category.assignedTo ? String(d.category.assignedTo.id) : '');
          return d;
        })
      : api.get<{ project: ProjectRef; assignable: Ref[] }>(`/api/issue_categories?project=${encodeURIComponent(r.project ?? '')}`);
    req
      .then((d) => {
        setProject(d.project);
        setAssignable(d.assignable);
      })
      .catch((e) => push('error', errorText(e)));
  }, []);

  const back = () => go(`${projectPath(project?.identifier ?? r.project ?? '')}/settings/categories`);
  const save = () => {
    setSaving(true);
    setError(null);
    const issue_category = { name, assigned_to_id: assignee };
    const req = r.id
      ? api.put(`/api/issue_categories/${r.id}`, { issue_category })
      : api.post('/api/issue_categories', { project: r.project, issue_category });
    req.then(back).catch((e) => {
      setError(e);
      setSaving(false);
    });
  };

  const title = r.id ? t('category.edit') : t('category.new');
  const options: SelectProps.Option[] = [{ value: '', label: '-' }, ...(assignable ?? []).map((u) => ({ value: String(u.id), label: u.name }))];
  return (
    <Shell active="/projects" flash={flash} contentType="form" breadcrumbs={crumbs(project, [{ text: title, href: '#' }])}>
      {!assignable ? (
        <Loading />
      ) : (
        <Form
          header={<Header variant="h1">{title}</Header>}
          errorText={error && !fieldError(error, 'name') ? errorText(error) : null}
          actions={
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" onClick={back}>
                {t('common.cancel')}
              </Button>
              <Button variant="primary" loading={saving} onClick={save}>
                {r.id ? t('common.save') : t('timelog.create')}
              </Button>
            </SpaceBetween>
          }
        >
          <Container>
            <SpaceBetween size="l">
              <FormField label={`${t('field.name')} *`} errorText={fieldError(error, 'name')}>
                <Input value={name} onChange={(e) => setName(e.detail.value)} />
              </FormField>
              <FormField label={t('field.assignedTo')}>
                <Select
                  selectedOption={options.find((o) => o.value === assignee) ?? options[0]}
                  options={options}
                  onChange={(e) => setAssignee(e.detail.selectedOption.value ?? '')}
                />
              </FormField>
            </SpaceBetween>
          </Container>
        </Form>
      )}
    </Shell>
  );
}

mount(r.view === 'settings' ? <SettingsPage /> : <CategoryForm />);
