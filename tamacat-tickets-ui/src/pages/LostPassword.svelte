<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, ApiError, fieldError } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { focus, formError, passwordRules } from '../app/form.ts';
  import PublicPage from '../app/PublicPage.svelte';

  /**
   * Lost password (T-304, Redmine's /account/lost_password): without a token, the form asking for the mail;
   * with the token of the mailed link (kept in the session), the new password.
   */
  interface RecoveryState {
    state: 'valid' | 'expired' | 'invalid';
    login?: string;
    minLength?: number;
    requiredCharClasses?: string[];
  }

  let recovery = $state.raw<RecoveryState | null>(null);
  let mail = $state('');
  let newPassword = $state('');
  let confirmation = $state('');
  let error = $state.raw<unknown>(null);
  let busy = $state(false);

  api.get<RecoveryState>('/api/account/recovery').then((r) => (recovery = r), () => (recovery = { state: 'invalid' }));

  const general = $derived(formError(error, 'mail', 'newPassword', 'newPasswordConfirmation'));
  const notActivated = $derived(error instanceof ApiError && error.key === 'error.login.notActivated');

  /** Sends a request; its message comes on the sign-in page. */
  async function send(path: string, body?: unknown) {
    if (busy) return;
    busy = true;
    error = null;
    try {
      await api.post(path, body);
      window.location.href = url('/login');
    } catch (e) {
      if (path === '/api/account/recovery' && e instanceof ApiError && e.status === 404) {
        window.location.reload(); // the token is no longer valid
        return;
      }
      error = e;
      newPassword = confirmation = '';
      busy = false;
    }
  }
</script>

<PublicPage>
  {#if !recovery}
    <Spinner />
  {:else if recovery.state === 'valid'}
    <form onsubmit={(e) => { e.preventDefault(); void send('/api/account/recovery', { newPassword, newPasswordConfirmation: confirmation }); }}>
      <Section title={t('account.lostPassword')} help={t('account.newPasswordFor', { login: recovery.login ?? '' })}>
        {#if general}<Alert tone="bad">{general}</Alert>{/if}
        <Field label={t('password.new')} help={passwordRules(recovery)} error={fieldError(error, 'newPassword')}>
          <input type="password" bind:value={newPassword} autocomplete="new-password" {@attach focus} />
        </Field>
        <Field label={t('password.confirmation')} error={fieldError(error, 'newPasswordConfirmation')}>
          <input type="password" bind:value={confirmation} autocomplete="new-password" />
        </Field>
        <div class="row"><button type="submit" class="primary" disabled={busy || boot.readOnly}>{t('account.setPassword')}</button></div>
      </Section>
    </form>
  {:else}
    <form onsubmit={(e) => { e.preventDefault(); void send('/api/account/lost_password', { mail }); }}>
      <Section title={t('account.lostPassword')}>
        {#if recovery.state === 'expired'}<Alert tone="bad">{t('account.tokenExpired')}</Alert>{/if}
        {#if general}
          <Alert tone="bad">
            {general}
            {#if notActivated}<button type="button" disabled={busy} onclick={() => void send('/api/account/activation_email')}>{t('account.resendActivation')}</button>{/if}
          </Alert>
        {/if}
        <Field label={t('account.mail')} help={t('account.lostPasswordHelp')} error={fieldError(error, 'mail')}>
          <input type="email" bind:value={mail} autocomplete="email" {@attach focus} />
        </Field>
        <div class="row"><button type="submit" class="primary" disabled={busy || boot.readOnly}>{t('account.sendLink')}</button></div>
      </Section>
    </form>
  {/if}
</PublicPage>
