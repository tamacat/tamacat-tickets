import { useEffect, useState } from 'react';
import Alert from '@cloudscape-design/components/alert';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import ColumnLayout from '@cloudscape-design/components/column-layout';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Header from '@cloudscape-design/components/header';
import KeyValuePairs from '@cloudscape-design/components/key-value-pairs';
import SpaceBetween from '@cloudscape-design/components/space-between';
import StatusIndicator from '@cloudscape-design/components/status-indicator';
import Table from '@cloudscape-design/components/table';

import { api, errorText } from '../lib/api';
import { boot, t } from '../lib/boot';
import { formatTime } from '../lib/issues';
import { AdminShell, useAdminFlash } from './common';

interface Mail {
  id: number;
  event: string;
  subject: string;
  recipients: number;
  status: string;
  attempts: number;
  createdAt: string;
  nextAttemptAt: string | null;
  sentAt: string | null;
  lastError: string | null;
}

interface Info {
  version: string;
  redmineVersion: string;
  java: string;
  startedAt: string;
  database: { product?: string; version?: string };
  schema: {
    mode: string;
    writable: boolean;
    missing: string[];
    extra: string[];
    ignored: string[];
    extensions: string;
    extensionVersions: { version: number; description: string; installedAt: string }[];
  };
  checks: { name: string; ok: boolean }[];
  storage: { provider: string; location: string; writable: boolean; error: string | null; attachments: number; bytes: number };
  mail: {
    delivery: string;
    persistent: boolean;
    queued: number;
    sent: number;
    failed: number;
    maxAttempts: number;
    queuedMails: Mail[];
    failedMails: Mail[];
  };
  audit: { persistent: boolean; retentionDays: number };
}

function size(n: number): string {
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let v = n;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024;
    i++;
  }
  return i === 0 ? `${v} B` : `${v.toFixed(1)} ${units[i]}`;
}

function Ok({ ok, text }: { ok: boolean; text?: string }) {
  return <StatusIndicator type={ok ? 'success' : 'error'}>{text ?? (ok ? t('common.yes') : t('common.no'))}</StatusIndicator>;
}

/** The mails of the queue with the given status; failed ones can be queued again, both can be removed. */
function MailTable({ title, items, failed, onRetry, onDelete }: {
  title: string;
  items: Mail[];
  failed: boolean;
  onRetry: (m: Mail) => void;
  onDelete: (m: Mail) => void;
}) {
  return (
    <Table
      variant="embedded"
      items={items}
      trackBy="id"
      wrapLines
      header={<Header variant="h3" counter={`(${items.length})`}>{title}</Header>}
      empty={<Box textAlign="center" color="text-body-secondary">{t('admin.info.noMails')}</Box>}
      columnDefinitions={[
        { id: 'created', header: t('admin.info.mailCreated'), cell: (m) => formatTime(m.createdAt) },
        { id: 'event', header: t('admin.info.mailEvent'), cell: (m) => <code>{m.event}</code> },
        { id: 'subject', header: t('admin.info.mailSubject'), cell: (m) => m.subject },
        { id: 'recipients', header: t('admin.info.mailRecipients'), cell: (m) => m.recipients },
        { id: 'attempts', header: t('admin.info.mailAttempts'), cell: (m) => m.attempts },
        failed
          ? { id: 'error', header: t('admin.info.mailError'), cell: (m) => m.lastError ?? '' }
          : { id: 'next', header: t('admin.info.mailNext'), cell: (m) => (m.lastError ? `${formatTime(m.nextAttemptAt)} (${m.lastError})` : formatTime(m.nextAttemptAt)) },
        {
          id: 'actions',
          header: '',
          cell: (m) => (
            <SpaceBetween direction="horizontal" size="xs">
              {failed && <Button variant="inline-link" disabled={boot.readOnly} onClick={() => onRetry(m)}>{t('admin.info.retry')}</Button>}
              <Button variant="inline-link" disabled={boot.readOnly} onClick={() => onDelete(m)}>{t('common.delete')}</Button>
            </SpaceBetween>
          ),
        },
      ]}
    />
  );
}

