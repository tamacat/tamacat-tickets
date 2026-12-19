<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText, fieldError, setCsrfToken } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { focus, formError, passwordRules } from '../app/form.ts';
  import PublicPage from '../app/PublicPage.svelte';

  /** Self-registration (T-304, Redmine's /account/register). */
  interface CustomField {
    id: number;
    name: string;
    format: string;
    required: boolean;
    possibleValues: string[];
    defaultValue?: string;
    description?: string;
  }

  interface RegisterForm {
    mode: 'EMAIL' | 'MANUAL' | 'AUTOMATIC' | 'AUTH_SOURCE';
    /** T-404: after an LDAP sign-in, what the directory gave (no login or password to enter) */
    authSource?: { login: string; firstname?: string; lastname?: string; mail?: string };
    minLength: number;
    requiredCharClasses: string[];
    customFields: CustomField[];
  }

  let form = $state.raw<RegisterForm | null>(null);
  let loadError = $state<string>();
  let user = $state<Record<string, string>>({ language: boot.locale });
  let custom = $state<Record<string, string>>({});
  let error = $state.raw<unknown>(null);
  let busy = $state(false);

  api.get<RegisterForm>('/api/account/register').then((f) => {
    const a = f.authSource;
    if (a) user = { ...user, firstname: a.firstname ?? '', lastname: a.lastname ?? '', mail: a.mail ?? '' };
    custom = Object.fromEntries(f.customFields.map((cf) => [String(cf.id), cf.defaultValue ?? '']));
    form = f;
  }, (e) => (loadError = errorText(e)));

  const general = $derived(formError(error, 'login', 'password', 'firstname', 'lastname', 'email_address.address',
    ...(form?.customFields ?? []).map((cf) => `custom_field_values.${cf.id}`)));
  const HELP = { AUTH_SOURCE: 'account.authSourceRegistration', EMAIL: 'account.registerByEmail', MANUAL: 'account.registerByAdmin', AUTOMATIC: '' };

  async function submit(ev: SubmitEvent) {
    ev.preventDefault();
    if (busy) return;
    busy = true;
    error = null;
    try {
      const r = await api.post<{ mode: string; csrfToken?: string }>('/api/account/register', { user: { ...user, custom_field_values: custom }, pref: {} });
      if (r.csrfToken) setCsrfToken(r.csrfToken);
      // signed in at once, or the message "check your mail" / "wait for an administrator" on the sign-in page
      window.location.href = url(r.mode === 'AUTOMATIC' || r.mode === 'AUTH_SOURCE' ? '/my/account' : '/login');
    } catch (e) {
      error = e;
      user.password = '';
      user.password_confirmation = '';
      busy = false;
    }
  }
</script>

<PublicPage>
  {#if loadError}
    <Alert tone="bad">{loadError}</Alert>
  {:else if !form}
    <Spinner />
  {:else}
    <form onsubmit={submit}>
      <Section title={t('account.register')} help={HELP[form.mode] ? t(HELP[form.mode]) : undefined}>
        {#if general}<Alert tone="bad">{general}</Alert>{/if}
        <Field label={t('field.login')} error={fieldError(error, 'login')}>
          {#if form.authSource}<input value={form.authSource.login} disabled />{:else}<input bind:value={user.login} autocomplete="username" {@attach focus} />{/if}
        </Field>
        {#if !form.authSource}
          <Field label={t('field.password')} help={passwordRules(form)} error={fieldError(error, 'password')}>
            <input type="password" bind:value={user.password} autocomplete="new-password" />
          </Field>
          <Field label={t('account.passwordConfirmation')}><input type="password" bind:value={user.password_confirmation} autocomplete="new-password" /></Field>
        {/if}
        <Field label={t('account.firstname')} error={fieldError(error, 'firstname')}><input bind:value={user.firstname} autocomplete="given-name" /></Field>
        <Field label={t('account.lastname')} error={fieldError(error, 'lastname')}><input bind:value={user.lastname} autocomplete="family-name" /></Field>
        <Field label={t('account.mail')} error={fieldError(error, 'email_address.address')}><input type="email" bind:value={user.mail} autocomplete="email" /></Field>
        <Field label={t('nav.language')}>
          <select bind:value={user.language}><option value="en">English</option><option value="ja">日本語</option></select>
        </Field>
        {#each form.customFields as cf (cf.id)}
          <Field label={cf.required ? `${cf.name} *` : cf.name} help={cf.description} error={fieldError(error, `custom_field_values.${cf.id}`)}>
            {#if cf.format === 'list' || cf.format === 'bool'}
              <select bind:value={custom[cf.id]}>
                {#if !cf.required || !custom[cf.id]}<option value="">-</option>{/if}
                {#each cf.format === 'bool' ? ['1', '0'] : cf.possibleValues as v (v)}
                  <option value={v}>{cf.format === 'bool' ? t(v === '1' ? 'common.yes' : 'common.no') : v}</option>
                {/each}
              </select>
            {:else}<input bind:value={custom[cf.id]} />{/if}
          </Field>
        {/each}
        <div class="row"><button type="submit" class="primary" disabled={busy || boot.readOnly}>{t('account.register')}</button></div>
      </Section>
    </form>
  {/if}
</PublicPage>
