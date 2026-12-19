<script lang="ts">
  import qrcode from 'qrcode-generator';
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Modal from '@tamacat/svelte-ui/Modal.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText, fieldError, setCsrfToken } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { timestampText } from '../lib/dates';
  import { flash } from '../app/flash.svelte.ts';
  import { focus, formError } from '../app/form.ts';
  import Shell from '../app/Shell.svelte';
  import Sudo, { type Request } from '../app/Sudo.svelte';

  /**
   * Two-factor authentication of the own account (T-305, Redmine's /my/twofa/...): set up with an
   * authenticator app (QR code or the key), turn it off, new backup codes. A user the administrator
   * requires to use it sees only this page until it is set up.
   */
  interface Status {
    enabled: boolean;
    active: boolean;
    scheme?: string;
    hasBackupCodes: boolean;
    mustActivate: boolean;
  }

  let status = $state.raw<Status | null>(null);
  let pairing = $state.raw<{ key: string; uri: string } | null>(null);
  let codes = $state.raw<{ codes: string[]; previous?: string } | null>(null);
  let code = $state('');
  let mode = $state<'deactivate' | 'backup' | null>(null);
  let error = $state.raw<unknown>(null);
  let busy = $state(false);
  let replacing = $state(false);
  let sudo = $state<Sudo>();
  const mustActivate = $derived(status?.mustActivate ?? false);

  /** The otpauth URI as a QR code (a data URL: the CSP allows img-src data:). */
  function qrDataUrl(text: string): string {
    const qr = qrcode(0, 'M');
    qr.addData(text);
    qr.make();
    return qr.createDataURL(4, 8);
  }

  /** In groups of four, as it is typed into an app. */
  const grouped = (s: string) => s.replace(/(.{4})(?=.)/g, '$1 ');

  async function load() {
    try {
      status = await api.get<Status>('/api/my/twofa');
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  // Redmine's check_twofa_activation: a user who must set it up starts with a new key at once
  void load().then(() => {
    if (status?.mustActivate && status.enabled && !status.active) void start();
  });

  function show(m: typeof mode) {
    code = '';
    error = null;
    codes = null;
    mode = m;
  }

  async function start() {
    show(null);
    try {
      await sudo?.run(async (password) => {
        pairing = await api.post('/api/my/twofa/activate/init', { password: password ?? null });
      });
    } catch (e) {
      flash('bad', errorText(e));
    }
  }

  async function activate(ev: SubmitEvent) {
    ev.preventDefault();
    if (busy) return;
    busy = true;
    error = null;
    try {
      const r = await api.post<{ csrfToken: string }>('/api/my/twofa/activate', { code });
      setCsrfToken(r.csrfToken);
      pairing = null;
      flash('ok', t('twofa.activated'));
      await load();
    } catch (e) {
      error = e;
    }
    code = '';
    busy = false;
  }

  async function submitCode() {
    if (busy) return;
    busy = true;
    error = null;
    const deactivate = mode === 'deactivate';
    const entered = code;
    const request: Request = async (password) => {
      const body = { code: entered, password: password ?? null };
      if (deactivate) {
        await api.post('/api/my/twofa/deactivate', body);
        show(null);
        flash('ok', t('twofa.deactivated'));
      } else {
        const r = await api.post<{ codes: string[]; previous?: string }>('/api/my/twofa/backup_codes', body);
        show(null);
        codes = r;
      }
      await load();
    };
    try {
      await sudo?.run(request);
    } catch (e) {
      error = e;
      code = '';
    }
    busy = false;
  }
</script>

<Shell active="/" navigation={!mustActivate} title={t('twofa.title')}
  path={mustActivate ? [] : [{ text: t('account.title'), href: '/my/account' }, { text: t('twofa.title'), href: '/my/twofa' }]}>
  {#if !status}
    <Spinner />
  {:else}
    {#if mustActivate}<Alert tone="warn">{t('twofa.required')}</Alert>{/if}
    {#if !status.enabled}<Alert>{t('twofa.disabledBySetting')}</Alert>{/if}

    {#if status.enabled && !status.active && !pairing}
      <Section title={t('twofa.app')}>
        <p>{t('twofa.notActive')}</p>
        <div class="row"><button type="button" class="primary" disabled={boot.readOnly} onclick={start}>{t('twofa.setUp')}</button></div>
      </Section>
    {:else if status.enabled && !status.active && pairing}
      <form class="narrow" onsubmit={activate}>
        <Section title={t('twofa.app')} help={t('twofa.pairingHelp')}>
          <img src={qrDataUrl(pairing.uri)} alt={t('twofa.qr')} width="200" height="200" />
          <Field label={t('twofa.key')} group><code>{grouped(pairing.key)}</code></Field>
          <Field label={t('twofa.code')} error={fieldError(error, 'code')}>
            <input bind:value={code} inputmode="numeric" autocomplete="one-time-code" {@attach focus} />
          </Field>
          {#if formError(error, 'code')}<Alert tone="bad">{formError(error, 'code')}</Alert>{/if}
          <div class="row">
            <button type="submit" class="primary" disabled={busy}>{t('twofa.activate')}</button>
            {#if !mustActivate}<button type="button" onclick={() => (pairing = null)}>{t('common.cancel')}</button>{/if}
          </div>
        </Section>
      </form>
    {:else if status.enabled}
      <form class="narrow" onsubmit={(e) => { e.preventDefault(); if (mode === 'backup' && status?.hasBackupCodes) replacing = true; else void submitCode(); }}>
        <Section title={t('twofa.app')}>
          <p>{t('twofa.active')}</p>
          {#if mode === null}
            <div class="row">
              <button type="button" disabled={boot.readOnly} onclick={() => show('backup')}>{t('twofa.generateBackupCodes')}</button>
              <button type="button" disabled={boot.readOnly} onclick={() => show('deactivate')}>{t('twofa.disable')}</button>
            </div>
          {:else}
            <Field label={t('twofa.code')} help={t('twofa.description')} error={fieldError(error, 'code')}>
              <input bind:value={code} autocomplete="one-time-code" {@attach focus} />
            </Field>
            {#if formError(error, 'code')}<Alert tone="bad">{formError(error, 'code')}</Alert>{/if}
            <div class="row">
              <button type="submit" class="primary" disabled={busy}>{t(mode === 'deactivate' ? 'twofa.disable' : 'twofa.generateBackupCodes')}</button>
              <button type="button" onclick={() => show(null)}>{t('common.cancel')}</button>
            </div>
          {/if}
        </Section>
      </form>
    {/if}

    {#if codes}
      <Section title={t('twofa.backupCodes')} help={t('twofa.backupCodesHint')}>
        {#if codes.previous}<Alert tone="warn">{t('twofa.backupCodesReplaced', { time: timestampText(codes.previous) })}</Alert>{/if}
        <div>{#each codes.codes as c (c)}<div><code>{grouped(c)}</code></div>{/each}</div>
      </Section>
    {/if}
    {#if !mustActivate}<a href={url('/my/account')}>{t('account.title')}</a>{/if}
  {/if}
</Shell>
{#if replacing}
  <Modal title={t('twofa.generateBackupCodes')} confirmLabel={t('twofa.generateBackupCodes')} onclose={() => (replacing = false)} onconfirm={() => { replacing = false; void submitCode(); }}>
    <p>{t('twofa.backupCodesConfirm')}</p>
  </Modal>
{/if}
<Sudo bind:this={sudo} />

<style>
  p {
    margin: 0;
  }
</style>