/** The status page (T-307; Redmine: /admin/info): versions, schema, checks, storage, mail queue, audit log. */
export function InfoPage() {
  const [flash, push] = useAdminFlash();
  const [info, setInfo] = useState<Info | null>(null);

  const load = () =>
    api
      .get<Info>('/api/admin/info')
      .then(setInfo)
      .catch((e) => push('error', errorText(e)));

  useEffect(() => {
    load();
  }, []);

  const retry = (m: Mail) =>
    api
      .post(`/api/admin/mail_queue/${m.id}/retry`, {})
      .then(() => {
        push('success', t('admin.info.retried'));
        load();
      })
      .catch((e) => push('error', errorText(e)));

  const remove = (m: Mail) => {
    if (!window.confirm(t('admin.info.deleteMailConfirm'))) return;
    api
      .del(`/api/admin/mail_queue/${m.id}`)
      .then(() => {
        push('success', t('admin.info.deleted'));
        load();
      })
      .catch((e) => push('error', errorText(e)));
  };

  return (
    <AdminShell crumbs={[{ text: t('admin.info.title'), href: '/admin/info' }]} flash={flash}>
      <ContentLayout header={<Header variant="h1" actions={<Button iconName="refresh" onClick={load}>{t('admin.info.refresh')}</Button>}>
        {t('admin.info.title')}</Header>}>
        {info && (
          <SpaceBetween size="l">
            <Container header={<Header variant="h2">{t('admin.info.versions')}</Header>}>
              <KeyValuePairs columns={3} items={[
                { label: 'tamacat-tickets', value: info.version },
                { label: t('admin.info.redmine'), value: info.redmineVersion },
                { label: 'Java', value: info.java },
                { label: t('admin.info.database'), value: [info.database.product, info.database.version].filter((x) => x).join(' ') },
                { label: t('admin.info.startedAt'), value: formatTime(info.startedAt) },
              ]} />
            </Container>

            <Container header={<Header variant="h2">{t('admin.info.checks')}</Header>}>
              <ColumnLayout columns={2} variant="text-grid">
                {info.checks.map((c) => (
                  <SpaceBetween key={c.name} direction="horizontal" size="xs">
                    <Ok ok={c.ok} text={t(`admin.info.check.${c.name}`)} />
                  </SpaceBetween>
                ))}
              </ColumnLayout>
            </Container>

            <Container header={<Header variant="h2">{t('admin.info.schema')}</Header>}>
              <SpaceBetween size="m">
                <KeyValuePairs columns={3} items={[
                  { label: t('admin.info.schemaMode'), value: <Ok ok={info.schema.mode === 'NORMAL'} text={t(`admin.info.mode.${info.schema.mode}`)} /> },
                  { label: t('admin.info.writable'), value: <Ok ok={info.schema.writable} /> },
                  { label: t('admin.info.extensions'), value: <Ok ok={info.schema.extensions === 'READY'} text={t(`admin.info.extensions.${info.schema.extensions}`)} /> },
                ]} />
                {info.schema.missing.length > 0 && (
                  <Alert type="error" header={t('admin.info.missing')}>{info.schema.missing.join(', ')}</Alert>
                )}
                {info.schema.extra.length > 0 && (
                  <Alert type="warning" header={t('admin.info.extra')}>{info.schema.extra.join(', ')}</Alert>
                )}
                {info.schema.ignored.length > 0 && (
                  <Box color="text-body-secondary">{t('admin.info.ignored')}: {info.schema.ignored.join(', ')}</Box>
                )}
                {info.schema.extensionVersions.length > 0 && (
                  <Table
                    variant="embedded"
                    items={info.schema.extensionVersions}
                    trackBy="version"
                    header={<Header variant="h3">{t('admin.info.extensionVersions')}</Header>}
                    columnDefinitions={[
                      { id: 'version', header: t('admin.info.extensionVersion'), cell: (v) => `V${String(v.version).padStart(3, '0')}` },
                      { id: 'description', header: t('admin.info.extensionDescription'), cell: (v) => v.description },
                      { id: 'installed', header: t('admin.info.extensionInstalled'), cell: (v) => formatTime(v.installedAt) },
                    ]}
                  />
                )}
              </SpaceBetween>
            </Container>

            <Container header={<Header variant="h2">{t('admin.info.storage')}</Header>}>
              <SpaceBetween size="m">
                <KeyValuePairs columns={3} items={[
                  { label: t('admin.info.provider'), value: info.storage.provider },
                  { label: t('admin.info.location'), value: info.storage.location },
                  { label: t('admin.info.writable'), value: <Ok ok={info.storage.writable} /> },
                  { label: t('admin.info.attachments'), value: String(info.storage.attachments) },
                  { label: t('admin.info.attachmentsSize'), value: size(info.storage.bytes) },
                ]} />
                {info.storage.error && <Alert type="error">{info.storage.error}</Alert>}
              </SpaceBetween>
            </Container>

            <Container header={<Header variant="h2">{t('admin.info.mail')}</Header>}>
              <SpaceBetween size="m">
                <KeyValuePairs columns={3} items={[
                  { label: t('admin.info.delivery'), value: info.mail.delivery },
                  { label: t('admin.info.queuePersistent'), value: <Ok ok={info.mail.persistent} /> },
                  { label: t('admin.info.counts'), value: t('admin.info.countsValue', { queued: info.mail.queued, sent: info.mail.sent, failed: info.mail.failed }) },
                ]} />
                {!info.mail.persistent && <Alert type="info">{t('admin.info.queueMemory')}</Alert>}
                <MailTable title={t('admin.info.queuedMails')} items={info.mail.queuedMails} failed={false} onRetry={retry} onDelete={remove} />
                <MailTable title={t('admin.info.failedMails', { max: info.mail.maxAttempts })} items={info.mail.failedMails} failed
                  onRetry={retry} onDelete={remove} />
              </SpaceBetween>
            </Container>

            <Container header={<Header variant="h2">{t('admin.audit.title')}</Header>}>
              <KeyValuePairs columns={2} items={[
                { label: t('admin.info.auditPersistent'), value: <Ok ok={info.audit.persistent} /> },
                { label: t('admin.info.auditRetention'), value: t('admin.info.days', { n: info.audit.retentionDays }) },
              ]} />
            </Container>
          </SpaceBetween>
        )}
      </ContentLayout>
    </AdminShell>
  );
}
