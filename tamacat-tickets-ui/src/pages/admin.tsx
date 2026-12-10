import Box from '@cloudscape-design/components/box';
import ColumnLayout from '@cloudscape-design/components/column-layout';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Header from '@cloudscape-design/components/header';
import Icon, { type IconProps } from '@cloudscape-design/components/icon';
import Link from '@cloudscape-design/components/link';
import SpaceBetween from '@cloudscape-design/components/space-between';

import { boot, t, url } from '../lib/boot';
import { mount } from '../lib/mount';
import { AuditLogPage } from '../admin/audit';
import { AuthSourceFormPage, AuthSourcesPage } from '../admin/auth-sources';
import { AdminShell, useAdminFlash } from '../admin/common';
import { CustomFieldEnumerationsPage, CustomFieldFormPage, CustomFieldsPage } from '../admin/custom-fields';
import { EnumerationFormPage, EnumerationsPage } from '../admin/enumerations';
import { InfoPage } from '../admin/info';
import { AdminProjectsPage } from '../admin/projects';
import { RoleFormPage, RolePermissionsPage, RolesPage } from '../admin/roles';
import { SettingsPage } from '../admin/settings';
import { StatusFormPage, StatusesPage } from '../admin/statuses';
import { TrackerFieldsPage, TrackerFormPage, TrackersPage } from '../admin/trackers';
import { GroupFormPage, GroupsPage, UserFormPage, UsersPage } from '../admin/users';
import { WorkflowCopyPage, WorkflowPermissionsPage, WorkflowsPage } from '../admin/workflows';

const MENU: [string, string, IconProps.Name][] = [
  ['/admin/projects', 'admin.projects', 'folder'],
  ['/users', 'admin.users', 'user-profile'],
  ['/groups', 'admin.groups', 'group'],
  ['/roles', 'admin.roles', 'lock-private'],
  ['/trackers', 'admin.trackers', 'list-view'],
  ['/issue_statuses', 'admin.issueStatuses', 'status-positive'],
  ['/workflows', 'admin.workflows', 'shrink'],
  ['/custom_fields', 'admin.customFields', 'edit'],
  ['/enumerations', 'admin.enumerations', 'menu'],
  ['/settings', 'admin.settings', 'settings'],
  ['/admin/audit', 'admin.audit.title', 'file'],
  ['/admin/info', 'admin.info.title', 'status-info'],
];

/** LDAP authentication only when it is on (T-404). */
const menu = () => (boot.ldap ? [...MENU.slice(0, 10), ['/auth_sources', 'admin.authSources', 'key'] as [string, string, IconProps.Name], ...MENU.slice(10)] : MENU);

/** Administration (Redmine: /admin). */
function AdminIndex() {
  const [flash] = useAdminFlash();
  return (
    <AdminShell crumbs={[]} flash={flash}>
      <ContentLayout header={<Header variant="h1" description={`tamacat-tickets ${boot.version}`}>{t('admin.title')}</Header>}>
        <Container>
          <ColumnLayout columns={3} variant="text-grid">
            {menu().map(([href, key, icon]) => (
              <SpaceBetween key={href} direction="horizontal" size="xs" alignItems="center">
                <Icon name={icon} />
                <Link href={url(href)} fontSize="heading-s">{t(key)}</Link>
              </SpaceBetween>
            ))}
          </ColumnLayout>
        </Container>
        <Box margin={{ top: 'l' }} color="text-body-secondary">{t('admin.notice')}</Box>
      </ContentLayout>
    </AdminShell>
  );
}

/** The page of an administration path (the paths of Redmine). */
function route(path: string) {
  const seg = path.split('/').filter((s) => s);
  const num = (s?: string) => (s && /^\d+$/.test(s) ? Number(s) : null);
  const form = <T,>(list: T, make: (id: number | null) => T): T => {
    if (seg.length === 1) return list;
    if (seg.length === 2 && seg[1] === 'new') return make(null);
    if (seg.length === 3 && seg[2] === 'edit' && num(seg[1]) != null) return make(num(seg[1]));
    return list;
  };
  switch (seg[0]) {
    case 'users': return form(<UsersPage />, (id) => <UserFormPage id={id} />);
    case 'groups': return form(<GroupsPage />, (id) => <GroupFormPage id={id} />);
    case 'roles': return seg[1] === 'permissions' ? <RolePermissionsPage /> : form(<RolesPage />, (id) => <RoleFormPage id={id} />);
    case 'trackers': return seg[1] === 'fields' ? <TrackerFieldsPage /> : form(<TrackersPage />, (id) => <TrackerFormPage id={id} />);
    case 'issue_statuses': return form(<StatusesPage />, (id) => <StatusFormPage id={id} />);
    case 'workflows': return seg[1] === 'permissions' ? <WorkflowPermissionsPage /> : seg[1] === 'copy' ? <WorkflowCopyPage /> : <WorkflowsPage />;
    case 'custom_fields':
      if (seg.length === 3 && seg[2] === 'enumerations' && num(seg[1]) != null) return <CustomFieldEnumerationsPage id={num(seg[1])!} />;
      return form(<CustomFieldsPage />, (id) => <CustomFieldFormPage id={id} />);
    case 'enumerations': return form(<EnumerationsPage />, (id) => <EnumerationFormPage id={id} />);
    case 'settings': return <SettingsPage />;
    case 'auth_sources': return !boot.ldap ? <AdminIndex /> : form(<AuthSourcesPage />, (id) => <AuthSourceFormPage id={id} />);
    case 'admin':
      return seg[1] === 'projects' ? <AdminProjectsPage /> : seg[1] === 'audit' ? <AuditLogPage /> : seg[1] === 'info' ? <InfoPage /> : <AdminIndex />;
    default: return <AdminIndex />;
  }
}

mount(route(window.location.pathname.substring(boot.contextPath.length)));
