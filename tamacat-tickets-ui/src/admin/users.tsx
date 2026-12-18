import { useEffect, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Autosuggest from '@cloudscape-design/components/autosuggest';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import ColumnLayout from '@cloudscape-design/components/column-layout';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Link from '@cloudscape-design/components/link';
import Multiselect from '@cloudscape-design/components/multiselect';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import StatusIndicator from '@cloudscape-design/components/status-indicator';
import Table from '@cloudscape-design/components/table';

import { api, ApiError, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { formatTime } from '../lib/issues';
import { AdminShell, ErrorSummary, IdChecks, confirmDelete, flag, flashNext, go, label, msg, opt, useAdminFlash, useErrors, useSudo } from './common';

interface User {
  id: number;
  login: string;
  firstname: string;
  lastname: string;
  mail: string | null;
  admin: boolean;
  status: number;
  language: string;
  mailNotification: string;
  mustChangePasswd: boolean;
  createdOn: string | null;
  lastLoginOn: string | null;
  twofaActive: boolean;
  groupIds: number[];
  /** T-404: the LDAP source the user signs in with */
  authSourceId?: number | null;
}

/** A user on the group page; the name follows user_format. */
interface GroupUser {
  id: number;
  login: string;
  name: string;
}

interface Group {
  id: number;
  name: string;
  type: string;
  twofaRequired: boolean;
  userIds: number[];
}

interface Pref {
  hideMail: boolean;
  timeZone: string;
  commentsSorting: string;
  noSelfNotified: boolean;
  autoWatchOn: string[];
}

const usersCrumb = { text: t('admin.users'), href: '/users' };
const groupsCrumb = { text: t('admin.groups'), href: '/groups' };
const STATUS = { 1: 'active', 2: 'registered', 3: 'locked' } as Record<number, string>;

/** Users (Redmine: /users), filtered by status, name and group. */
export function UsersPage() {
  const q = new URLSearchParams(window.location.search);
  const [status, setStatus] = useState(q.get('status') ?? '1');
  const [name, setName] = useState(q.get('name') ?? '');
  const [group, setGroup] = useState(q.get('group_id') ?? '');
  const [d, setD] = useState<{ users: User[]; groups: Group[] } | null>(null);
  const [flash, push] = useAdminFlash();
  const failed = (e: unknown) => push('error', e instanceof ApiError && e.fields.base ? msg(e.fields.base)
    : e instanceof ApiError && e.fields.status ? msg(e.fields.status) : errorText(e));
  const { withSudo, modal } = useSudo(failed);
  const load = (s = status, n = name, g = group) =>
    api.get<NonNullable<typeof d>>(`/api/admin/users?status=${encodeURIComponent(s)}&name=${encodeURIComponent(n)}&group_id=${encodeURIComponent(g)}`)
      .then(setD).catch(failed);
  useEffect(() => { load(); }, []);

  const setUserStatus = (u: User, st: number) =>
    withSudo((pw) => api.put(`/api/admin/users/${u.id}/status`, { password: pw ?? null, status: st }).then(() => {
      push('success', t('common.saved'));
      load();
    })).catch(failed);
  const remove = (u: User) => {
    if (!window.confirm(t('admin.confirmDeleteUser', { login: u.login }))) return;
    withSudo((pw) => api.del(`/api/admin/users/${u.id}`, { password: pw ?? null }).then(() => { push('success', t('admin.deleted')); load(); }))
      .catch(failed);
  };
  const statuses = [opt('', t('admin.all')), opt(1, t('admin.userStatus.active')), opt(2, t('admin.userStatus.registered')), opt(3, t('admin.userStatus.locked'))];
  const groups = [opt('', ''), ...(d?.groups ?? []).map((g) => opt(g.id, g.name))];
  const users = d?.users ?? [];
  return (
    <AdminShell crumbs={[usersCrumb]} flash={flash} contentType="table">
      <Table loading={!d} items={users} variant="full-page"
        header={<Header variant="awsui-h1-sticky" counter={`(${users.length})`}
          actions={<SpaceBetween direction="horizontal" size="xs">
            {!boot.readOnly && <Button iconName="upload" href={url('/users/imports/new')}>{t('import.button')}</Button>}
            <Button variant="primary" href={url('/users/new')} disabled={boot.readOnly}>{t('admin.userNew')}</Button>
          </SpaceBetween>}>
          {t('admin.users')}</Header>}
        filter={
          <SpaceBetween direction="horizontal" size="xs" alignItems="end">
            <FormField label={label('status')}>
              <Select options={statuses} selectedOption={statuses.find((o) => o.value === status) ?? statuses[0]}
                onChange={(e) => { const v = e.detail.selectedOption.value ?? ''; setStatus(v); load(v, name, group); }} />
            </FormField>
            <FormField label={t('admin.group')}>
              <Select options={groups} selectedOption={groups.find((o) => o.value === group) ?? groups[0]}
                onChange={(e) => { const v = e.detail.selectedOption.value ?? ''; setGroup(v); load(status, name, v); }} />
            </FormField>
            <FormField label={t('admin.userSearch')}>
              <Input type="search" value={name} onChange={(e) => setName(e.detail.value)}
                onKeyDown={(e) => { if (e.detail.key === 'Enter') load(); }} />
            </FormField>
            <Button onClick={() => load()}>{t('common.apply')}</Button>
          </SpaceBetween>
        }
        columnDefinitions={[
          { id: 'login', header: label('login'), cell: (u) => <Link href={url(`/users/${u.id}/edit`)}>{u.login}</Link> },
          { id: 'firstname', header: label('firstname'), cell: (u) => u.firstname },
          { id: 'lastname', header: label('lastname'), cell: (u) => u.lastname },
          { id: 'mail', header: label('mail'), cell: (u) => u.mail ?? '' },
          { id: 'admin', header: label('admin'), cell: (u) => (u.admin ? '✓' : '') },
          { id: 'status', header: label('status'), cell: (u) => (
            <StatusIndicator type={u.status === 1 ? 'success' : u.status === 2 ? 'pending' : 'stopped'}>{t(`admin.userStatus.${STATUS[u.status]}`)}</StatusIndicator>
          ) },
          { id: 'created', header: label('created_on'), cell: (u) => formatTime(u.createdOn) },
          { id: 'lastLogin', header: label('last_login_on'), cell: (u) => formatTime(u.lastLoginOn) },
          { id: 'actions', header: '', cell: (u) => (u.id === boot.user?.id ? null : (
            <SpaceBetween direction="horizontal" size="xs">
              {u.status === 1 ? <Button variant="inline-link" disabled={boot.readOnly} onClick={() => setUserStatus(u, 3)}>{t('admin.lock')}</Button>
                : <Button variant="inline-link" disabled={boot.readOnly} onClick={() => setUserStatus(u, 1)}>{t(u.status === 2 ? 'admin.activate' : 'admin.unlock')}</Button>}
              <Button variant="inline-link" disabled={boot.readOnly} onClick={() => remove(u)}>{t('common.delete')}</Button>
            </SpaceBetween>
          )) },
        ]}
      />
      {modal}
    </AdminShell>
  );
}

interface UserForm {
  user?: User;
  pref?: Pref;
  groups: Group[];
  mailNotifications: string[];
  timeZones: string[];
  autoWatchOptions: string[];
  passwordMinLength: number;
  twofaEnabled?: boolean;
  /** T-403: the user's passkeys (0 when passkeys are off) */
  passkeys?: number;
  passkeysEnabled?: boolean;
  /** T-404: the LDAP sources */
  authSources?: { id: number; name: string }[];
  defaults?: { language: string; mailNotification: string };
}

interface LdapUser { login: string; firstname: string; lastname: string; mail: string; authSourceId: number }

/** The login of a new user, with the users of the LDAP sources suggested (Redmine's autocomplete_for_new_user, T-404). */
function LdapLogin({ value, onChange, onFound }: { value: string; onChange: (v: string) => void; onFound: (u: LdapUser) => void }) {
  const [found, setFound] = useState<LdapUser[]>([]);
  const [status, setStatus] = useState<'pending' | 'loading' | 'finished'>('pending');
  const search = (term: string) => {
    if (term.length < 2) { setFound([]); return; }
    setStatus('loading');
    api.get<{ users: LdapUser[] }>(`/api/admin/auth_sources/autocomplete?term=${encodeURIComponent(term)}`)
      .then((r) => setFound(r.users)).catch(() => setFound([])).finally(() => setStatus('finished'));
  };
  return (
    <Autosuggest value={value} statusType={status} enteredTextLabel={(v) => v}
      options={found.map((f, i) => ({ value: `ldap:${i}`, label: f.login, description: `${f.firstname} ${f.lastname} ${f.mail}`.trim() }))}
      onChange={(e) => onChange(e.detail.value)}
      onLoadItems={(e) => search(e.detail.filteringText)}
      onSelect={(e) => {
        const f = e.detail.value.startsWith('ldap:') ? found[Number(e.detail.value.substring(5))] : undefined;
        if (f) onFound(f); else onChange(e.detail.value);
      }} />
  );
}

/** New / edit user. */
export function UserFormPage({ id }: { id: number | null }) {
  const [d, setD] = useState<UserForm | null>(null);
  const [u, setU] = useState<User | null>(null);
  const [pref, setPref] = useState<Pref | null>(null);
  const [password, setPassword] = useState('');
  const [confirmation, setConfirmation] = useState('');
  const [generate, setGenerate] = useState(false);
  const [saving, setSaving] = useState(false);
  const [flash, push] = useAdminFlash();
  const { errors, setErrors, fail, err } = useErrors(push);
  const { withSudo, modal } = useSudo(fail);

  useEffect(() => {
    api.get<UserForm>(`/api/admin/users/${id == null ? 'new' : id}`).then((r) => {
      setD(r);
      setU(r.user ?? { id: 0, login: '', firstname: '', lastname: '', mail: '', admin: false, status: 1, language: r.defaults?.language ?? '',
        mailNotification: r.defaults?.mailNotification ?? 'only_my_events',
        mustChangePasswd: false, createdOn: null, lastLoginOn: null, twofaActive: false, groupIds: [] });
      setPref(r.pref ?? null);
    }).catch((e) => push('error', errorText(e)));
  }, []);

  if (!d || !u) return <AdminShell crumbs={[usersCrumb]} flash={flash}><Spinner /></AdminShell>;
  const set = (patch: Partial<User>) => setU({ ...u, ...patch });
  const save = () => {
    setSaving(true);
    setErrors({});
    const user: Record<string, unknown> = {
      login: u.login, firstname: u.firstname, lastname: u.lastname, mail: u.mail ?? '', language: u.language, admin: flag(u.admin),
      mail_notification: u.mailNotification, must_change_passwd: flag(u.mustChangePasswd), group_ids: ['', ...u.groupIds.map(String)],
    };
    if ((d.authSources ?? []).length > 0) user.auth_source_id = u.authSourceId == null ? '' : String(u.authSourceId);
    if (u.authSourceId != null) { /* LDAP: no password (T-404) */ }
    else if (generate) user.generate_password = '1';
    else if (password !== '' || id == null) { user.password = password; user.password_confirmation = confirmation; }
    const p = pref ? { hide_mail: flag(pref.hideMail), time_zone: pref.timeZone, comments_sorting: pref.commentsSorting,
      no_self_notified: flag(pref.noSelfNotified), auto_watch_on: ['', ...pref.autoWatchOn] } : undefined;
    withSudo((pw) => {
      const body = { password: pw ?? null, user, ...(p ? { pref: p } : {}) };
      return (id == null ? api.post('/api/admin/users', body) : api.put(`/api/admin/users/${id}`, body))
        .then(() => { flashNext(t(id == null ? 'admin.created' : 'common.saved')); go('/users'); });
    }).catch(fail).finally(() => setSaving(false));
  };
  const languages = [opt('', t('account.languageDefault')), opt('en', 'English'), opt('ja', '日本語')];
  const notifications = d.mailNotifications.map((n) => opt(n, t(`account.mail.${n}`)));
  const zones = [opt('', t('account.timeZoneDefault')), ...d.timeZones.map((z) => opt(z, z))];
  const sorting = [opt('asc', t('account.sortAsc')), opt('desc', t('account.sortDesc'))];
  const title = id == null ? t('admin.userNew') : u.login;
  return (
    <AdminShell crumbs={[usersCrumb, { text: title, href: '#' }]} flash={flash} contentType="form">
      <ContentLayout header={<Header variant="h1" description={id != null ? t(`admin.userStatus.${STATUS[u.status]}`) : undefined}>{title}</Header>}>
        <Form actions={
          <SpaceBetween direction="horizontal" size="xs">
            <Button variant="link" href={url('/users')}>{t('common.cancel')}</Button>
            <Button variant="primary" loading={saving} disabled={boot.readOnly} onClick={save}>{t(id == null ? 'admin.create' : 'common.save')}</Button>
          </SpaceBetween>
        }>
          <SpaceBetween size="m">
            <ErrorSummary errors={errors} />
            <ColumnLayout columns={2}>
              <SpaceBetween size="m">
                <Container header={<Header variant="h2">{t('account.information')}</Header>}>
                  <SpaceBetween size="m">
                    <FormField label={label('login')} errorText={err('login')}>
                      {id == null && (d.authSources ?? []).length > 0
                        ? <LdapLogin value={u.login} onChange={(login) => set({ login })}
                            onFound={(f) => set({ login: f.login, firstname: f.firstname, lastname: f.lastname, mail: f.mail, authSourceId: f.authSourceId })} />
                        : <Input value={u.login} onChange={(e) => set({ login: e.detail.value })} />}
                    </FormField>
                    <FormField label={label('firstname')} errorText={err('firstname')}>
                      <Input value={u.firstname} onChange={(e) => set({ firstname: e.detail.value })} />
                    </FormField>
                    <FormField label={label('lastname')} errorText={err('lastname')}>
                      <Input value={u.lastname} onChange={(e) => set({ lastname: e.detail.value })} />
                    </FormField>
                    <FormField label={label('mail')} errorText={err('mail', 'email_address.address')}>
                      <Input type="email" value={u.mail ?? ''} onChange={(e) => set({ mail: e.detail.value })} />
                    </FormField>
                    <FormField label={t('nav.language')}>
                      <Select options={languages} selectedOption={languages.find((o) => o.value === u.language) ?? languages[0]}
                        onChange={(e) => set({ language: e.detail.selectedOption.value ?? '' })} />
                    </FormField>
                    <Checkbox checked={u.admin} disabled={u.id === boot.user?.id} onChange={(e) => set({ admin: e.detail.checked })}>{label('admin')}</Checkbox>
                  </SpaceBetween>
                </Container>
                <Container header={<Header variant="h2">{t('admin.authentication')}</Header>}>
                  <SpaceBetween size="m">
                    {(d.authSources ?? []).length > 0 && (() => {
                      const modes = [opt('', t('admin.authSource.internal')), ...(d.authSources ?? []).map((a) => opt(a.id, a.name))];
                      return (
                        <FormField label={label('auth_source')} errorText={err('auth_source_id')}>
                          <Select options={modes} selectedOption={modes.find((o) => o.value === (u.authSourceId == null ? '' : String(u.authSourceId))) ?? modes[0]}
                            onChange={(e) => set({ authSourceId: e.detail.selectedOption.value ? Number(e.detail.selectedOption.value) : null })} />
                        </FormField>
                      );
                    })()}
                    {u.authSourceId == null && (
                      <>
                        <Checkbox checked={generate} onChange={(e) => setGenerate(e.detail.checked)}>{label('generate_password')}</Checkbox>
                        <FormField label={label('password')} description={t('admin.passwordHint', { count: d.passwordMinLength })} errorText={err('password')}>
                          <Input type="password" disabled={generate} value={password} onChange={(e) => setPassword(e.detail.value)} />
                        </FormField>
                        <FormField label={label('password_confirmation')} errorText={err('password_confirmation')}>
                          <Input type="password" disabled={generate} value={confirmation} onChange={(e) => setConfirmation(e.detail.value)} />
                        </FormField>
                        <Checkbox checked={u.mustChangePasswd} onChange={(e) => set({ mustChangePasswd: e.detail.checked })}>{label('must_change_passwd')}</Checkbox>
                      </>
                    )}
                    {id != null && d.twofaEnabled && (
                      <FormField label={t('admin.setting.twofa')}>
                        <SpaceBetween direction="horizontal" size="xs" alignItems="center">
                          <Box>{u.twofaActive ? t('twofa.active') : t('twofa.notActive')}</Box>
                          {u.twofaActive && (u.id === boot.user?.id
                            ? <Button href={url('/my/twofa')}>{t('twofa.disable')}</Button>
                            : <Button disabled={boot.readOnly} onClick={() => {
                                if (!window.confirm(t('twofa.adminDisableConfirm'))) return;
                                api.post(`/api/admin/users/${id}/twofa/deactivate`).then(() => {
                                  set({ twofaActive: false });
                                  push('success', t('twofa.deactivated'));
                                }).catch(fail);
                              }}>{t('twofa.disable')}</Button>)}
                        </SpaceBetween>
                      </FormField>
                    )}
                    {id != null && d.passkeysEnabled && (
                      <FormField label={t('passkey.title')}>
                        <SpaceBetween direction="horizontal" size="xs" alignItems="center">
                          <Box>{t('passkey.count', { count: d.passkeys ?? 0 })}</Box>
                          {(d.passkeys ?? 0) > 0 && u.id !== boot.user?.id && (
                            <Button disabled={boot.readOnly} onClick={() => {
                              if (!window.confirm(t('passkey.adminDeleteConfirm'))) return;
                              withSudo((pw) => api.post(`/api/admin/users/${id}/passkeys/delete`, { password: pw ?? null }).then(() => {
                                setD({ ...d, passkeys: 0 });
                                push('success', t('passkey.adminDeleted'));
                              }));
                            }}>{t('passkey.adminDelete')}</Button>
                          )}
                        </SpaceBetween>
                      </FormField>
                    )}
                  </SpaceBetween>
                </Container>
              </SpaceBetween>
              <SpaceBetween size="m">
                <Container header={<Header variant="h2">{t('admin.groups')}</Header>}>
                  <IdChecks items={d.groups} value={u.groupIds} onChange={(v) => set({ groupIds: v })} />
                </Container>
                <Container header={<Header variant="h2">{t('account.mailNotification')}</Header>}>
                  <FormField errorText={err('mail_notification')}>
                    <Select options={notifications} selectedOption={notifications.find((o) => o.value === u.mailNotification) ?? null}
                      onChange={(e) => set({ mailNotification: e.detail.selectedOption.value ?? '' })} />
                  </FormField>
                </Container>
                {pref && (
                  <Container header={<Header variant="h2">{t('account.preferences')}</Header>}>
                    <SpaceBetween size="m">
                      <Checkbox checked={pref.hideMail} onChange={(e) => setPref({ ...pref, hideMail: e.detail.checked })}>{t('account.hideMail')}</Checkbox>
                      <FormField label={t('account.timeZone')}>
                        <Select options={zones} filteringType="auto" selectedOption={zones.find((z) => z.value === pref.timeZone) ?? zones[0]}
                          onChange={(e) => setPref({ ...pref, timeZone: e.detail.selectedOption.value ?? '' })} />
                      </FormField>
                      <FormField label={t('account.commentsSorting')}>
                        <Select options={sorting} selectedOption={sorting.find((s) => s.value === pref.commentsSorting) ?? sorting[0]}
                          onChange={(e) => setPref({ ...pref, commentsSorting: e.detail.selectedOption.value ?? 'asc' })} />
                      </FormField>
                      <Checkbox checked={pref.noSelfNotified} onChange={(e) => setPref({ ...pref, noSelfNotified: e.detail.checked })}>
                        {t('account.noSelfNotified')}
                      </Checkbox>
                      <FormField label={t('account.autoWatchOn')}>
                        <SpaceBetween size="xxs">
                          {d.autoWatchOptions.map((o) => (
                            <Checkbox key={o} checked={pref.autoWatchOn.includes(o)}
                              onChange={(e) => setPref({ ...pref, autoWatchOn: e.detail.checked ? [...pref.autoWatchOn, o] : pref.autoWatchOn.filter((x) => x !== o) })}>
                              {t(`account.autoWatch.${o}`)}
                            </Checkbox>
                          ))}
                        </SpaceBetween>
                      </FormField>
                    </SpaceBetween>
                  </Container>
                )}
              </SpaceBetween>
            </ColumnLayout>
          </SpaceBetween>
        </Form>
      </ContentLayout>
      {modal}
    </AdminShell>
  );
}

/** Groups (Redmine: /groups). */
export function GroupsPage() {
  const [groups, setGroups] = useState<Group[] | null>(null);
  const [flash, push] = useAdminFlash();
  const failed = (e: unknown) => push('error', errorText(e));
  const { withSudo, modal } = useSudo(failed);
  const load = () => api.get<{ groups: Group[] }>('/api/admin/groups').then((r) => setGroups(r.groups)).catch(failed);
  useEffect(() => { load(); }, []);
  const remove = (g: Group) => {
    if (!confirmDelete()) return;
    withSudo((pw) => api.del(`/api/admin/groups/${g.id}`, { password: pw ?? null }).then(() => { push('success', t('admin.deleted')); load(); }))
      .catch(failed);
  };
  const builtin = (g: Group) => g.type !== 'Group';
  const groupName = (g: Group) => (g.type === 'GroupAnonymous' ? t('admin.groupAnonymous') : g.type === 'GroupNonMember' ? t('admin.groupNonMember') : g.name);
  return (
    <AdminShell crumbs={[groupsCrumb]} flash={flash} contentType="table">
      <Table loading={!groups} items={groups ?? []} variant="full-page"
        header={<Header variant="awsui-h1-sticky" counter={`(${groups?.length ?? 0})`}
          actions={<Button variant="primary" href={url('/groups/new')} disabled={boot.readOnly}>{t('admin.groupNew')}</Button>}>
          {t('admin.groups')}</Header>}
        columnDefinitions={[
          { id: 'name', header: label('name'), cell: (g) => (builtin(g) ? <i>{groupName(g)}</i> : <Link href={url(`/groups/${g.id}/edit`)}>{g.name}</Link>) },
          { id: 'users', header: t('admin.users'), cell: (g) => (builtin(g) ? '' : String(g.userIds.length)) },
          { id: 'actions', header: '', cell: (g) => (builtin(g) ? null
            : <Button variant="inline-link" disabled={boot.readOnly} onClick={() => remove(g)}>{t('common.delete')}</Button>) },
        ]}
      />
      {modal}
    </AdminShell>
  );
}

/** New / edit group with its users. */
export function GroupFormPage({ id }: { id: number | null }) {
  const [d, setD] = useState<{ group: Group; users: GroupUser[]; available: GroupUser[] } | null>(null);
  const [name, setName] = useState('');
  const [twofa, setTwofa] = useState(false);
  const [adding, setAdding] = useState<string[]>([]);
  const [saving, setSaving] = useState(false);
  const [flash, push] = useAdminFlash();
  const { errors, setErrors, fail, err } = useErrors(push);
  const { withSudo, modal } = useSudo(fail);
  const load = () => {
    if (id == null) return;
    api.get<NonNullable<typeof d>>(`/api/admin/groups/${id}`).then((r) => { setD(r); setName(r.group.name); setTwofa(r.group.twofaRequired); })
      .catch((e) => push('error', errorText(e)));
  };
  useEffect(() => { load(); }, []);

  if (id != null && !d) return <AdminShell crumbs={[groupsCrumb]} flash={flash}><Spinner /></AdminShell>;
  const save = () => {
    setSaving(true);
    setErrors({});
    withSudo((pw) => {
      const body = { password: pw ?? null, group: { name, twofa_required: flag(twofa) } };
      return (id == null ? api.post('/api/admin/groups', body) : api.put(`/api/admin/groups/${id}`, body))
        .then(() => { flashNext(t(id == null ? 'admin.created' : 'common.saved')); go('/groups'); });
    }).catch(fail).finally(() => setSaving(false));
  };
  const addUsers = () =>
    withSudo((pw) => api.post(`/api/admin/groups/${id}/users`, { password: pw ?? null, user_ids: adding }).then(() => { setAdding([]); load(); }))
      .catch(fail);
  const removeUser = (u: GroupUser) =>
    withSudo((pw) => api.del(`/api/admin/groups/${id}/users/${u.id}`, { password: pw ?? null }).then(load)).catch(fail);
  const title = id == null ? t('admin.groupNew') : d?.group.name ?? '';
  const available = (d?.available ?? []).map((u) => opt(u.id, `${u.name} (${u.login})`));
  return (
    <AdminShell crumbs={[groupsCrumb, { text: title, href: '#' }]} flash={flash} contentType="form">
      <ContentLayout header={<Header variant="h1">{title}</Header>}>
        <SpaceBetween size="l">
          <Form actions={
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" href={url('/groups')}>{t('common.cancel')}</Button>
              <Button variant="primary" loading={saving} disabled={boot.readOnly} onClick={save}>{t(id == null ? 'admin.create' : 'common.save')}</Button>
            </SpaceBetween>
          }>
            <SpaceBetween size="m">
              <ErrorSummary errors={errors} />
              <Container>
                <SpaceBetween size="m">
                  <FormField label={label('name')} errorText={err('lastname', 'name')}>
                    <Input value={name} onChange={(e) => setName(e.detail.value)} />
                  </FormField>
                  <Checkbox checked={twofa} onChange={(e) => setTwofa(e.detail.checked)}>{label('twofa_required')}</Checkbox>
                </SpaceBetween>
              </Container>
            </SpaceBetween>
          </Form>
          {d && (
            <Table items={d.users}
              header={<Header variant="h2" counter={`(${d.users.length})`}>{t('admin.users')}</Header>}
              empty={<Box color="text-status-inactive">{t('admin.none')}</Box>}
              columnDefinitions={[
                { id: 'login', header: label('login'), cell: (u) => <Link href={url(`/users/${u.id}/edit`)}>{u.login}</Link> },
                { id: 'name', header: label('name'), cell: (u) => u.name },
                { id: 'actions', header: '', cell: (u) => <Button variant="inline-link" disabled={boot.readOnly} onClick={() => removeUser(u)}>{t('common.delete')}</Button> },
              ]}
              footer={
                <SpaceBetween direction="horizontal" size="xs">
                  <Multiselect options={available} selectedOptions={available.filter((o) => adding.includes(o.value))} filteringType="auto"
                    placeholder={t('admin.addUsers')} onChange={(e) => setAdding(e.detail.selectedOptions.map((o) => o.value ?? ''))} />
                  <Button disabled={boot.readOnly || adding.length === 0} onClick={addUsers}>{t('common.add')}</Button>
                </SpaceBetween>
              }
            />
          )}
        </SpaceBetween>
      </ContentLayout>
      {modal}
    </AdminShell>
  );
}
