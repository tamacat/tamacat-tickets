<script lang="ts">
  import Icon from '@tamacat/svelte-ui/Icon.svelte';

  import { t } from '../lib/boot';
  import { fileSize } from './values.ts';

  /** Files to upload: chosen or dropped, each can be taken out again. */
  let { files, onchange, multiple = true, label, accept }: {
    files: File[];
    onchange: (files: File[]) => void;
    multiple?: boolean;
    label: string;
    accept?: string;
  } = $props();

  let input: HTMLInputElement;
  let over = $state(false);

  function add(list: FileList | null | undefined) {
    const added = [...(list ?? [])];
    if (added.length > 0) onchange(multiple ? [...files, ...added] : added.slice(0, 1));
  }
</script>

<div class="drop" class:over role="group" aria-label={label}
  ondragover={(e) => { e.preventDefault(); over = true; }}
  ondragleave={() => (over = false)}
  ondrop={(e) => { e.preventDefault(); over = false; add(e.dataTransfer?.files); }}>
  <input bind:this={input} type="file" class="sr-only" tabindex="-1" aria-hidden="true" {multiple} {accept} onchange={(e) => { add(e.currentTarget.files); e.currentTarget.value = ''; }} />
  <button type="button" onclick={() => input.click()}>{t('attachment.choose')}</button>
  <span class="muted small">{t('attachment.drop')}</span>
</div>
{#each files as f, i (f)}
  <span class="chip">{f.name} ({fileSize(f.size)})<button type="button" class="ghost" aria-label="{t('attachment.remove')}: {f.name}" onclick={() => onchange(files.filter((_, j) => j !== i))}><Icon name="close" /></button></span>
{/each}

<style>
  .drop {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 10px;
    width: 100%;
    padding: 10px;
    border: 1px dashed var(--border-strong);
    border-radius: var(--radius-control);
  }
  .over {
    border-color: var(--accent);
    background: var(--accent-bg);
  }
</style>
