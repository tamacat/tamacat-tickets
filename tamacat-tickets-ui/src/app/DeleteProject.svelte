<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Modal from '@tamacat/svelte-ui/Modal.svelte';

  import { api, errorText } from '../lib/api';
  import { t } from '../lib/boot';
  import { flash } from './flash.svelte.ts';
  import { focus } from './form.ts';
  import Sudo from './Sudo.svelte';

  /**
   * Redmine's project deletion confirmation (projects/destroy): the identifier must be typed; the
   * project and its subprojects are then scheduled for deletion and deleted in the background.
   */
  let { project, subprojects, onclose, ondeleted }: {
    project: { identifier: string; name: string };
    subprojects: string[];
    onclose: () => void;
    ondeleted: (admin: boolean) => void;
  } = $props();

  let confirm = $state('');
  let sudo: Sudo;

  async function destroy() {
    try {
      await sudo.run(async (password) => {
        const r = await api.del<{ admin: boolean }>(`/api/projects/${encodeURIComponent(project.identifier)}`, { confirm, password: password ?? null });
        ondeleted(r.admin);
      });
    } catch (e) {
      flash('bad', errorText(e));
      onclose();
    }
  }
</script>

<Modal title={t('project.delete')} confirmLabel={t('common.delete')} danger canConfirm={confirm === project.identifier} {onclose} onconfirm={destroy}>
  <Alert tone="warn">{t('project.deleteConfirm', { name: project.name })}</Alert>
  {#if subprojects.length > 0}<div>{t('project.deleteSubprojects', { names: subprojects.join(', ') })}</div>{/if}
  <Field label={t('project.deleteIdentifier', { identifier: project.identifier })}><input bind:value={confirm} autocomplete="off" {@attach focus} /></Field>
</Modal>
<Sudo bind:this={sudo} />
