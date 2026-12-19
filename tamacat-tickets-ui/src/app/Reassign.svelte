<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Modal from '@tamacat/svelte-ui/Modal.svelte';

  import { t } from '../lib/boot';
  import type { Named } from './admin.ts';

  /** Deleting a value that is in use: another one takes its place. */
  let { name, help, others, onconfirm, onclose }: { name: string; help: string; others: Named[]; onconfirm: (to: string) => Promise<void>; onclose: () => void } = $props();
  let to = $state('');
</script>

<Modal title="{t('common.delete')}: {name}" confirmLabel={t('common.delete')} danger canConfirm={to !== ''} {onclose} onconfirm={() => onconfirm(to)}>
  <Field label={t('admin.reassignTo')} {help}><select bind:value={to}><option value=""></option>{#each others as o (o.id)}<option value={String(o.id)}>{o.name}</option>{/each}</select></Field>
</Modal>
