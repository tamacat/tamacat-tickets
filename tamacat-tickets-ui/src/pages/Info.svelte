<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';
  import Status from '@tamacat/svelte-ui/Status.svelte';

  import { api } from '../lib/api';
  import { t } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { act, writable } from '../app/admin.ts';
  import AdminShell from '../app/AdminShell.svelte';
  import { ask } from '../app/ask.svelte.ts';
  import { flash } from '../app/flash.svelte.ts';
  import ServerTable from '../app/ServerTable.svelte';
  import { humanSize } from '../app/values.ts';

  /** The status page (T-307; Redmine: /admin/info): versions, schema, checks, storage, mail queue, audit log. */
  interface Mail {
    id: number;
    event: string;
    subject: string;
    recipients: number;
    attempts: number;
    createdAt: string;
    nextAttemptAt: string | null;
    lastError: string | null;
  }

  interface Data {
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
    mail: { delivery: string; persistent: boolean; queued: number; sent: number; failed: number; maxAttempts: number; queuedMails: Mail[]; failedMails: Mail[] };
    audit: { persistent: boolean; retentionDays: number };
  }

  let info = $state.raw<Data>();
  const load = () => act(async () => {
    info = await api.get('/api/admin/info');
  });
  void load();

  const retry = (m: Mail) => act(async () => {
    await api.post(`/api/admin/mail_queue/${m.id}/retry`, {});
    flash('ok', t('admin.info.retried'));
    await load();
  });

  const remove = (m: Mail) => ask({ title: `${t('common.delete')}: ${m.subject}`, text: t('admin.info.deleteMailConfirm'), run: () => act(async () => {
    await api.del(`/api/admin/mail_queue/${m.id}`);
    flash('ok', t('admin.info.deleted'));
    await load();
  }) });
</script>

