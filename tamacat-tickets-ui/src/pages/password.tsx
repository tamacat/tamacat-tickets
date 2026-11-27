import { useEffect, useState } from 'react';
import Alert from '@cloudscape-design/components/alert';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import SpaceBetween from '@cloudscape-design/components/space-between';

import { api, errorText, fieldError, setCsrfToken } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { mount } from '../lib/mount';
import { Shell, useFlash } from '../shell/Shell';

interface Rules {
  minLength: number;
  requiredCharClasses: string[];
  mustChange: boolean;
  allowed: boolean;
}

/** Change the own password (Redmine: /my/password). A user who must change it sees only this page. */
function PasswordPage() {
  const [rules, setRules] = useState<Rules | null>(null);
  const [password, setPassword] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [confirmation, setConfirmation] = useState('');
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const [done, setDone] = useState(false);
  const [flash, push] = useFlash();
  const mustChange = boot.user?.mustChangePassword ?? false;

  useEffect(() => {
    api
      .get<Rules>('/api/my/password')
      .then(setRules)
      .catch((e) => push('error', errorText(e)));
  }, []);

  const submit = async () => {
    setBusy(true);
    setError(null);
    try {
      const r = await api.post<{ csrfToken: string }>('/api/my/password', {
        password,
        newPassword,
        newPasswordConfirmation: confirmation,
      });
      setCsrfToken(r.csrfToken);
      setPassword('');
      setNewPassword('');
      setConfirmation('');
      setDone(true);
      if (mustChange) {
        window.location.href = url('/');
      }
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  };

  const hint = rules
    ? [t('password.minLength', { count: rules.minLength }), ...rules.requiredCharClasses.map((c) => t(`password.class.${c}`))].join(' / ')
    : undefined;
  const generalError = error && !fieldError(error, 'password') && !fieldError(error, 'newPassword') && !fieldError(error, 'newPasswordConfirmation');

  return (
    <Shell active="/my/password" flash={flash} navigationHide={mustChange}>
      <ContentLayout header={<Header variant="h1">{t('password.title')}</Header>}>
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void submit();
          }}
        >
          <Form
            actions={
              <Button variant="primary" formAction="submit" loading={busy} disabled={boot.readOnly || rules?.allowed === false}>
                {t('action.save')}
              </Button>
            }
          >
            <Container>
              <SpaceBetween size="l">
                {mustChange && !done && <Alert type="warning">{t('password.mustChange')}</Alert>}
                {rules?.allowed === false && <Alert type="info">{t('password.notAllowed')}</Alert>}
                {done && <Alert type="success">{t('password.changed')}</Alert>}
                {generalError ? <Alert type="error">{errorText(error)}</Alert> : null}
                <FormField label={t('password.current')} errorText={fieldError(error, 'password')}>
                  <Input type="password" value={password} onChange={(e) => setPassword(e.detail.value)} autoComplete="current-password" />
                </FormField>
                <FormField label={t('password.new')} constraintText={hint} errorText={fieldError(error, 'newPassword')}>
                  <Input type="password" value={newPassword} onChange={(e) => setNewPassword(e.detail.value)} autoComplete="new-password" />
                </FormField>
                <FormField label={t('password.confirmation')} errorText={fieldError(error, 'newPasswordConfirmation')}>
                  <Input type="password" value={confirmation} onChange={(e) => setConfirmation(e.detail.value)} autoComplete="new-password" />
                </FormField>
                <Box variant="small" color="text-body-secondary">{t('password.sessionsNote')}</Box>
              </SpaceBetween>
            </Container>
          </Form>
        </form>
      </ContentLayout>
    </Shell>
  );
}

mount(<PasswordPage />);
