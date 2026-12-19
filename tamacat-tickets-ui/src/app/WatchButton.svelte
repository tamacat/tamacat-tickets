<script lang="ts">
  import { t } from '../lib/boot';

  let { watching, onchange }: { watching: boolean; onchange: (watch: boolean) => void } = $props();
</script>

<button type="button" aria-pressed={watching} onclick={() => onchange(!watching)}>{t(watching ? 'news.unwatch' : 'news.watch')}</button>
