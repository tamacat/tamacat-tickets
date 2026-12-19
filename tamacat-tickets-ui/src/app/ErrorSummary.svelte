<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';

  import { t } from '../lib/boot';
  import { label, msg } from './admin.ts';

  /** Redmine's error explanation: one line per invalid field. */
  let { errors }: { errors: Record<string, string> } = $props();
  const list = $derived(Object.entries(errors));
</script>

{#if list.length > 0}
  <Alert tone="bad">
    <strong>{t('error.validation')}</strong>
    <ul>{#each list as [f, k] (f)}<li>{f === 'base' || k.startsWith('error.password.') ? msg(k) : `${label(f)} ${msg(k)}`}</li>{/each}</ul>
  </Alert>
{/if}

<style>
  ul {
    margin: 4px 0 0;
    padding-left: 20px;
  }
</style>
