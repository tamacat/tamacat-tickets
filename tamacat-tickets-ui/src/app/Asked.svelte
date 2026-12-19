<script lang="ts">
  import Modal from '@tamacat/svelte-ui/Modal.svelte';

  import { errorText } from '../lib/api';
  import { t } from '../lib/boot';
  import { asked } from './ask.svelte.ts';
  import { flash } from './flash.svelte.ts';

  const q = $derived(asked.question);

  async function run() {
    try {
      await q?.run();
    } catch (e) {
      flash('bad', errorText(e));
    }
    asked.question = null;
  }
</script>

{#if q}
  <Modal title={q.title} confirmLabel={q.label ?? t('common.delete')} danger={q.danger ?? true} onclose={() => (asked.question = null)} onconfirm={run}><p>{q.text}</p></Modal>
{/if}
