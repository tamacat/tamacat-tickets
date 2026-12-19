<script lang="ts" module>
  /** The reactions of an issue or a journal for the viewer (T-501). */
  export interface ReactionData {
    count: number;
    /** the first names, newest first (Redmine shows 10 and "N other users") */
    names: string[];
    /** the viewer's own reaction */
    reactionId: number | null;
    editable: boolean;
  }
</script>

<script lang="ts">
  import { api, errorText } from '../lib/api';
  import { boot, t } from '../lib/boot';
  import { flash } from './flash.svelte.ts';

  /** Redmine's reaction_button: a thumbs up with the count; pressed again, the reaction is taken back. */
  let { objectType, objectId, reaction }: { objectType: 'Issue' | 'Journal' | 'News' | 'Comment' | 'Message'; objectId: number; reaction: ReactionData } = $props();

  // the own change until the page reads the object again
  let r = $derived(reaction);
  let busy = $state(false);

  /** Redmine's tooltip: "A, B and 3 other users". */
  const title = $derived.by(() => {
    if (r.count === 0) return undefined;
    const others = r.count - r.names.length;
    const names = others > 0 ? [...r.names, t('reaction.otherUsers', { count: others })] : r.names;
    return names.length <= 1 ? names.join('') : t('reaction.list', { names: names.slice(0, -1).join(', '), last: names[names.length - 1] });
  });

  async function toggle() {
    busy = true;
    try {
      r = r.reactionId != null
        ? await api.del<ReactionData>(`/api/reactions/${r.reactionId}?objectType=${objectType}&objectId=${objectId}`)
        : await api.post<ReactionData>('/api/reactions', { objectType, objectId });
    } catch (e) {
      flash('bad', errorText(e));
    }
    busy = false;
  }
</script>

{#snippet thumb()}
  <svg viewBox="0 0 16 16" width="16" height="16" aria-hidden="true" class:on={r.reactionId != null}><path d="M5 7l3-5c1.2 0 1.8 1 1.5 2.2L9 6.5h3.6c.9 0 1.5.8 1.3 1.7l-1 4.2c-.2.7-.8 1.1-1.5 1.1H5zM5 7H2.5v6.5H5" /></svg>
{/snippet}

<span {title}>
  {#if !r.editable || boot.readOnly}
    <span class="muted still">{@render thumb()}{r.count > 0 ? r.count : ''}</span>
  {:else}
    <button type="button" class="ghost" disabled={busy} aria-pressed={r.reactionId != null} aria-label="{t(r.reactionId != null ? 'reaction.remove' : 'reaction.add')}{r.count > 0 ? ` (${r.count})` : ''}" onclick={toggle}>
      {@render thumb()}{r.count > 0 ? r.count : ''}
    </button>
  {/if}
</span>

<style>
  svg {
    fill: none;
    stroke: currentColor;
    stroke-width: 1.3;
    stroke-linejoin: round;
  }
  svg.on {
    fill: var(--accent-bg);
    stroke: var(--accent);
  }
  .still {
    display: inline-flex;
    align-items: center;
    gap: 6px;
  }
</style>
