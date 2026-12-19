<script lang="ts">
  import Badge from '@tamacat/svelte-ui/Badge.svelte';

  import { api, errorText } from '../lib/api';
  import { boot, t } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import type { AttachmentLike, ThumbnailSettings } from '../app/attachments.ts';
  import { flash } from '../app/flash.svelte.ts';
  import Reaction from '../app/Reaction.svelte';
  import TextEditor from '../app/TextEditor.svelte';
  import Thumbnails from '../app/Thumbnails.svelte';
  import WikiText from '../app/WikiText.svelte';
  import type { Detail, Journal } from '../app/issue-data.ts';
  import IssueValue from './IssueValue.svelte';

  /** One entry of the history: changes, notes, and editing the notes when allowed (Redmine's journals#edit). */
  let { j, issueId, canSetPrivate, attachments, thumbnails, onsaved }: {
    j: Journal;
    issueId: number;
    canSetPrivate: boolean;
    attachments: AttachmentLike[];
    thumbnails: ThumbnailSettings;
    onsaved: () => void;
  } = $props();

  let draft = $state<{ notes: string; privateNotes: boolean } | null>(null);
  let saving = $state(false);

  // Journal#attachments: the files this change added that the issue still has
  const files = $derived(j.details.filter((d) => d.property === 'attachment' && d.new != null)
    .flatMap((d) => attachments.find((a) => String(a.id) === d.propKey) ?? []));

  const SENTENCES: Record<Detail['mode'], string> = {
    changed: 'journal.changed',
    set: 'journal.setTo',
    added: 'journal.added',
    deleted: 'journal.deleted',
    diff: 'journal.updated',
    noDetail: 'journal.updated',
  };

  async function save() {
    if (!draft) return;
    saving = true;
    try {
      await api.put(`/api/journals/${j.id}`, canSetPrivate ? { ...draft } : { notes: draft.notes });
      draft = null;
      onsaved();
    } catch (e) {
      flash('bad', errorText(e));
    }
    saving = false;
  }
</script>

<!-- Redmine's sentence for a change: the message has {label}, {old}, {new} / {value} in the language's order -->
{#snippet sentence(d: Detail)}
  {#each t(SENTENCES[d.mode]).split(/(\{\w+\})/) as p, i (i)}
    {#if p === '{label}'}<strong>{d.labelKey ? t(d.labelKey) : d.label}</strong>
    {:else if p === '{old}'}{#if d.mode === 'deleted'}<del><IssueValue value={d.old} /></del>{:else}<i><IssueValue value={d.old} /></i>{/if}
    {:else if p === '{new}' || p === '{value}'}<i><IssueValue value={d.new} /></i>
    {:else}{p}{/if}
  {/each}
{/snippet}

<article id="note-{j.indice}">
  <span id="change-{j.id}"></span>
  <div class="row">
    <a href="#note-{j.indice}">#{j.indice}</a>
    <strong>{j.user?.name ?? t('issue.anonymous')}</strong>
    <span class="muted">{formatTime(j.createdOn)}{j.updatedBy ? ` ${t('journal.updatedBy', { user: j.updatedBy.name, time: formatTime(j.updatedOn) })}` : ''}</span>
    {#if j.privateNotes}<Badge tone="bad">{t('issue.privateNotes')}</Badge>{/if}
    {#if j.editable && !boot.readOnly && !draft && j.notes}
      <button type="button" class="ghost" onclick={() => (draft = { notes: j.notes ?? '', privateNotes: j.privateNotes })}>{t('journal.edit')}</button>
    {/if}
  </div>
  {#if j.details.length > 0}<ul class="ttkt-details">{#each j.details as d (d.id)}<li>{@render sentence(d)}</li>{/each}</ul>{/if}
  <Thumbnails attachments={files} settings={thumbnails} />
  {#if draft}
    <TextEditor label={t('issue.form.notes')} value={draft.notes} rows={5} onchange={(v) => { if (draft) draft.notes = v; }} {issueId} />
    {#if canSetPrivate}<label class="check"><input type="checkbox" bind:checked={draft.privateNotes} />{t('issue.privateNotes')}</label>{/if}
    <div class="row">
      <button type="button" class="primary" disabled={saving} onclick={save}>{t('common.save')}</button>
      <button type="button" onclick={() => (draft = null)}>{t('common.cancel')}</button>
    </div>
  {:else if j.notes}
    <WikiText html={j.notesHtml} />
  {/if}
  {#if j.reaction}<div><Reaction objectType="Journal" objectId={j.id} reaction={j.reaction} /></div>{/if}
</article>

<style>
  article {
    display: flex;
    flex-direction: column;
    gap: 6px;
  }
  article:target {
    outline: 2px solid var(--accent-bg);
    outline-offset: 6px;
  }
</style>
