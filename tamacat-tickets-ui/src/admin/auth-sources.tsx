import { useEffect, useState } from 'react';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Link from '@cloudscape-design/components/link';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';
import Table from '@cloudscape-design/components/table';

import { api, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { AdminShell, ErrorSummary, confirmDelete, flag, flashNext, go, label, msg, opt, useAdminFlash, useErrors, useSudo } from './common';

interface AuthSourceRow {
  id: number;
  name: string;
  host: string;
  port: number;
  ldapMode: string;
  ontheflyRegister: boolean;
  users: number;
}

interface AuthSource {
  name: string;
  host: string;
  port: string;
  ldapMode: string;
  account: string;
  hasAccountPassword?: boolean;
  baseDn: string;
  attrLogin: string;
  attrFirstname: string;
  attrLastname: string;
  attrMail: string;
  ontheflyRegister: boolean;
  filter: string;
  timeout: string;
  users?: number;
}

const crumb = { text: t('admin.authSources'), href: '/auth_sources' };
const MODES = ['ldap', 'ldaps_verify_none', 'ldaps_verify_peer'];

/** LDAP authentication (Redmine: /auth_sources, T-404). */
export function AuthSourcesPage() {
  const [items, setItems] = useState<AuthSourceRow[] | null>(null);
  const [flash, push] = useAdminFlash();
  const failed = (e: unknown) => push('error', errorText(e));
  const { withSudo, modal } = useSudo(failed);
  const load = () => api.get<{ authSources: AuthSourceRow[] }>('/api/admin/auth_sources').then((r) => setItems(r.authSources)).catch(failed);
  useEffect(() => { load(); }, []);
  const test = (a: AuthSourceRow) =>
    api.post<{ ok: boolean; error?: string }>(`/api/admin/auth_sources/${a.id}/test_connection`)
      .then((r) => push(r.ok ? 'success' : 'error', r.ok ? t('admin.authSource.connectionOk')
        : `${t('admin.authSource.connectionFailed')}: ${r.error?.startsWith('error.') ? msg(r.error) : r.error ?? ''}`))
      .catch(failed);
  const remove = (a: AuthSourceRow) => {
    if (!confirmDelete()) return;
    withSudo((pw) => api.del(`/api/admin/auth_sources/${a.id}`, { password: pw ?? null }).then(() => { push('success', t('admin.deleted')); load(); }))
      .catch(failed);
  };
  return (
    <AdminShell crumbs={[crumb]} flash={flash} contentType="table">
      <Table loading={!items} items={items ?? []} variant="full-page"
        header={<Header variant="awsui-h1-sticky" counter={`(${items?.length ?? 0})`}
          actions={<Button variant="primary" href={url('/auth_sources/new')} disabled={boot.readOnly}>{t('admin.authSource.new')}</Button>}>
          {t('admin.authSources')}</Header>}
        columnDefinitions={[
          { id: 'name', header: label('name'), cell: (a) => <Link href={url(`/auth_sources/${a.id}/edit`)}>{a.name}</Link> },
          { id: 'type', header: t('admin.authSource.type'), cell: () => 'LDAP' },
          { id: 'host', header: label('host'), cell: (a) => `${a.host}:${a.port}` },
          { id: 'mode', header: label('ldap_mode'), cell: (a) => t(`admin.authSource.mode.${a.ldapMode}`) },
          { id: 'onthefly', header: label('onthefly_register'), cell: (a) => (a.ontheflyRegister ? '✓' : '') },
          { id: 'users', header: t('admin.users'), cell: (a) => String(a.users) },
          { id: 'actions', header: '', cell: (a) => (
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="inline-link" onClick={() => test(a)}>{t('admin.authSource.test')}</Button>
              <Button variant="inline-link" disabled={boot.readOnly || a.users > 0} onClick={() => remove(a)}>{t('common.delete')}</Button>
            </SpaceBetween>
          ) },
        ]}
      />
      {modal}
    </AdminShell>
  );
}

/** New / edit LDAP source. */
export function AuthSourceFormPage({ id }: { id: number | null }) {
  const [a, setA] = useState<AuthSource | null>(null);
  const [password, setPassword] = useState('');
  const [changePassword, setChangePassword] = useState(id == null);
  const [saving, setSaving] = useState(false);
  const [flash, push] = useAdminFlash();
  const { errors, setErrors, fail, err } = useErrors(push);
  const { withSudo, modal } = useSudo(fail);

  useEffect(() => {
    if (id == null) {
      setA({ name: '', host: '', port: '389', ldapMode: 'ldap', account: '', baseDn: '', attrLogin: '', attrFirstname: '', attrLastname: '',
        attrMail: '', ontheflyRegister: false, filter: '', timeout: '' });
    } else {
      api.get<{ authSource: AuthSource & { port: number } }>(`/api/admin/auth_sources/${id}`)
        .then((r) => setA({ ...r.authSource, port: String(r.authSource.port) })).catch((e) => push('error', errorText(e)));
    }
  }, []);

  if (!a) return <AdminShell crumbs={[crumb]} flash={flash}><Spinner /></AdminShell>;
  const set = (patch: Partial<AuthSource>) => setA({ ...a, ...patch });
  const save = () => {
    setSaving(true);
    setErrors({});
    const source: Record<string, unknown> = {
      name: a.name, host: a.host, port: a.port, ldap_mode: a.ldapMode, account: a.account, base_dn: a.baseDn,
      attr_login: a.attrLogin, attr_firstname: a.attrFirstname, attr_lastname: a.attrLastname, attr_mail: a.attrMail,
      onthefly_register: flag(a.ontheflyRegister), filter: a.filter, timeout: a.timeout,
    };
    // the password only when changed (Redmine's form sends it only then)
    if (changePassword) source.account_password = password;
    const run = id == null
      ? Promise.resolve(api.post('/api/admin/auth_sources', { auth_source: source }))
      : withSudo((pw) => api.put(`/api/admin/auth_sources/${id}`, { password: pw ?? null, auth_source: source })
        .then(() => { flashNext(t('common.saved')); go('/auth_sources'); }));
    run.then(() => { if (id == null) { flashNext(t('admin.created')); go('/auth_sources'); } }).catch(fail).finally(() => setSaving(false));
  };
  const modes = MODES.map((m) => opt(m, t(`admin.authSource.mode.${m}`)));
  const title = id == null ? t('admin.authSource.new') : a.name;
  const text = (field: keyof AuthSource, name: string, description?: string) => (
    <FormField label={label(name)} description={description} errorText={err(name)}>
      <Input value={String(a[field] ?? '')} onChange={(e) => set({ [field]: e.detail.value } as Partial<AuthSource>)} />
    </FormField>
  );
  return (
    <AdminShell crumbs={[crumb, { text: title, href: '#' }]} flash={flash} contentType="form">
      <ContentLayout header={<Header variant="h1">{title}</Header>}>
        <Form actions={
          <SpaceBetween direction="horizontal" size="xs">
            <Button variant="link" href={url('/auth_sources')}>{t('common.cancel')}</Button>
            <Button variant="primary" loading={saving} disabled={boot.readOnly} onClick={save}>{t(id == null ? 'admin.create' : 'common.save')}</Button>
          </SpaceBetween>
        }>
          <SpaceBetween size="m">
            <ErrorSummary errors={errors} />
            <Container>
              <SpaceBetween size="m">
                {text('name', 'name')}
                {text('host', 'host')}
                {text('port', 'port')}
                <FormField label={label('ldap_mode')} description={t('admin.authSource.modeHint')}>
                  <Select options={modes} selectedOption={modes.find((o) => o.value === a.ldapMode) ?? modes[0]}
                    onChange={(e) => set({ ldapMode: e.detail.selectedOption.value ?? 'ldap' })} />
                </FormField>
                {text('account', 'account', t('admin.authSource.accountHint'))}
                <FormField label={label('account_password')} errorText={err('account_password')}>
                  <SpaceBetween size="xs">
                    {id != null && (
                      <Checkbox checked={changePassword} onChange={(e) => setChangePassword(e.detail.checked)}>{t('admin.authSource.changePassword')}</Checkbox>
                    )}
                    <Input type="password" disabled={!changePassword} value={password} onChange={(e) => setPassword(e.detail.value)} />
                  </SpaceBetween>
                </FormField>
                {text('baseDn', 'base_dn')}
                {text('filter', 'filter', t('admin.authSource.filterHint'))}
                {text('timeout', 'timeout', t('admin.authSource.timeoutHint'))}
                <Checkbox checked={a.ontheflyRegister} onChange={(e) => set({ ontheflyRegister: e.detail.checked })}>{label('onthefly_register')}</Checkbox>
              </SpaceBetween>
            </Container>
            <Container header={<Header variant="h2">{t('admin.authSource.attributes')}</Header>}>
              <SpaceBetween size="m">
                {text('attrLogin', 'attr_login')}
                {text('attrFirstname', 'attr_firstname')}
                {text('attrLastname', 'attr_lastname')}
                {text('attrMail', 'attr_mail')}
              </SpaceBetween>
            </Container>
          </SpaceBetween>
        </Form>
      </ContentLayout>
      {modal}
    </AdminShell>
  );
}