{#snippet ok(good: boolean, text?: string)}<Status tone={good ? 'ok' : 'bad'}>{text ?? t(good ? 'common.yes' : 'common.no')}</Status>{/snippet}
{#snippet fact(name: string, value: string)}<div><dt>{name}</dt><dd>{value}</dd></div>{/snippet}
{#snippet check(name: string, good: boolean, text?: string)}<div><dt>{name}</dt><dd>{@render ok(good, text)}</dd></div>{/snippet}
{#snippet deleteMail(m: Mail)}<button type="button" class="ghost" disabled={!writable} onclick={() => remove(m)}>{t('common.delete')}</button>{/snippet}
{#snippet failedMail(m: Mail)}<button type="button" class="ghost" disabled={!writable} onclick={() => retry(m)}>{t('admin.info.retry')}</button>{@render deleteMail(m)}{/snippet}
{#snippet mails(title: string, rows: Mail[], failed: boolean)}
  <h3>{title} <span class="muted">{rows.length}</span></h3>
  <ServerTable {rows} empty={t('admin.info.noMails')} columns={[
    { id: 'created', header: t('admin.info.mailCreated'), text: (m) => formatTime(m.createdAt), nowrap: true },
    { id: 'event', header: t('admin.info.mailEvent'), text: (m) => m.event },
    { id: 'subject', header: t('admin.info.mailSubject'), text: (m) => m.subject },
    { id: 'recipients', header: t('admin.info.mailRecipients'), text: (m) => String(m.recipients), end: true },
    { id: 'attempts', header: t('admin.info.mailAttempts'), text: (m) => String(m.attempts), end: true },
    failed
      ? { id: 'error', header: t('admin.info.mailError'), text: (m) => m.lastError ?? '' }
      : { id: 'next', header: t('admin.info.mailNext'), text: (m) => `${formatTime(m.nextAttemptAt)}${m.lastError ? ` (${m.lastError})` : ''}` },
    { id: 'actions', header: '', cell: failed ? failedMail : deleteMail, nowrap: true, end: true },
  ]} />
{/snippet}

<AdminShell title={t('admin.info.title')} path={[{ text: t('admin.info.title'), href: '/admin/info' }]}>
  {#snippet actions()}<button type="button" onclick={load}><Icon name="refresh" />{t('admin.info.refresh')}</button>{/snippet}
  {#if !info}
    <Spinner />
  {:else}
    {@const { schema, storage, mail, audit } = info}
    <Section title={t('admin.info.versions')}>
      <dl class="facts">
        {@render fact('tamacat-tickets', info.version)}
        {@render fact(t('admin.info.redmine'), info.redmineVersion)}
        {@render fact('Java', info.java)}
        {@render fact(t('admin.info.database'), [info.database.product, info.database.version].filter(Boolean).join(' '))}
        {@render fact(t('admin.info.startedAt'), formatTime(info.startedAt))}
      </dl>
    </Section>
    <Section title={t('admin.info.checks')}><div class="grid-2">{#each info.checks as c (c.name)}{@render ok(c.ok, t(`admin.info.check.${c.name}`))}{/each}</div></Section>
    <Section title={t('admin.info.schema')}>
      <dl class="facts">
        {@render check(t('admin.info.schemaMode'), schema.mode === 'NORMAL', t(`admin.info.mode.${schema.mode}`))}
        {@render check(t('admin.info.writable'), schema.writable)}
        {@render check(t('admin.info.extensions'), schema.extensions === 'READY', t(`admin.info.extensions.${schema.extensions}`))}
      </dl>
      {#if schema.missing.length > 0}<Alert tone="bad"><strong>{t('admin.info.missing')}</strong> {schema.missing.join(', ')}</Alert>{/if}
      {#if schema.extra.length > 0}<Alert tone="warn"><strong>{t('admin.info.extra')}</strong> {schema.extra.join(', ')}</Alert>{/if}
      {#if schema.ignored.length > 0}<div class="muted">{t('admin.info.ignored')}: {schema.ignored.join(', ')}</div>{/if}
      {#if schema.extensionVersions.length > 0}
        <h3>{t('admin.info.extensionVersions')}</h3>
        <ServerTable rows={schema.extensionVersions} empty="" columns={[
          { id: 'version', header: t('admin.info.extensionVersion'), text: (v) => `V${String(v.version).padStart(3, '0')}` },
          { id: 'description', header: t('admin.info.extensionDescription'), text: (v) => v.description },
          { id: 'installed', header: t('admin.info.extensionInstalled'), text: (v) => formatTime(v.installedAt) },
        ]} />
      {/if}
    </Section>
    <Section title={t('admin.info.storage')}>
      <dl class="facts">
        {@render fact(t('admin.info.provider'), storage.provider)}
        {@render fact(t('admin.info.location'), storage.location)}
        {@render check(t('admin.info.writable'), storage.writable)}
        {@render fact(t('admin.info.attachments'), String(storage.attachments))}
        {@render fact(t('admin.info.attachmentsSize'), humanSize(storage.bytes))}
      </dl>
      {#if storage.error}<Alert tone="bad">{storage.error}</Alert>{/if}
    </Section>
    <Section title={t('admin.info.mail')}>
      <dl class="facts">
        {@render fact(t('admin.info.delivery'), mail.delivery)}
        {@render check(t('admin.info.queuePersistent'), mail.persistent)}
        {@render fact(t('admin.info.counts'), t('admin.info.countsValue', { queued: mail.queued, sent: mail.sent, failed: mail.failed }))}
      </dl>
      {#if !mail.persistent}<Alert>{t('admin.info.queueMemory')}</Alert>{/if}
      {@render mails(t('admin.info.queuedMails'), mail.queuedMails, false)}
      {@render mails(t('admin.info.failedMails', { max: mail.maxAttempts }), mail.failedMails, true)}
    </Section>
    <Section title={t('admin.audit.title')}>
      <dl class="facts">
        {@render check(t('admin.info.auditPersistent'), audit.persistent)}
        {@render fact(t('admin.info.auditRetention'), t('admin.info.days', { n: audit.retentionDays }))}
      </dl>
    </Section>
  {/if}
</AdminShell>
