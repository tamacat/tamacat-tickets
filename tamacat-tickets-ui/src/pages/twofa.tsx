import { useEffect, useState } from 'react';
import qrcode from 'qrcode-generator';
import Alert from '@cloudscape-design/components/alert';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Form from '@cloudscape-design/components/form';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Modal from '@cloudscape-design/components/modal';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Spinner from '@cloudscape-design/components/spinner';

import { api, ApiError, errorText, fieldError, setCsrfToken } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { mount } from '../lib/mount';
import { Shell, useFlash } from '../shell/Shell';

interface Status {
  enabled: boolean;
  active: boolean;
  scheme?: string;
  hasBackupCodes: boolean;
  mustActivate: boolean;
}

interface Pairing {
  key: string;
  uri: string;
}

/** A request that may need the password again (Redmine's sudo mode). */
type Pending = (password?: string) => Promise<unknown>;

/** The otpauth URI as a QR code (an SVG data URL: the CSP allows img-src data:). */
function qrDataUrl(text: string): string {
  const qr = qrcode(0, 'M');
  qr.addData(text);
  qr.make();
  return qr.createDataURL(4, 8);
}

/** The key in groups of four, as it is typed into an app. */
function grouped(key: string): string {
  return key.replace(/(.{4})(?=.)/g, '$1 ');
}

/**
 * Two-factor authentication of the own account (T-305, Redmine's /my/twofa/...): set up with an
 * authenticator app (QR code or the key), turn it off, new backup codes. A user the
 * administrator requires to use it sees only this page until it is set up.
 */
