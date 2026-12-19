<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';

  import { api, ApiError, errorText, setCsrfToken } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { getPasskey, passkeysSupported } from '../lib/webauthn';
  import { focus } from '../app/form.ts';
  import PublicPage from '../app/PublicPage.svelte';

  /** Sign in with a Redmine user. */
  interface LoginResponse {
    csrfToken?: string;
    mustChangePassword?: boolean;
    /** T-305: two-factor authentication must be set up first */
    mustActivateTwofa?: boolean;
    twofa?: boolean;
    /** T-403: which second steps the user has */
    totp?: boolean;
    passkey?: boolean;
  }

  let login = $state('');
  let password = $state('');
  let error = $state<string | null>(null);
  // T-304: a registered user may ask for a new activation mail
  let notActivated = $state(false);
  let busy = $state(false);
  // the second step (T-112): the code of the authenticator app or a backup code; T-403: or a passkey
  let twofa = $state(false);
  let code = $state('');
  let methods = $state({ totp: true, passkey: false });
  const passkeys = !!boot.account?.passkey && passkeysSupported();

  /**
   * Where to go after signing in: Redmine's back_url, only when it is a path of this application
   * (no other site, no protocol-relative or backslash tricks).
   */
  function backUrl(): string {
    const v = new URLSearchParams(window.location.search).get('back_url');
    const base = boot.contextPath + '/';
    if (v && v.startsWith(base) && !v.startsWith('//') && !v.includes('\\') && !/[\u0000-\u001f]/.test(v)) return v;
    return url('/');
  }

  function signedIn(r: LoginResponse) {
    if (r.csrfToken) setCsrfToken(r.csrfToken);
    window.location.href = r.mustChangePassword ? url('/my/password') : r.mustActivateTwofa ? url('/my/twofa') : backUrl();
  }

  function begin() {
    busy = true;
    error = null;
    notActivated = false;
  }

  function failed(e: unknown) {
    error = errorText(e);
    notActivated = e instanceof ApiError && e.key === 'error.login.notActivated';
    busy = false;
  }

  /** The language of this session; the page is reloaded in it. */
  async function changeLocale(locale: 'en' | 'ja') {
    if (locale === boot.locale) return;
    try {
      await api.put('/api/session/locale', { locale });
      window.location.reload();
    } catch (e) {
      failed(e);
    }
  }

  /** A passkey alone (no login), or the passkey as the second step. */
  async function withPasskey(second: boolean) {
    begin();
    try {
      const base = second ? '/api/login/twofa/passkey' : '/api/login/passkey';
      const credential = await getPasskey(await api.post<unknown>(base + '/options'));
      signedIn(await api.post<LoginResponse>(base, credential));
    } catch (e) {
      failed(e);
      // an expired second step or too many tries: sign in again
      if (second && e instanceof ApiError && e.key !== 'error.passkey.failed' && e.key !== 'error.passkey.cancelled') twofa = false;
    }
  }

  async function submit(ev: SubmitEvent) {
    ev.preventDefault();
    if (busy || (twofa && !methods.totp)) return;
    begin();
    try {
      const r = twofa ? await api.post<LoginResponse>('/api/login/twofa', { code }) : await api.post<LoginResponse>('/api/login', { login, password });
      if (!r.twofa) {
        signedIn(r);
        return;
      }
      if (r.csrfToken) setCsrfToken(r.csrfToken);
      twofa = true;
      methods = { totp: r.totp ?? true, passkey: !!r.passkey && passkeysSupported() };
      code = '';
      password = '';
      busy = false;
    } catch (e) {
      if (e instanceof ApiError && e.key === 'error.login.registrationRequired') {
        // found in an LDAP source, but not a valid user yet: the registration form (T-404)
        window.location.href = url('/account/register');
        return;
      }
      failed(e);
      password = '';
      code = '';
      // an expired second step or too many wrong codes: sign in again
      if (twofa && e instanceof ApiError && e.key !== 'error.twofa.invalid') twofa = false;
    }
  }

  async function resendActivation() {
    busy = true;
    try {
      await api.post('/api/account/activation_email');
      window.location.reload(); // the message comes as the page's flash
    } catch (e) {
      failed(e);
      notActivated = false;
    }
  }
</script>

<PublicPage back={false} flash={!error}>
  <form onsubmit={submit}>
    <Section title={t('login.title')}>
      {#if error}
        <Alert tone="bad">
          {error}
          {#if notActivated}<button type="button" disabled={busy} onclick={resendActivation}>{t('account.resendActivation')}</button>{/if}
        </Alert>
      {/if}
      {#if twofa && !methods.totp}
        <p>{t('passkey.secondStepHelp')}</p>
      {:else if twofa}
        <Field label={t('twofa.code')} help={methods.passkey ? t('passkey.codeOrPasskey') : t('twofa.description')}>
          <input bind:value={code} autocomplete="one-time-code" inputmode="numeric" {@attach focus} />
        </Field>
      {:else}
        <Field label={t('field.login')}><input bind:value={login} autocomplete="username" {@attach focus} /></Field>
        <Field label={t('field.password')}><input type="password" bind:value={password} autocomplete="current-password" /></Field>
      {/if}
      <div class="row">
        {#if !twofa || methods.totp}<button type="submit" class="primary" disabled={busy}>{t('login.submit')}</button>{/if}
        {#if !twofa && passkeys}
          <button type="button" disabled={busy} onclick={() => void withPasskey(false)}><Icon name="key" />{t('passkey.signIn')}</button>
        {:else if twofa && methods.passkey}
          <button type="button" class={methods.totp ? '' : 'primary'} disabled={busy} onclick={() => void withPasskey(true)}><Icon name="key" />{t('passkey.useForSecondStep')}</button>
        {/if}
      </div>
    </Section>
  </form>
  <div class="row spread">
    <span class="row">
      {#if boot.account?.lostPassword}<a href={url('/account/lost_password')}>{t('account.lostPasswordLink')}</a>{/if}
      {#if boot.account?.register}<a href={url('/account/register')}>{t('account.registerLink')}</a>{/if}
    </span>
    <span class="row" role="group" aria-label={t('nav.language')}>
      <button type="button" class="ghost" lang="en" aria-pressed={boot.locale === 'en'} onclick={() => void changeLocale('en')}>English</button>
      <button type="button" class="ghost" lang="ja" aria-pressed={boot.locale === 'ja'} onclick={() => void changeLocale('ja')}>日本語</button>
    </span>
  </div>
</PublicPage>

<style>
  p {
    margin: 0;
  }
  [aria-pressed='true'] {
    font-weight: 600;
  }
</style>
