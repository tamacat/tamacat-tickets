<script lang="ts">
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';

  import { t } from '../lib/boot';
  import Choose from './Choose.svelte';

  interface Watcher {
    id: number;
    name: string;
    group: boolean;
  }

  /** Who watches an issue or a topic. */
  let { watchers, candidates, onadd, onremove }: {
    watchers: Watcher[];
    candidates: Watcher[];
    /** without it nobody can be added */
    onadd?: (ids: number[]) => Promise<void>;
    onremove?: (id: number) => Promise<void>;
  } = $props();

  let chosen = $state.raw<string[]>([]);

  async function add() {
    await onadd?.(chosen.map(Number));
    chosen = [];
  }
</script>

<Section title={t('issue.watchers')} count={watchers.length}>
  <div>
    {#each watchers as w (w.id)}
      <div class="row">{w.name}{#if onremove}<button type="button" class="ghost icon" aria-label="{t('watch.remove')}: {w.name}" title={t('watch.remove')} onclick={() => void onremove(w.id)}><Icon name="close" /></button>{/if}</div>
    {:else}<span class="muted">-</span>{/each}
  </div>
  {#if onadd && candidates.length > 0}
    <details>
      <summary>{t('watch.add')}</summary>
      <div class="stack">
        <Choose label={t('watch.add')} bind:value={chosen} items={candidates.map((c) => ({ id: String(c.id), name: c.name, hint: c.group ? t('watch.group') : undefined }))} />
        <div><button type="button" disabled={chosen.length === 0} onclick={add}>{t('common.add')}</button></div>
      </div>
    </details>
  {/if}
</Section>
