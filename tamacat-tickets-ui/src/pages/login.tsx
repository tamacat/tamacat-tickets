import { useState } from 'react';
import Alert from '@cloudscape-design/components/alert';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Container from '@cloudscape-design/components/container';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Grid from '@cloudscape-design/components/grid';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Link from '@cloudscape-design/components/link';
import SpaceBetween from '@cloudscape-design/components/space-between';

import { api, ApiError, errorText, setCsrfToken } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { mount } from '../lib/mount';
import { FlashAlert } from '../shell/PublicPage';

interface LoginResponse {
  csrfToken?: string;
  mustChangePassword?: boolean;
  /** T-305: two-factor authentication must be set up first */
  mustActivateTwofa?: boolean;
  twofa?: boolean;
}

/**
 * Where to go after signing in: Redmine's back_url, only when it is a path of this application
 * (no other site, no protocol-relative or backslash tricks).
 */
function backUrl(): string {
  const v = new URLSearchParams(window.location.search).get('back_url');
  const base = boot.contextPath + '/';
  if (v && v.startsWith(base) && !v.startsWith('//') && !v.includes('\\') && !/[\u0000-\u001f]/.test(v)) return v;
  return url('/');
}

/** The language of this session; the page is reloaded in it. */
async function changeLocale(locale: 'en' | 'ja') {
  if (locale === boot.locale) return;
  await api.put('/api/session/locale', { locale });
  window.location.reload();
}

/** Sign in with a Redmine user (the API comes with T-009). */
function LoginPage() {
  const [login, setLogin] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  // T-304: a registered user may ask for a new activation mail
  const [notActivated, setNotActivated] = useState(false);
  const [busy, setBusy] = useState(false);
  // the second step (T-112): the code of the authenticator app or a backup code
  const [twofa, setTwofa] = useState(false);
  const [code, setCode] = useState('');

  const submit = async () => {
    setBusy(true);
    setError(null);
    setNotActivated(false);
    try {
      const r = twofa
        ? await api.post<LoginResponse>('/api/login/twofa', { code })
        : await api.post<LoginResponse>('/api/login', { login, password });
      if (r.csrfToken) setCsrfToken(r.csrfToken);
      if (r.twofa) {
        setTwofa(true);
        setCode('');
        setPassword('');
        setBusy(false);
        return;
      }
      window.location.href = r.mustChangePassword ? url('/my/password') : r.mustActivateTwofa ? url('/my/twofa') : backUrl();
    } catch (e) {
      setError(errorText(e));
      setNotActivated(e instanceof ApiError && e.key === 'error.login.notActivated');
      setPassword('');
      setCode('');
      // an expired second step or too many wrong codes: sign in again
      if (twofa && e instanceof ApiError && e.key !== 'error.twofa.invalid') setTwofa(false);
      setBusy(false);
    }
  };

  const resendActivation = async () => {
    setBusy(true);
    try {
      await api.post('/api/account/activation_email');
      window.location.reload(); // the message comes as the page's flash
    } catch (e) {
      setError(errorText(e));
      setNotActivated(false);
      setBusy(false);
    }
  };

  return (
    <Box padding={{ top: 'xxxl', horizontal: 'l' }}>
      <Grid gridDefinition={[{ colspan: { default: 12, s: 6 }, offset: { default: 0, s: 3 } }]}>
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void submit();
          }}
        >
          <Form
            header={<Header variant="h1">{t('app.title')}</Header>}
            actions={
              <Button variant="primary" formAction="submit" loading={busy}>
                {t('login.submit')}
              </Button>
            }
          >
            <Container
              header={<Header variant="h2">{t('login.title')}</Header>}
              footer={
                <SpaceBetween direction="horizontal" size="s">
                  {boot.account?.lostPassword && <Link href={url('/account/lost_password')}>{t('account.lostPasswordLink')}</Link>}
                  {boot.account?.register && <Link href={url('/account/register')}>{t('account.registerLink')}</Link>}
                  <Link onFollow={() => void changeLocale('en')} variant={boot.locale === 'en' ? 'secondary' : 'primary'}>English</Link>
                  <Link onFollow={() => void changeLocale('ja')} variant={boot.locale === 'ja' ? 'secondary' : 'primary'}>日本語</Link>
                </SpaceBetween>
              }
            >
              <SpaceBetween size="l">
                {!error && <FlashAlert />}
                {error && (
                  <Alert
                    type="error"
                    action={notActivated ? <Button onClick={() => void resendActivation()}>{t('account.resendActivation')}</Button> : undefined}
                  >
                    {error}
                  </Alert>
                )}
                {twofa ? (
                  <FormField label={t('twofa.code')} description={t('twofa.description')}>
                    <Input value={code} onChange={(e) => setCode(e.detail.value)} autoComplete="one-time-code" inputMode="numeric" autoFocus />
                  </FormField>
                ) : (
                  <>
                    <FormField label={t('field.login')}>
                      <Input value={login} onChange={(e) => setLogin(e.detail.value)} autoComplete="username" autoFocus />
                    </FormField>
                    <FormField label={t('field.password')}>
                      <Input type="password" value={password} onChange={(e) => setPassword(e.detail.value)} autoComplete="current-password" />
                    </FormField>
                  </>
                )}
              </SpaceBetween>
            </Container>
          </Form>
        </form>
      </Grid>
    </Box>
  );
}

mount(<LoginPage />);
