<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';

  import { api, errorText, fieldError, setCsrfToken } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { flash } from '../app/flash.svelte.ts';
  import { formError, passwordRules } from '../app/form.ts';
  import Shell from '../app/Shell.svelte';

  /** Change the own password (Redmine: /my/password). A user who must change it sees only this page. */
  interface Rules {
    minLength: number;
    requiredCharClasses: string[];
    mustChange: boolean;
    allowed: boolean;
  }

  const mustChange = boot.user?.mustChangePassword ?? false;
  let rules = $state.raw<Rules | null>(null);
  let password = $state('');
  let newPassword = $state('');
  let confirmation = $state('');
  let error = $state.raw<unknown>(null);
  let busy = $state(false);
  let done = $state(false);

  api.get<Rules>('/api/my/password').then((r) => (rules = r), (e) => flash('bad', errorText(e)));
  const general = $derived(formError(error, 'password', 'newPassword', 'newPasswordConfirmation'));

  async function submit(ev: SubmitEvent) {
    ev.preventDefault();
    if (busy) return;
    busy = true;
    error = null;
    done = false;
    try {
      const r = await api.post<{ csrfToken: string }>('/api/my/password', { password, newPassword, newPasswordConfirmation: confirmation });
      setCsrfToken(r.csrfToken);
      password = newPassword = confirmation = '';
      done = true;
      if (mustChange) window.location.href = url('/');
    } catch (e) {
      error = e;
    } finally {
      busy = false;
    }
  }
</script>

<Shell active="/my/password" navigation={!mustChange} title={t('password.title')}>
  <form class="narrow" onsubmit={submit}>
    <Section title={t('password.title')}>
      {#if mustChange && !done}<Alert tone="warn">{t('password.mustChange')}</Alert>{/if}
      {#if rules?.allowed === false}<Alert>{t('password.notAllowed')}</Alert>{/if}
      {#if done}<Alert tone="ok">{t('password.changed')}</Alert>{/if}
      {#if general}<Alert tone="bad">{general}</Alert>{/if}
      <Field label={t('password.current')} error={fieldError(error, 'password')}>
        <input type="password" bind:value={password} autocomplete="current-password" />
      </Field>
      <Field label={t('password.new')} help={rules ? passwordRules(rules) : undefined} error={fieldError(error, 'newPassword')}>
        <input type="password" bind:value={newPassword} autocomplete="new-password" />
      </Field>
      <Field label={t('password.confirmation')} error={fieldError(error, 'newPasswordConfirmation')}>
        <input type="password" bind:value={confirmation} autocomplete="new-password" />
      </Field>
      <span class="muted small">{t('password.sessionsNote')}</span>
      <div class="row"><button type="submit" class="primary" disabled={busy || boot.readOnly || rules?.allowed === false}>{t('action.save')}</button></div>
    </Section>
  </form>
</Shell>
