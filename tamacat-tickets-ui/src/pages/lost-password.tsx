import { useEffect, useState } from 'react';
import Alert from '@cloudscape-design/components/alert';
import Button from '@cloudscape-design/components/button';
import Container from '@cloudscape-design/components/container';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';

import { api, ApiError, errorText, fieldError } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { mount } from '../lib/mount';
import { PublicPage } from '../shell/PublicPage';

interface RecoveryState {
  state: 'valid' | 'expired' | 'invalid';
  login?: string;
  minLength?: number;
  requiredCharClasses?: string[];
}

/**
 * Lost password (T-304, Redmine's /account/lost_password): without a token, the form asking for
 * the mail; with the token of the mailed link (kept in the session), the new password.
 */
function LostPasswordPage() {
  const [state, setState] = useState<RecoveryState | null>(null);

  useEffect(() => {
    api
      .get<RecoveryState>('/api/account/recovery')
      .then(setState)
      .catch(() => setState({ state: 'invalid' }));
  }, []);

  return (
    <PublicPage>
      {state === null ? <Spinner /> : state.state === 'valid' ? <NewPassword state={state} /> : <AskForMail expired={state.state === 'expired'} />}
    </PublicPage>
  );
}

function AskForMail(props: { expired: boolean }) {
  const [mail, setMail] = useState('');
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  const submit = async () => {
    setBusy(true);
    setError(null);
    try {
      await api.post('/api/account/lost_password', { mail });
      window.location.href = url('/login'); // "the mail was sent" comes there
    } catch (e) {
      setError(e);
      setBusy(false);
    }
  };

  const resendActivation = async () => {
    setBusy(true);
    try {
      await api.post('/api/account/activation_email');
      window.location.href = url('/login');
    } catch (e) {
      setError(e);
      setBusy(false);
    }
  };

  const notActivated = error instanceof ApiError && error.key === 'error.login.notActivated';
  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        void submit();
      }}
    >
      <Form
        actions={
          <Button variant="primary" formAction="submit" loading={busy} disabled={boot.readOnly}>
            {t('account.sendLink')}
          </Button>
        }
      >
        <Container header={<Header variant="h2">{t('account.lostPassword')}</Header>}>
          <SpaceBetween size="l">
            {props.expired && <Alert type="error">{t('account.tokenExpired')}</Alert>}
            {error && !fieldError(error, 'mail') ? (
              <Alert
                type="error"
                action={notActivated ? <Button onClick={() => void resendActivation()}>{t('account.resendActivation')}</Button> : undefined}
              >
                {errorText(error)}
              </Alert>
            ) : null}
            <FormField label={t('account.mail')} description={t('account.lostPasswordHelp')} errorText={fieldError(error, 'mail')}>
              <Input type="email" value={mail} onChange={(e) => setMail(e.detail.value)} autoComplete="email" autoFocus />
            </FormField>
          </SpaceBetween>
        </Container>
      </Form>
    </form>
  );
}

function NewPassword(props: { state: RecoveryState }) {
  const [newPassword, setNewPassword] = useState('');
  const [confirmation, setConfirmation] = useState('');
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  const submit = async () => {
    setBusy(true);
    setError(null);
    try {
      await api.post('/api/account/recovery', { newPassword, newPasswordConfirmation: confirmation });
      window.location.href = url('/login'); // "the password was changed" comes there
    } catch (e) {
      if (e instanceof ApiError && e.status === 404) {
        window.location.reload(); // the token is no longer valid
        return;
      }
      setError(e);
      setNewPassword('');
      setConfirmation('');
      setBusy(false);
    }
  };

  const hint = [
    t('password.minLength', { count: props.state.minLength ?? 0 }),
    ...(props.state.requiredCharClasses ?? []).map((c) => t(`password.class.${c}`)),
  ].join(' / ');
  const generalError = error && !fieldError(error, 'newPassword') && !fieldError(error, 'newPasswordConfirmation');
  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        void submit();
      }}
    >
      <Form
        actions={
          <Button variant="primary" formAction="submit" loading={busy} disabled={boot.readOnly}>
            {t('account.setPassword')}
          </Button>
        }
      >
        <Container header={<Header variant="h2" description={t('account.newPasswordFor', { login: props.state.login ?? '' })}>{t('account.lostPassword')}</Header>}>
          <SpaceBetween size="l">
            {generalError ? <Alert type="error">{errorText(error)}</Alert> : null}
            <FormField label={t('password.new')} constraintText={hint} errorText={fieldError(error, 'newPassword')}>
              <Input type="password" value={newPassword} onChange={(e) => setNewPassword(e.detail.value)} autoComplete="new-password" autoFocus />
            </FormField>
            <FormField label={t('password.confirmation')} errorText={fieldError(error, 'newPasswordConfirmation')}>
              <Input type="password" value={confirmation} onChange={(e) => setConfirmation(e.detail.value)} autoComplete="new-password" />
            </FormField>
          </SpaceBetween>
        </Container>
      </Form>
    </form>
  );
}

mount(<LostPasswordPage />);
