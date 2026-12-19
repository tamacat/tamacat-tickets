<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, ApiError, errorText } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { flash } from '../app/flash.svelte.ts';
  import Shell from '../app/Shell.svelte';
  import Sudo from '../app/Sudo.svelte';
  import AccountPasskeys from './AccountPasskeys.svelte';

  /** My account (Redmine: /my/account): names, mail, language, preferences and the API key. */
  interface Account {
    login: string;
    firstname: string;
    lastname: string;
    mail: string;
    language: string;
    mailNotification: string;
    hideMail: boolean;
    timeZone: string;
    commentsSorting: string;
    noSelfNotified: boolean;
    autoWatchOn: string[];
    hasApiKey: boolean;
    timeZones: string[];
    mailNotifications: string[];
    autoWatchOptions: string[];
    createdOn: string | null;
    lastLoginOn: string | null;
  }

  let a = $state<Account | null>(null);
  let twofa = $state.raw<{ enabled: boolean; active: boolean } | null>(null);
  let errors = $state.raw<Record<string, string>>({});
  let saving = $state(false);
  let apiKey = $state<string | null>(null);
  let sudo = $state<Sudo>();

  async function load() {
    try {
      a = await api.get<Account>('/api/my/account');
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load();
  api.get<{ enabled: boolean; active: boolean }>('/api/my/twofa').then((s) => (twofa = s), () => {});

  const err = (f: string) => (errors[f] ? t(errors[f]) : undefined);

  async function save(ev: SubmitEvent) {
    ev.preventDefault();
    if (saving || !a) return;
    const v = $state.snapshot(a);
    saving = true;
    errors = {};
    try {
      await sudo?.run(async (password) => {
        await api.put('/api/my/account', {
          password: password ?? null,
          user: { firstname: v.firstname, lastname: v.lastname, mail: v.mail, language: v.language, mail_notification: v.mailNotification },
          pref: {
            hide_mail: v.hideMail ? '1' : '0',
            time_zone: v.timeZone,
            comments_sorting: v.commentsSorting,
            no_self_notified: v.noSelfNotified ? '1' : '0',
            auto_watch_on: v.autoWatchOn,
          },
        });
        if (v.language !== boot.locale && (v.language === 'en' || v.language === 'ja')) {
          window.location.reload();
          return;
        }
        flash('ok', t('account.saved'));
        await load();
      });
    } catch (e) {
      if (e instanceof ApiError && Object.keys(e.fields).length > 0) errors = e.fields;
      else flash('bad', errorText(e));
    }
    saving = false;
  }

  async function key(reset: boolean) {
    try {
      await sudo?.run(async (password) => {
        const r = await api.post<{ apiKey: string }>(reset ? '/api/my/api_key/reset' : '/api/my/api_key', { password: password ?? null });
        apiKey = r.apiKey;
        if (reset) flash('ok', t('account.apiKeyReset'));
        if (a) a.hasApiKey = true;
      });
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
</script>

<Shell active="/" title={t('account.title')} path={[{ text: t('account.title'), href: '/my/account' }]}>
  {#snippet description()}{a?.login}{/snippet}
  {#if !a}
    <Spinner />
  {:else}
    <form class="stack" onsubmit={save}>
      <Section title={t('account.information')}>
        <div class="grid-2">
          <Field label={t('account.firstname')} error={err('firstname')}><input bind:value={a.firstname} autocomplete="given-name" /></Field>
          <Field label={t('account.lastname')} error={err('lastname')}><input bind:value={a.lastname} autocomplete="family-name" /></Field>
          <Field label={t('account.mail')} error={err('mail')}><input type="email" bind:value={a.mail} autocomplete="email" /></Field>
          <Field label={t('nav.language')}>
            <select bind:value={a.language}><option value="">{t('account.languageDefault')}</option><option value="en">English</option><option value="ja">日本語</option></select>
          </Field>
          <Field label={t('account.mailNotification')} error={err('mail_notification')}>
            <select bind:value={a.mailNotification}>{#each a.mailNotifications as n (n)}<option value={n}>{t(`account.mail.${n}`)}</option>{/each}</select>
          </Field>
        </div>
        <dl class="facts">
          <div><dt>{t('account.createdOn')}</dt><dd>{formatTime(a.createdOn) || '-'}</dd></div>
          <div><dt>{t('account.lastLoginOn')}</dt><dd>{formatTime(a.lastLoginOn) || '-'}</dd></div>
        </dl>
      </Section>
      <Section title={t('account.preferences')}>
        <div class="grid-2">
          <Field label={t('account.timeZone')}>
            <select bind:value={a.timeZone}><option value="">{t('account.timeZoneDefault')}</option>{#each a.timeZones as z (z)}<option value={z}>{z}</option>{/each}</select>
          </Field>
          <Field label={t('account.commentsSorting')}>
            <select bind:value={a.commentsSorting}><option value="asc">{t('account.sortAsc')}</option><option value="desc">{t('account.sortDesc')}</option></select>
          </Field>
        </div>
        <label class="check"><input type="checkbox" bind:checked={a.hideMail} />{t('account.hideMail')}</label>
        <label class="check"><input type="checkbox" bind:checked={a.noSelfNotified} />{t('account.noSelfNotified')}</label>
        <Field label={t('account.autoWatchOn')} group>
          {#each a.autoWatchOptions as o (o)}<label class="check"><input type="checkbox" bind:group={a.autoWatchOn} value={o} />{t(`account.autoWatch.${o}`)}</label>{/each}
        </Field>
      </Section>
      <div class="row"><button type="submit" class="primary" disabled={saving || boot.readOnly}>{t('common.save')}</button></div>
    </form>

    <Section title={t('account.security')}>
      <div class="row">
        <a class="button" href={url('/my/password')}>{t('password.title')}</a>
        {#if twofa?.enabled}<a class="button" href={url('/my/twofa')}>{t('twofa.title')}: {t(twofa.active ? 'twofa.active' : 'twofa.notActive')}</a>{/if}
      </div>
      <Field label={t('account.apiKey')} group>
        {#if apiKey}<code>{apiKey}</code>{/if}
        <div class="row">
          <button type="button" disabled={boot.readOnly && !a.hasApiKey} onclick={() => void key(false)}>{t('account.apiKeyShow')}</button>
          <button type="button" disabled={boot.readOnly} onclick={() => void key(true)}>{t('account.apiKeyReset')}</button>
        </div>
      </Field>
      <AccountPasskeys run={(r) => sudo!.run(r)} />
    </Section>
  {/if}
</Shell>
<Sudo bind:this={sudo} />
