<script lang="ts">
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';
  import Tabs from '@tamacat/svelte-ui/Tabs.svelte';

  import { api, errorText } from '../lib/api';
  import { t } from '../lib/boot';
  import WikiText from './WikiText.svelte';

  /**
   * A text area with Redmine's "Preview" tab: the server renders the text as it will be shown
   * (links resolved for the issue or project).
   */
  let { value, onchange, rows = 6, label, issueId, project }: {
    value: string;
    onchange: (v: string) => void;
    rows?: number;
    label: string;
    issueId?: number;
    project?: string;
  } = $props();

  let tab = $state('edit');
  let html = $state<string | null>(null);
  let error = $state<string | null>(null);

  async function show(id: string) {
    tab = id;
    if (id !== 'preview') return;
    html = error = null;
    try {
      const r = await api.post<{ html: string }>('/api/preview', { text: value, issueId: issueId ?? null, project: issueId ? null : project ?? null });
      html = r.html;
    } catch (e) {
      error = errorText(e);
    }
  }
</script>

<div class="editor">
  <Tabs tabs={[{ id: 'edit', label: t('text.edit') }, { id: 'preview', label: t('text.preview') }]} active={tab} onchange={(id) => void show(id)} />
  {#if tab === 'edit'}
    <textarea {rows} aria-label={label} {value} oninput={(e) => onchange(e.currentTarget.value)}></textarea>
  {:else}
    <div class="preview">
      {#if error}<span class="error">{error}</span>{:else if html === null}<Spinner />{:else if html === ''}<span class="muted">{t('text.empty')}</span>{:else}<WikiText {html} />{/if}
    </div>
  {/if}
</div>

<style>
  .editor {
    display: flex;
    flex-direction: column;
    gap: 6px;
    width: 100%;
  }
  textarea {
    width: 100%;
    resize: vertical;
  }
  .preview {
    min-height: 80px;
    padding: 8px 12px;
    border: 1px solid var(--border);
    border-radius: var(--radius-control);
  }
  .error {
    color: var(--bad);
  }
</style>
