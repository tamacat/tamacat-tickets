<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import SimpleTable from '@tamacat/svelte-ui/SimpleTable.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { dateText } from '../lib/dates';
  import { issuePath } from '../lib/issues';
  import { projectPath } from '../lib/projects';
  import FileInput from '../app/FileInput.svelte';
  import { base64, runAll, type Kind, type Progress } from '../app/import-data.ts';
  import ImportProgress from '../app/ImportProgress.svelte';

  /** {@code imports#show}: the saved objects and the rows that failed; an unfinished import runs on with its file. */
  let { id, onkind }: { id: string; onkind: (kind: Kind) => void } = $props();

  interface SavedIssue {
    id: number;
    tracker: string;
    status: string;
    subject: string;
  }

  interface SavedEntry {
    id: number;
    project: string;
    projectIdentifier: string;
    user: string;
    activity: string;
    issueId: number | null;
    issue?: string;
    spentOn: string;
    hours: number;
    comments: string;
  }

  interface SavedUser {
    id: number;
    login: string;
    firstname: string;
    lastname: string;
    mail: string;
    admin: boolean;
    status: number;
  }

  type Failed = { position: number; message: string };
  type Result = { id: string; total: number; finished: boolean; failed: Failed[] } & (
    { type: 'issues'; saved: SavedIssue[] } | { type: 'time_entries'; saved: SavedEntry[] } | { type: 'users'; saved: SavedUser[] });

  let result = $state.raw<Result | null>(null);
  let error = $state('');
  let files = $state.raw<File[]>([]);
  let progress = $state.raw<Progress | null>(null);
  let running = $state(false);

  async function load() {
    try {
      result = await api.get<Result>(`/api/imports/${id}`);
      onkind(result.type);
    } catch (e) {
      error = errorText(e);
    }
  }
  void load();

  async function resume() {
    if (running || !files[0]) return;
    running = true;
    error = '';
    try {
      const file = await base64(files[0]);
      await runAll(api.post<Progress>(`/api/imports/${id}/run`, { file }), file, (p) => (progress = p));
      await load();
    } catch (e) {
      error = errorText(e);
    }
    running = false;
  }

  const label = (k: string) => t(`admin.field.${k}`);
</script>

{#snippet empty()}-{/snippet}
{#snippet message(f: Failed)}<span class="ttkt-pre">{f.message}</span>{/snippet}
{#snippet issueId(s: SavedIssue)}<a href={url(issuePath(s.id))}>{s.id}</a>{/snippet}
{#snippet entryProject(e: SavedEntry)}<a href={url(`${projectPath(e.projectIdentifier)}/time_entries`)}>{e.project}</a>{/snippet}
{#snippet entryIssue(e: SavedEntry)}{#if e.issueId}<a href={url(issuePath(e.issueId))}>{e.issue}</a>{/if}{/snippet}
{#snippet login(u: SavedUser)}<a href={url(`/users/${u.id}/edit`)}>{u.login}</a>{/snippet}

{#if error}<Alert tone="bad">{error}</Alert>{/if}
{#if !result}
  {#if !error}<Spinner />{/if}
{:else}
  {#if !result.finished}
    <Alert>{t('import.unfinished')}</Alert>
    <Section title={t('import.file')}>
      <FileInput {files} multiple={false} label={t('import.file')} accept=".csv,text/csv,text/plain" onchange={(f) => (files = f)} />
      {#if progress && running}<ImportProgress {progress} />{/if}
      <div><button type="button" class="primary" disabled={files.length === 0 || running} onclick={resume}>{t('import.resume')}</button></div>
    </Section>
  {:else if result.failed.length === 0}
    <Alert tone="ok">{t('import.finished', { count: result.saved.length })}</Alert>
  {:else}
    <Alert tone="warn">{t('import.failed', { count: result.failed.length, total: result.total })}</Alert>
  {/if}
  {#if result.failed.length > 0}
    <Section title={t('import.failedRows')} count={result.failed.length}>
      <SimpleTable rows={result.failed} {empty} columns={[
        { id: 'position', header: t('import.position'), text: (f) => String(f.position) },
        { id: 'message', header: t('import.message'), text: (f) => f.message, cell: message, width: 300 },
      ]} />
    </Section>
  {/if}
  {#if result.saved.length > 0}
    {#if result.type === 'issues'}
      <Section title={t('import.saved')} count={result.saved.length}>
        <SimpleTable rows={result.saved} {empty} columns={[
          { id: 'id', header: '#', text: (s) => String(s.id), cell: issueId },
          { id: 'tracker', header: t('field.tracker'), text: (s) => s.tracker },
          { id: 'status', header: t('field.status'), text: (s) => s.status },
          { id: 'subject', header: t('field.subject'), text: (s) => s.subject, width: 300 },
        ]} />
      </Section>
    {:else if result.type === 'time_entries'}
      <Section title={t('import.savedTimeEntries')} count={result.saved.length}>
        <SimpleTable rows={result.saved} {empty} columns={[
          { id: 'project', header: t('field.project'), text: (e) => e.project, cell: entryProject },
          { id: 'user', header: t('field.user'), text: (e) => e.user },
          { id: 'activity', header: t('timelog.activity'), text: (e) => e.activity },
          { id: 'issue', header: t('timelog.issue'), text: (e) => e.issue ?? '', cell: entryIssue },
          { id: 'spentOn', header: t('timelog.date'), text: (e) => dateText(e.spentOn) },
          { id: 'hours', header: t('timelog.hours'), text: (e) => e.hours.toFixed(2) },
          { id: 'comments', header: t('timelog.comments'), text: (e) => e.comments },
        ]} />
      </Section>
    {:else}
      <Section title={t('import.savedUsers')} count={result.saved.length}>
        <SimpleTable rows={result.saved} {empty} columns={[
          { id: 'login', header: label('login'), text: (u) => u.login, cell: login },
          { id: 'firstname', header: label('firstname'), text: (u) => u.firstname },
          { id: 'lastname', header: label('lastname'), text: (u) => u.lastname },
          { id: 'mail', header: label('mail'), text: (u) => u.mail },
          { id: 'admin', header: label('admin'), text: (u) => (u.admin ? '✓' : '') },
          { id: 'status', header: label('status'), text: (u) => t(`admin.userStatus.${['anon', 'active', 'registered', 'locked'][u.status] ?? 'active'}`) },
        ]} />
      </Section>
    {/if}
  {/if}
{/if}
