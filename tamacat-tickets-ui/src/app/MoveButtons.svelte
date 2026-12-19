<script lang="ts">
  import Icon from '@tamacat/svelte-ui/Icon.svelte';

  import { t } from '../lib/boot';
  import { writable } from './admin.ts';

  /** The ↑ ↓ buttons of a sorted list; "position" counts from 1. */
  let { position, count, onmove }: { position: number; count: number; onmove: (position: number) => void } = $props();
</script>

<span class="row">
  <button type="button" class="ghost icon" aria-label={t('admin.moveUp')} title={t('admin.moveUp')} disabled={!writable || position <= 1} onclick={() => onmove(position - 1)}><Icon name="up" /></button>
  <button type="button" class="ghost icon" aria-label={t('admin.moveDown')} title={t('admin.moveDown')} disabled={!writable || position >= count} onclick={() => onmove(position + 1)}><Icon name="down" /></button>
</span>

<style>
  .row {
    flex-wrap: nowrap;
    gap: 0;
  }
</style>
