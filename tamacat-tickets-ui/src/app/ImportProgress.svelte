<script lang="ts">
  import { t } from '../lib/boot';
  import type { Progress } from './import-data.ts';

  let { progress }: { progress: Progress } = $props();
  const text = $derived(t('import.running', { current: progress.current, total: progress.total }));
</script>

<div class="row" role="status"><progress max={progress.total || 1} value={progress.current} aria-label={text}></progress><span class="muted">{text}</span></div>

<style>
  progress {
    width: min(320px, 100%);
    accent-color: var(--accent);
  }
</style>
