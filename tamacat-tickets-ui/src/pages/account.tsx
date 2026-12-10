import { useEffect, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import ColumnLayout from '@cloudscape-design/components/column-layout';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import KeyValuePairs from '@cloudscape-design/components/key-value-pairs';
import Modal from '@cloudscape-design/components/modal';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';

import { api, ApiError, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { formatTime } from '../lib/issues';
import { mount } from '../lib/mount';
import { PasskeysSection } from '../lib/passkeys';
import { Shell, useFlash } from '../shell/Shell';

interface Account {
  login: string;
  firstname: string;
  lastname: string;
  mail: string;
  language: string;
  mailNotification: string;
  hideMail: boolean;
  timeZone: string;
  commentsSorting: string;
  noSelfNotified: boolean;
  autoWatchOn: string[];
  hasApiKey: boolean;
  timeZones: string[];
  mailNotifications: string[];
  autoWatchOptions: string[];
  createdOn: string | null;
  lastLoginOn: string | null;
}

/** A request that may need the password again (Redmine's sudo mode). */
type Pending = (password?: string) => Promise<unknown>;

/** My account (Redmine: /my/account): names, mail, language, preferences and the API key. */
function AccountPage() {
  const [a, setA] = useState<Account | null>(null);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [saving, setSaving] = useState(false);
  const [apiKey, setApiKey] = useState<string | null>(null);
  const [pending, setPending] = useState<Pending | null>(null);
  const [password, setPassword] = useState('');
  const [passwordError, setPasswordError] = useState<string | null>(null);
  const [flash, push] = useFlash();

  const [twofa, setTwofa] = useState<{ enabled: boolean; active: boolean } | null>(null);
  const load = () => api.get<Account>('/api/my/account').then(setA).catch((e) => push('error', errorText(e)));
  useEffect(() => {
    load();
    api.get<{ enabled: boolean; active: boolean }>('/api/my/twofa').then(setTwofa).catch(() => setTwofa(null));
  }, []);

  /** Runs a change; asks for the password when the server wants it, then runs it again. */
  const withSudo = (run: Pending) =>
    run().catch((e) => {
      if (e instanceof ApiError && e.key === 'error.sudoRequired') {
        setPassword('');
        setPasswordError(null);
        setPending(() => run);
        return;
      }
      throw e;
    });

  if (!a) {
    return (
      <Shell active="/" flash={flash}>
        <Spinner />
      </Shell>
    );
  }
  const set = (k: keyof Account, v: unknown) => setA({ ...a, [k]: v });
  const opt = (value: string, label: string) => ({ value, label });

  const save = () => {
    setSaving(true);
    setErrors({});
    withSudo((pw) =>
      api
        .put('/api/my/account', {
          password: pw ?? null,
          user: { firstname: a.firstname, lastname: a.lastname, mail: a.mail, language: a.language, mail_notification: a.mailNotification },
          pref: {
            hide_mail: a.hideMail ? '1' : '0',
            time_zone: a.timeZone,
            comments_sorting: a.commentsSorting,
            no_self_notified: a.noSelfNotified ? '1' : '0',
            auto_watch_on: a.autoWatchOn,
          },
        })
        .then(() => {
          if (a.language && a.language !== boot.locale && (a.language === 'en' || a.language === 'ja')) {
            window.location.reload();
            return;
          }
          push('success', t('account.saved'));
          load();
        }),
    )
      .catch((e) => {
        if (e instanceof ApiError && Object.keys(e.fields).length > 0) setErrors(e.fields);
        else push('error', errorText(e));
      })
      .finally(() => setSaving(false));
  };

  const key = (reset: boolean) =>
    withSudo((pw) =>
      api.post<{ apiKey: string }>(reset ? '/api/my/api_key/reset' : '/api/my/api_key', { password: pw ?? null }).then((r) => {
        setApiKey(r.apiKey);
        if (reset) push('success', t('account.apiKeyReset'));
        load();
      }),
    ).catch((e) => push('error', errorText(e)));

  const err = (f: string) => (errors[f] ? t(errors[f]) : undefined);
  const languages = [opt('', t('account.languageDefault')), opt('en', 'English'), opt('ja', '日本語')];
  const zones = [opt('', t('account.timeZoneDefault')), ...a.timeZones.map((z) => opt(z, z))];
  const sorting = [opt('asc', t('account.sortAsc')), opt('desc', t('account.sortDesc'))];
  const notifications = a.mailNotifications.map((n) => opt(n, t(`account.mail.${n}`)));

  return (
    <Shell active="/" flash={flash} breadcrumbs={[{ text: t('account.title'), href: '/my/account' }]} contentType="form">
      <ContentLayout header={<Header variant="h1" description={a.login}>{t('account.title')}</Header>}>
        <SpaceBetween size="l">
          <Form
            actions={
              <Button variant="primary" loading={saving} disabled={boot.readOnly} onClick={save}>
                {t('common.save')}
              </Button>
            }
          >
            <SpaceBetween size="l">
              <Container header={<Header variant="h2">{t('account.information')}</Header>}>
                <ColumnLayout columns={2}>
                  <FormField label={t('account.firstname')} errorText={err('firstname')}>
                    <Input value={a.firstname} onChange={(e) => set('firstname', e.detail.value)} />
                  </FormField>
                  <FormField label={t('account.lastname')} errorText={err('lastname')}>
                    <Input value={a.lastname} onChange={(e) => set('lastname', e.detail.value)} />
                  </FormField>
                  <FormField label={t('account.mail')} errorText={err('mail')}>
                    <Input type="email" value={a.mail} onChange={(e) => set('mail', e.detail.value)} />
                  </FormField>
                  <FormField label={t('nav.language')}>
                    <Select selectedOption={languages.find((l) => l.value === a.language) ?? languages[0]} options={languages}
                      onChange={(e) => set('language', e.detail.selectedOption.value ?? '')} />
                  </FormField>
                  <FormField label={t('account.mailNotification')} errorText={err('mail_notification')}>
                    <Select selectedOption={notifications.find((n) => n.value === a.mailNotification) ?? null} options={notifications}
                      onChange={(e) => set('mailNotification', e.detail.selectedOption.value ?? '')} />
                  </FormField>
                  <KeyValuePairs columns={1} items={[
                    { label: t('account.createdOn'), value: formatTime(a.createdOn) || '-' },
                    { label: t('account.lastLoginOn'), value: formatTime(a.lastLoginOn) || '-' },
                  ]} />
                </ColumnLayout>
              </Container>
              <Container header={<Header variant="h2">{t('account.preferences')}</Header>}>
                <ColumnLayout columns={2}>
                  <FormField label={t('account.timeZone')}>
                    <Select selectedOption={zones.find((z) => z.value === a.timeZone) ?? zones[0]} options={zones} filteringType="auto"
                      onChange={(e) => set('timeZone', e.detail.selectedOption.value ?? '')} />
                  </FormField>
                  <FormField label={t('account.commentsSorting')}>
                    <Select selectedOption={sorting.find((s) => s.value === a.commentsSorting) ?? sorting[0]} options={sorting}
                      onChange={(e) => set('commentsSorting', e.detail.selectedOption.value ?? 'asc')} />
                  </FormField>
                  <SpaceBetween size="xs">
                    <Checkbox checked={a.hideMail} onChange={(e) => set('hideMail', e.detail.checked)}>
                      {t('account.hideMail')}
                    </Checkbox>
                    <Checkbox checked={a.noSelfNotified} onChange={(e) => set('noSelfNotified', e.detail.checked)}>
                      {t('account.noSelfNotified')}
                    </Checkbox>
                  </SpaceBetween>
                  <FormField label={t('account.autoWatchOn')}>
                    <SpaceBetween size="xxs">
                      {a.autoWatchOptions.map((o) => (
                        <Checkbox key={o} checked={a.autoWatchOn.includes(o)}
                          onChange={(e) => set('autoWatchOn', e.detail.checked ? [...a.autoWatchOn, o] : a.autoWatchOn.filter((x) => x !== o))}>
                          {t(`account.autoWatch.${o}`)}
                        </Checkbox>
                      ))}
                    </SpaceBetween>
                  </FormField>
                </ColumnLayout>
              </Container>
            </SpaceBetween>
          </Form>

          <Container header={<Header variant="h2">{t('account.security')}</Header>}>
            <SpaceBetween size="m">
              <SpaceBetween direction="horizontal" size="xs">
                <Button href={url('/my/password')}>{t('password.title')}</Button>
                {twofa?.enabled && (
                  <Button href={url('/my/twofa')}>
                    {t('twofa.title')}: {twofa.active ? t('twofa.active') : t('twofa.notActive')}
                  </Button>
                )}
              </SpaceBetween>
              <SpaceBetween size="xs">
                <Box variant="awsui-key-label">{t('account.apiKey')}</Box>
                {apiKey ? <Box variant="code">{apiKey}</Box> : null}
                <SpaceBetween direction="horizontal" size="xs">
                  <Button disabled={boot.readOnly && !a.hasApiKey} onClick={() => key(false)}>
                    {t('account.apiKeyShow')}
                  </Button>
                  <Button disabled={boot.readOnly} onClick={() => key(true)}>
                    {t('account.apiKeyReset')}
                  </Button>
                </SpaceBetween>
              </SpaceBetween>
              <PasskeysSection withSudo={withSudo} push={(type, text) => push(type, text)} />
            </SpaceBetween>
          </Container>
        </SpaceBetween>
      </ContentLayout>

      <Modal
        visible={pending !== null}
        header={t('account.sudoTitle')}
        onDismiss={() => setPending(null)}
        footer={
          <Box float="right">
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" onClick={() => setPending(null)}>
                {t('common.cancel')}
              </Button>
              <Button variant="primary" onClick={() => {
                const run = pending;
                if (!run) return;
                run(password)
                  .then(() => setPending(null))
                  .catch((e) => setPasswordError(e instanceof ApiError && e.fields.password ? t(e.fields.password) : errorText(e)));
              }}>
                {t('account.sudoConfirm')}
              </Button>
            </SpaceBetween>
          </Box>
        }
      >
        <FormField label={t('field.password')} description={t('account.sudoText')} errorText={passwordError ?? undefined}>
          <Input type="password" value={password} onChange={(e) => setPassword(e.detail.value)} />
        </FormField>
      </Modal>
    </Shell>
  );
}

mount(<AccountPage />);
