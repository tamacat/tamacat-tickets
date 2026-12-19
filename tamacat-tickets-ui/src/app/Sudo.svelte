<script lang="ts" module>
  /** A request that may need the password again (Redmine's sudo mode). */
  export type Request = (password?: string) => Promise<unknown>;
</script>

<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Modal from '@tamacat/svelte-ui/Modal.svelte';

  import { ApiError, errorText } from '../lib/api';
  import { t } from '../lib/boot';
  import { focus } from './form.ts';

  let { onerror }: { /** what is wrong with the change itself; shown in the dialog without it */ onerror?: (e: unknown) => void } = $props();

  let pending = $state.raw<Request | null>(null);
  let password = $state('');
  let error = $state<string>();

  /** Runs a change; asks for the password when the server wants it, then runs it again. */
  export async function run(request: Request): Promise<void> {
    try {
      await request();
    } catch (e) {
      if (!(e instanceof ApiError) || e.key !== 'error.sudoRequired') throw e;
      password = '';
      error = undefined;
      pending = request;
    }
  }

  async function confirm() {
    try {
      await pending?.(password);
      pending = null;
    } catch (e) {
      if (e instanceof ApiError && e.fields.password && e.key !== 'error.sudoRequired') error = t(e.fields.password);
      else if (onerror) {
        pending = null;
        onerror(e);
      } else error = errorText(e);
    }
  }
</script>

{#if pending}
  <Modal title={t('account.sudoTitle')} confirmLabel={t('account.sudoConfirm')} onclose={() => (pending = null)} onconfirm={confirm}>
    <Field label={t('field.password')} help={t('account.sudoText')} {error}>
      <input type="password" autocomplete="current-password" bind:value={password} {@attach focus} />
    </Field>
  </Modal>
{/if}
