// Passkeys of the own account (T-403): list, add, rename, delete. Shown on the account page.

import { useEffect, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import FormField from '@cloudscape-design/components/form-field';
import Header from '@cloudscape-design/components/header';
import Input from '@cloudscape-design/components/input';
import Modal from '@cloudscape-design/components/modal';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Table from '@cloudscape-design/components/table';

import { api, errorText } from './api';
import { boot, t } from './boot';
import { formatTime } from './issues';
import { createPasskey, passkeysSupported } from './webauthn';

interface Passkey {
  id: number;
  name: string;
  synced: boolean;
  createdAt: string;
  lastUsedAt?: string;
}

interface Status {
  enabled: boolean;
  passkeys: Passkey[];
}

/** A request that may need the password again (Redmine's sudo mode); the page asks for it. */
type WithSudo = (run: (password?: string) => Promise<unknown>) => Promise<unknown>;

/** A default name: the browser and the platform the passkey was made on. */
function defaultName(): string {
  const ua = navigator.userAgent;
  const browser = /Edg\//.test(ua) ? 'Edge' : /Firefox\//.test(ua) ? 'Firefox' : /Chrome\//.test(ua) ? 'Chrome' : /Safari\//.test(ua) ? 'Safari' : '';
  const os = /Windows/.test(ua) ? 'Windows' : /iPhone|iPad/.test(ua) ? 'iOS' : /Mac OS/.test(ua) ? 'macOS' : /Android/.test(ua) ? 'Android' : /Linux/.test(ua) ? 'Linux' : '';
  return [browser, os].filter(Boolean).join(' / ') || 'Passkey';
}

export function PasskeysSection({ withSudo, push }: { withSudo: WithSudo; push: (type: 'success' | 'error', text: string) => void }) {
  const [status, setStatus] = useState<Status | null>(null);
  const [naming, setNaming] = useState<{ id?: number; name: string } | null>(null);
  const [deleting, setDeleting] = useState<Passkey | null>(null);
  const [busy, setBusy] = useState(false);

  const load = () => api.get<Status>('/api/my/passkeys').then(setStatus).catch(() => setStatus(null));
  useEffect(() => {
    load();
  }, []);

  if (!status?.enabled) return null;

  const add = (name: string) => {
    setBusy(true);
    withSudo((pw) =>
      api.post<unknown>('/api/my/passkeys/options', { password: pw ?? null }).then(async (options) => {
        const credential = await createPasskey(options);
        await api.post('/api/my/passkeys', { name, credential });
        push('success', t('passkey.added'));
        load();
      }),
    )
      .catch((e) => push('error', errorText(e)))
      .finally(() => {
        setBusy(false);
        setNaming(null);
      });
  };

  const rename = (id: number, name: string) => {
    setBusy(true);
    api
      .put(`/api/my/passkeys/${id}`, { name })
      .then(() => load())
      .catch((e) => push('error', errorText(e)))
      .finally(() => {
        setBusy(false);
        setNaming(null);
      });
  };

  const remove = (p: Passkey) => {
    setDeleting(null);
    withSudo((pw) =>
      api.del(`/api/my/passkeys/${p.id}`, { password: pw ?? null }).then(() => {
        push('success', t('passkey.deleted'));
        load();
      }),
    ).catch((e) => push('error', errorText(e)));
  };

  return (
    <>
      <Table
        variant="embedded"
        header={
          <Header
            variant="h3"
            description={t('passkey.description')}
            actions={
              <Button
                disabled={boot.readOnly || !passkeysSupported()}
                loading={busy && naming?.id === undefined}
                onClick={() => setNaming({ name: defaultName() })}
              >
                {t('passkey.add')}
              </Button>
            }
          >
            {t('passkey.title')}
          </Header>
        }
        items={status.passkeys}
        empty={<Box color="text-body-secondary">{t('passkey.none')}</Box>}
        columnDefinitions={[
          { id: 'name', header: t('passkey.name'), cell: (p) => p.name },
          { id: 'synced', header: t('passkey.synced'), cell: (p) => (p.synced ? t('common.yes') : t('common.no')) },
          { id: 'created', header: t('passkey.createdAt'), cell: (p) => formatTime(p.createdAt) },
          { id: 'used', header: t('passkey.lastUsedAt'), cell: (p) => (p.lastUsedAt ? formatTime(p.lastUsedAt) : '-') },
          {
            id: 'actions',
            header: '',
            cell: (p) => (
              <SpaceBetween direction="horizontal" size="xs">
                <Button variant="inline-link" onClick={() => setNaming({ id: p.id, name: p.name })}>
                  {t('passkey.rename')}
                </Button>
                <Button variant="inline-link" onClick={() => setDeleting(p)}>
                  {t('common.delete')}
                </Button>
              </SpaceBetween>
            ),
          },
        ]}
      />

      <Modal
        visible={naming !== null}
        header={naming?.id === undefined ? t('passkey.add') : t('passkey.rename')}
        onDismiss={() => setNaming(null)}
        footer={
          <Box float="right">
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" onClick={() => setNaming(null)}>
                {t('common.cancel')}
              </Button>
              <Button
                variant="primary"
                loading={busy}
                disabled={!naming?.name.trim()}
                onClick={() => naming && (naming.id === undefined ? add(naming.name) : rename(naming.id, naming.name))}
              >
                {naming?.id === undefined ? t('passkey.create') : t('common.save')}
              </Button>
            </SpaceBetween>
          </Box>
        }
      >
        <FormField label={t('passkey.name')} description={naming?.id === undefined ? t('passkey.addHelp') : undefined}>
          <Input value={naming?.name ?? ''} onChange={(e) => naming && setNaming({ ...naming, name: e.detail.value })} />
        </FormField>
      </Modal>

      <Modal
        visible={deleting !== null}
        header={t('passkey.deleteTitle')}
        onDismiss={() => setDeleting(null)}
        footer={
          <Box float="right">
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" onClick={() => setDeleting(null)}>
                {t('common.cancel')}
              </Button>
              <Button variant="primary" onClick={() => deleting && remove(deleting)}>
                {t('common.delete')}
              </Button>
            </SpaceBetween>
          </Box>
        }
      >
        {t('passkey.deleteConfirm', { name: deleting?.name ?? '' })}
      </Modal>
    </>
  );
}
