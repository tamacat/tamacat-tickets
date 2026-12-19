<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';

  import { t, url } from '../lib/boot';
  import { problem } from './form.ts';

  /** The end of a form: what is wrong, the button that saves and the way back. */
  let { error, invalid, saving, label, cancel, disabled = false }: {
    error: unknown;
    /** message when fields are invalid */
    invalid: string;
    saving: boolean;
    label: string;
    /** context-relative */
    cancel: string;
    disabled?: boolean;
  } = $props();
</script>

{#if error}<Alert tone="bad">{problem(error, invalid)}</Alert>{/if}
<div class="row">
  <button type="submit" class="primary" disabled={saving || disabled}>{label}</button>
  <a class="button" href={url(cancel)}>{t('common.cancel')}</a>
</div>