function TwofaPage() {
  const [status, setStatus] = useState<Status | null>(null);
  const [pairing, setPairing] = useState<Pairing | null>(null);
  const [codes, setCodes] = useState<{ codes: string[]; previous?: string } | null>(null);
  const [code, setCode] = useState('');
  const [mode, setMode] = useState<'deactivate' | 'backup' | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const [pending, setPending] = useState<Pending | null>(null);
  const [password, setPassword] = useState('');
  const [passwordError, setPasswordError] = useState<string | null>(null);
  const [flash, push] = useFlash();

  const load = () =>
    api
      .get<Status>('/api/my/twofa')
      .then(setStatus)
      .catch((e) => push('error', errorText(e)));
  useEffect(() => {
    void load();
  }, []);

  // Redmine's check_twofa_activation: a user who must set it up starts with a new key at once
  useEffect(() => {
    if (status?.mustActivate && status.enabled && !status.active && !pairing) start();
  }, [status?.mustActivate]);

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

  const reset = () => {
    setCode('');
    setError(null);
  };

  const start = () => {
    reset();
    setCodes(null);
    void withSudo((pw) => api.post<Pairing>('/api/my/twofa/activate/init', { password: pw ?? null }).then(setPairing)).catch((e) =>
      push('error', errorText(e)),
    );
  };

  const activate = async () => {
    setBusy(true);
    setError(null);
    try {
      const r = await api.post<{ csrfToken: string }>('/api/my/twofa/activate', { code });
      setCsrfToken(r.csrfToken);
      setPairing(null);
      reset();
      push('success', t('twofa.activated'));
      await load();
    } catch (e) {
      setError(e);
      setCode('');
    } finally {
      setBusy(false);
    }
  };

  const submitCode = () => {
    if (mode === 'backup' && status?.hasBackupCodes && !window.confirm(t('twofa.backupCodesConfirm'))) return;
    setBusy(true);
    setError(null);
    const run: Pending = (pw) =>
      mode === 'deactivate'
        ? api.post('/api/my/twofa/deactivate', { code, password: pw ?? null }).then(() => {
            push('success', t('twofa.deactivated'));
            setMode(null);
            reset();
            return load();
          })
        : api.post<{ codes: string[]; previous?: string }>('/api/my/twofa/backup_codes', { code, password: pw ?? null }).then((r) => {
            setCodes(r);
            setMode(null);
            reset();
            return load();
          });
    withSudo(run)
      .catch((e) => {
        setError(e);
        setCode('');
      })
      .finally(() => setBusy(false));
  };

  const mustActivate = status?.mustActivate ?? false;
  return (
    <Shell active="/" flash={flash} navigationHide={mustActivate} breadcrumbs={mustActivate ? undefined : [
      { text: t('account.title'), href: '/my/account' },
      { text: t('twofa.title'), href: '/my/twofa' },
    ]}>
      <ContentLayout header={<Header variant="h1">{t('twofa.title')}</Header>}>
        {!status ? (
          <Spinner />
        ) : (
          <SpaceBetween size="l">
            {mustActivate && <Alert type="warning">{t('twofa.required')}</Alert>}
            {!status.enabled && <Alert type="info">{t('twofa.disabledBySetting')}</Alert>}

            {status.enabled && !status.active && !pairing && (
              <Container>
                <SpaceBetween size="m">
                  <Box>{t('twofa.notActive')}</Box>
                  <Box>
                    <Button variant="primary" disabled={boot.readOnly} onClick={start}>
                      {t('twofa.setUp')}
                    </Button>
                  </Box>
                </SpaceBetween>
              </Container>
            )}

            {status.enabled && !status.active && pairing && (
              <form
                onSubmit={(e) => {
                  e.preventDefault();
                  void activate();
                }}
              >
                <Form
                  actions={
                    <SpaceBetween direction="horizontal" size="xs">
                      {!mustActivate && (
                        <Button variant="link" formAction="none" onClick={() => setPairing(null)}>
                          {t('common.cancel')}
                        </Button>
                      )}
                      <Button variant="primary" formAction="submit" loading={busy}>
                        {t('twofa.activate')}
                      </Button>
                    </SpaceBetween>
                  }
                >
                  <Container header={<Header variant="h2" description={t('twofa.pairingHelp')}>{t('twofa.app')}</Header>}>
                    <SpaceBetween size="l">
                      <img src={qrDataUrl(pairing.uri)} alt={t('twofa.qr')} width={200} height={200} />
                      <FormField label={t('twofa.key')}>
                        <Box variant="code">{grouped(pairing.key)}</Box>
                      </FormField>
                      <FormField label={t('twofa.code')} errorText={fieldError(error, 'code')}>
                        <Input value={code} onChange={(e) => setCode(e.detail.value)} inputMode="numeric" autoComplete="one-time-code" autoFocus />
                      </FormField>
                      {error && !fieldError(error, 'code') ? <Alert type="error">{errorText(error)}</Alert> : null}
                    </SpaceBetween>
                  </Container>
                </Form>
              </form>
            )}

            {status.enabled && status.active && (
              <Container header={<Header variant="h2">{t('twofa.app')}</Header>}>
                <SpaceBetween size="m">
                  <Box>{t('twofa.active')}</Box>
                  {mode === null ? (
                    <SpaceBetween direction="horizontal" size="xs">
                      <Button disabled={boot.readOnly} onClick={() => { reset(); setCodes(null); setMode('backup'); }}>
                        {t('twofa.generateBackupCodes')}
                      </Button>
                      <Button disabled={boot.readOnly} onClick={() => { reset(); setCodes(null); setMode('deactivate'); }}>
                        {t('twofa.disable')}
                      </Button>
                    </SpaceBetween>
                  ) : (
                    <form
                      onSubmit={(e) => {
                        e.preventDefault();
                        submitCode();
                      }}
                    >
                      <Form
                        header={<Header variant="h3">{t(mode === 'deactivate' ? 'twofa.disable' : 'twofa.generateBackupCodes')}</Header>}
                        actions={
                          <SpaceBetween direction="horizontal" size="xs">
                            <Button variant="link" formAction="none" onClick={() => { setMode(null); reset(); }}>
                              {t('common.cancel')}
                            </Button>
                            <Button variant="primary" formAction="submit" loading={busy}>
                              {t(mode === 'deactivate' ? 'twofa.disable' : 'twofa.generateBackupCodes')}
                            </Button>
                          </SpaceBetween>
                        }
                      >
                        <SpaceBetween size="m">
                          <FormField label={t('twofa.code')} description={t('twofa.description')} errorText={fieldError(error, 'code')}>
                            <Input value={code} onChange={(e) => setCode(e.detail.value)} autoComplete="one-time-code" autoFocus />
                          </FormField>
                          {error && !fieldError(error, 'code') ? <Alert type="error">{errorText(error)}</Alert> : null}
                        </SpaceBetween>
                      </Form>
                    </form>
                  )}
                </SpaceBetween>
              </Container>
            )}

            {codes && (
              <Container header={<Header variant="h2" description={t('twofa.backupCodesHint')}>{t('twofa.backupCodes')}</Header>}>
                <SpaceBetween size="m">
                  {codes.previous ? (
                    <Alert type="warning">{t('twofa.backupCodesReplaced', { time: new Date(codes.previous).toLocaleString(boot.locale) })}</Alert>
                  ) : null}
                  <Box variant="code">
                    {codes.codes.map((c) => (
                      <div key={c}>{c.replace(/(.{4})(?=.)/g, '$1 ')}</div>
                    ))}
                  </Box>
                </SpaceBetween>
              </Container>
            )}

            {!mustActivate && (
              <Box>
                <Button variant="link" href={url('/my/account')}>
                  {t('account.title')}
                </Button>
              </Box>
            )}
          </SpaceBetween>
        )}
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
              <Button
                variant="primary"
                onClick={() => {
                  const run = pending;
                  if (!run) return;
                  run(password)
                    .then(() => setPending(null))
                    .catch((e) => setPasswordError(e instanceof ApiError && e.fields.password ? t(e.fields.password) : errorText(e)));
                }}
              >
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

mount(<TwofaPage />);
