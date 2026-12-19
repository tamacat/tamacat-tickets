<script lang="ts">
  import { tick } from 'svelte';
  import Badge from '@tamacat/svelte-ui/Badge.svelte';
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import Modal from '@tamacat/svelte-ui/Modal.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { dateText } from '../lib/dates';
  import { formatTime, hoursText, issuePath, type IssueRow } from '../lib/issues';
  import { projectPath } from '../lib/projects';
  import { revisionPath } from '../lib/repository';
  import { attachmentPath, downloadPath } from '../app/attachments.ts';
  import { loadMenu, type ContextMenuData } from '../app/bulk.ts';
  import DeleteIssues from '../app/DeleteIssues.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import IssueForm from '../app/IssueForm.svelte';
  import Reaction from '../app/Reaction.svelte';
  import Shell from '../app/Shell.svelte';
  import Thumbnails from '../app/Thumbnails.svelte';
  import { fileSize } from '../app/values.ts';
  import Watchers from '../app/Watchers.svelte';
  import WikiText from '../app/WikiText.svelte';
  import { issueLabel, type IssueData, type Value } from '../app/issue-data.ts';
  import IssueJournal from './IssueJournal.svelte';
  import IssueRelationForm from './IssueRelationForm.svelte';
  import IssueValue from './IssueValue.svelte';

  /** An issue (Redmine: /issues/{id}). */
  const id = Number(window.location.pathname.substring(boot.contextPath.length).split('/')[2]);
  const writable = !boot.readOnly;

  let data = $state.raw<IssueData | null>(null);
  // deleting and copying (T-206): the context menu's permissions
  let menu = $state.raw<ContextMenuData | null>(null);
  let editing = $state(false);
  let deleting = $state(false);
  let deletingFile = $state.raw<IssueData['attachments'][number] | null>(null);
  let editor = $state<HTMLElement>();

  async function load() {
    try {
      data = await api.get<IssueData>(`/api/issues/${id}`);
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  // the notes are there only now: go to the one of the URL (#note-3, #change-12)
  void load().then(tick).then(() => {
    if (window.location.hash) document.getElementById(decodeURIComponent(window.location.hash.substring(1)))?.scrollIntoView();
  });
  loadMenu([id]).then((m) => (menu = m), () => {});

  /** A change, then the issue again. */
  async function change(what: Promise<unknown>) {
    try {
      await what;
      await load();
    } catch (e) {
      flash('bad', errorText(e));
    }
  }

  async function edit() {
    editing = !editing;
    await tick();
    editor?.scrollIntoView({ block: 'start' });
  }

  const i = $derived(data?.issue);
  const enabled = (f: string) => !data?.disabledCoreFields.includes(f);
  const journals = $derived(data ? (data.commentsInReverseOrder ? [...data.journals].reverse() : data.journals) : []);
  const estimated = $derived.by(() => {
    if (!data) return '';
    const own = hoursText(data.estimatedHoursText);
    if (data.totalEstimatedHoursText == null) return own || '-';
    if (data.totalEstimatedHoursText === data.estimatedHoursText) return own;
    return `${own} (${t('issue.total')}: ${hoursText(data.totalEstimatedHoursText)})`.trim();
  });
</script>

{#snippet values(list: Value[])}
  {#each list as v, k (k)}{k > 0 ? ', ' : ''}<IssueValue value={v} />{:else}-{/each}
{/snippet}

{#snippet issueTable(rows: { key: number; issue: IssueRow; level?: number; prefix?: string; relation?: number }[], removable: boolean)}
  <div class="scroll">
    <table>
      <thead><tr><th scope="col">{t('field.subject')}</th><th scope="col">{t('field.status')}</th><th scope="col">{t('field.assignedTo')}</th><th scope="col">{t('field.doneRatio')}</th>{#if removable}<td></td>{/if}</tr></thead>
      <tbody>
        {#each rows as r (r.key)}
          <tr>
            <th scope="row" style:padding-left="{10 + (r.level ?? 0) * 20}px">{r.prefix ? `${r.prefix} ` : ''}<a href={url(issuePath(r.issue.id))} class:ttkt-issue-closed={r.issue.status.closed}>{issueLabel(r.issue)}</a>: {r.issue.subject}</th>
            <td>{r.issue.status.name}</td>
            <td>{r.issue.assignedTo?.name ?? ''}</td>
            <td>{r.issue.doneRatio ?? 0}%</td>
            {#if removable}<td><button type="button" class="ghost icon" aria-label="{t('relation.delete')}: #{r.issue.id}" title={t('relation.delete')} onclick={() => void change(api.del(`/api/issues/${id}/relations/${r.relation}`))}><Icon name="close" /></button></td>{/if}
          </tr>
        {/each}
      </tbody>
    </table>
  </div>
{/snippet}

<Shell active="/projects" title={i ? `${issueLabel(i)}: ${i.subject}` : `#${id}`} path={i ? [
  { text: t('nav.projects'), href: '/projects' },
  { text: i.project.name, href: projectPath(i.project.identifier) },
  { text: t('nav.issues'), href: `${projectPath(i.project.identifier)}/issues` },
  { text: `#${i.id}`, href: issuePath(i.id) },
] : []}>
  {#snippet heading()}
    {#if i}<span class="row">{issueLabel(i)}<Badge tone={i.status.closed ? 'muted' : 'info'}>{i.status.name}</Badge>{#if i.isPrivate}<Badge tone="bad">{t('field.private')}</Badge>{/if}</span>{:else}#{id}{/if}
  {/snippet}
  {#snippet description()}
    {#if i}{t('issue.addedBy', { author: i.author?.name ?? '-', time: formatTime(i.createdOn) })}{i.updatedOn && i.updatedOn !== i.createdOn ? ` ${t('issue.updatedAt', { time: formatTime(i.updatedOn) })}` : ''}{/if}
  {/snippet}
  {#snippet actions()}
    {#if data && i && writable}
      <button type="button" aria-pressed={data.watching} onclick={() => void change(data!.watching ? api.del(`/api/issues/${id}/watch`) : api.post(`/api/issues/${id}/watch`, {}))}>{t(data.watching ? 'watch.unwatch' : 'watch.watch')}</button>
      {#if data.canViewTime}<a class="button" href={url(`${projectPath(i.project.identifier)}/time_entries?issue_id=~${id}`)}>{t('timelog.spentTime')}</a>{/if}
      {#if data.canLogTime}<a class="button" href={url(`/issues/${id}/time_entries/new`)}>{t('timelog.log')}</a>{/if}
      {#if menu?.can.copy}<a class="button" href={url(`${projectPath(i.project.identifier)}/issues/new?copy_from=${id}`)}>{t('issue.copy.action')}</a>{/if}
      {#if menu?.can.delete}<button type="button" onclick={() => (deleting = true)}>{t('common.delete')}</button>{/if}
      {#if data.canEdit}<button type="button" class="primary" aria-expanded={editing} onclick={edit}>{t('issue.edit')}</button>{/if}
    {/if}
  {/snippet}

  {#if !data || !i}
    <Spinner />
  {:else}
    <div class:ttkt-side={data.watchers}>
      <div class="stack">
        <Section title={i.subject}>
          {#if i.parentId}<div>{t('field.parent')}: <a href={url(issuePath(i.parentId))}>#{i.parentId}</a></div>{/if}
          <dl class="facts">
            <div><dt>{t('field.status')}</dt><dd>{i.status.name}</dd></div>
            {#if enabled('start_date')}<div><dt>{t('field.startDate')}</dt><dd>{dateText(i.startDate) || '-'}</dd></div>{/if}
            {#if enabled('priority_id')}<div><dt>{t('field.priority')}</dt><dd>{i.priority.name}</dd></div>{/if}
            {#if enabled('due_date')}<div><dt>{t('field.dueDate')}</dt><dd>{dateText(i.dueDate) || '-'}</dd></div>{/if}
            {#if enabled('assigned_to_id')}<div><dt>{t('field.assignedTo')}</dt><dd>{i.assignedTo?.name ?? '-'}</dd></div>{/if}
            {#if enabled('done_ratio')}<div><dt>{t('field.doneRatio')}</dt><dd class="done"><progress max="100" value={i.doneRatio ?? 0} aria-label={t('field.doneRatio')}></progress>{i.doneRatio ?? 0}%</dd></div>{/if}
            {#if data.showCategory}<div><dt>{t('field.category')}</dt><dd>{i.category?.name ?? '-'}</dd></div>{/if}
            {#if enabled('estimated_hours')}<div><dt>{t('field.estimatedHours')}</dt><dd>{estimated}</dd></div>{/if}
            {#if data.showFixedVersion}<div><dt>{t('field.fixedVersion')}</dt><dd>{#if i.fixedVersion}<a href={url(`/versions/${i.fixedVersion.id}`)}>{i.fixedVersion.name}</a>{:else}-{/if}</dd></div>{/if}
            {#each data.customFields.filter((f) => !f.fullWidth) as f (f.id)}<div><dt>{f.name}</dt><dd>{@render values(f.values)}</dd></div>{/each}
          </dl>
          {#if enabled('description') && data.description}
            <div><h3>{t('field.description')}</h3><WikiText html={data.descriptionHtml} /></div>
          {/if}
          {#if data.reaction}<div><Reaction objectType="Issue" objectId={i.id} reaction={data.reaction} /></div>{/if}
          {#if data.attachments.length > 0}
            <div>
              <h3>{t('issue.files')}</h3>
              {#each data.attachments as a (a.id)}
                <div class="row">
                  <span><a href={attachmentPath(a)}>{a.filename}</a> <span class="muted">{a.description ? `- ${a.description} ` : ''}({fileSize(a.filesize)}) {a.author?.name ?? ''}, {formatTime(a.createdOn)}</span></span>
                  <a class="button icon" href={downloadPath(a)} aria-label="{t('attachment.download')}: {a.filename}" title={t('attachment.download')}><Icon name="download" /></a>
                  {#if data.canEditAttributes && writable}<button type="button" class="ghost icon" aria-label="{t('attachment.delete')}: {a.filename}" title={t('attachment.delete')} onclick={() => (deletingFile = a)}><Icon name="close" /></button>{/if}
                </div>
              {/each}
              <Thumbnails attachments={data.attachments} settings={data.thumbnails} />
            </div>
          {/if}
          {#each data.customFields.filter((f) => f.fullWidth) as f (f.id)}
            <div><h3>{f.name}</h3><div class="ttkt-pre">{f.values.map((v) => v.text).join('\n') || '-'}</div></div>
          {/each}
        </Section>

        {#if !data.leaf}
          <Section title={t('issue.subtasks')} count={data.children.length}>
            {@render issueTable(data.children.map((c) => ({ key: c.issue.id, issue: c.issue, level: c.level })), false)}
          </Section>
        {/if}

        {#if data.relations.length > 0 || (data.canManageRelations && writable)}
          <Section title={t('issue.relatedIssues')} count={data.relations.length}>
            {#if data.canManageRelations && writable}<IssueRelationForm issueId={id} onsaved={load} />{/if}
            {#if data.relations.length > 0}
              {@render issueTable(data.relations.map((r) => ({ key: r.id, relation: r.id, issue: r.issue, prefix: t(`relation.${r.type}`) + (r.delay ? ` (${t('issue.days', { n: r.delay })})` : '') })), data.canManageRelations && writable)}
            {/if}
          </Section>
        {/if}

        {#if editing}
          <div bind:this={editor}>
            <Section title={t('issue.edit')}>
              <IssueForm issueId={id} oncancel={() => (editing = false)} onsaved={() => { editing = false; flash('ok', t('issue.form.saved')); void load(); }} />
            </Section>
          </div>
        {/if}

        <Section title={t('issue.history')}>
          {#each journals as j (j.id)}
            <IssueJournal {j} issueId={id} canSetPrivate={data.canSetNotesPrivate} attachments={data.attachments} thumbnails={data.thumbnails} onsaved={load} />
          {:else}<span class="muted">{t('issue.noHistory')}</span>{/each}
        </Section>

        {#if data.changesets.length > 0}
          <Section title={t('repository.associated')}>
            {#each data.changesets as c (c.id)}
              <div id="changeset-{c.id}">
                <div class="muted small">{c.user ? c.user.name : c.author} - {formatTime(c.committedOn)}</div>
                <div>{c.project.id !== i.project.id ? `${c.project.name} - ` : ''}<a href={url(revisionPath(c.project.identifier, c.repository, c.identifier))}>{t('repository.revision')} {c.formatIdentifier}</a></div>
                <WikiText html={c.html ?? ''} />
              </div>
            {/each}
          </Section>
        {/if}
      </div>

      {#if data.watchers}
        <Watchers watchers={data.watchers} candidates={data.watcherCandidates ?? []}
          onadd={data.canAddWatchers && writable ? (ids) => change(api.post(`/api/issues/${id}/watchers`, { user_ids: ids })) : undefined}
          onremove={data.canDeleteWatchers && writable ? (user) => change(api.del(`/api/issues/${id}/watchers/${user}`)) : undefined} />
      {/if}
    </div>
  {/if}
</Shell>

{#if deleting && menu && i}
  <DeleteIssues {menu} onclose={() => (deleting = false)} ondeleted={() => (window.location.href = url(`${projectPath(i.project.identifier)}/issues`))} />
{:else if deletingFile}
  <Modal title={t('attachment.delete')} confirmLabel={t('common.delete')} danger onclose={() => (deletingFile = null)}
    onconfirm={async () => { const file = deletingFile!.id; await change(api.del(`/api/attachments/${file}`)); deletingFile = null; }}>
    <p>{t('attachment.confirmDelete', { name: deletingFile.filename })}</p>
  </Modal>
{/if}

<style>
  h3 {
    margin-bottom: 4px;
  }
  .done {
    display: flex;
    align-items: center;
    gap: 8px;
  }
  progress {
    width: 120px;
    accent-color: var(--accent);
  }
  .scroll {
    overflow-x: auto;
  }
  table {
    width: 100%;
    border-collapse: collapse;
  }
  thead :is(th, td) {
    padding: var(--pad) 10px;
    text-align: start;
    font-size: var(--fs-s);
    color: var(--fg-2);
    background: var(--surface-2);
  }
  td,
  thead th {
    white-space: nowrap;
  }
  tbody :is(th, td) {
    padding: var(--pad) 10px;
    text-align: start;
    font-weight: normal;
    border-bottom: 1px solid var(--border);
  }
</style>
