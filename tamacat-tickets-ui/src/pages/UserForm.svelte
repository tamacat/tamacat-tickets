<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';

  import { api } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { act, flag, id, label, listOf, writable, type Group, type Named } from '../app/admin.ts';
  import AdminForm from '../app/AdminForm.svelte';
  import { ask } from '../app/ask.svelte.ts';
  import Checks from '../app/Checks.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import LdapLogin from '../app/LdapLogin.svelte';
  import { saved, Saving } from '../app/saving.svelte.ts';
  import Sudo from '../app/Sudo.svelte';
  import { USER_STATUS, type User } from '../app/user-data.ts';

  /** New / edit user. */
  interface Pref {
    hideMail: boolean;
    timeZone: string;
    commentsSorting: string;
    noSelfNotified: boolean;
    autoWatchOn: string[];
  }

  interface FormData {
    user?: User;
    pref?: Pref;
    groups: Group[];
    mailNotifications: string[];
    timeZones: string[];
    autoWatchOptions: string[];
    passwordMinLength: number;
    twofaEnabled?: boolean;
    /** T-403: the user's passkeys (0 when passkeys are off) */
    passkeys?: number;
    passkeysEnabled?: boolean;
    /** T-404: the LDAP sources */
    authSources?: Named[];
    defaults?: { language: string; mailNotification: string };
  }

  let d = $state.raw<FormData>();
  let u = $state<User>({
    id: 0, login: '', firstname: '', lastname: '', mail: '', admin: false, status: 1, language: '', mailNotification: 'only_my_events',
    mustChangePasswd: false, createdOn: null, lastLoginOn: null, twofaActive: false, groupIds: [], authSourceId: null,
  });
  let pref = $state<Pref | null>(null);
  let password = $state('');
  let confirmation = $state('');
  let generate = $state(false);
  const saving = new Saving();
  const err = saving.err;
  let sudo: Sudo;
  const self = $derived(u.id === boot.user?.id);
  const sources = $derived(d?.authSources ?? []);

  void act(async () => {
    const r = await api.get<FormData>(`/api/admin/users/${id ?? 'new'}`);
    Object.assign(u, r.defaults, r.user);
    u.authSourceId ??= null;
    pref = r.pref ?? null;
    d = r;
  });

  const save = () => saving.run(() => sudo.run(async (confirmed) => {
    const user: Record<string, unknown> = {
      login: u.login, firstname: u.firstname, lastname: u.lastname, mail: u.mail ?? '', language: u.language, admin: flag(u.admin),
      mail_notification: u.mailNotification, must_change_passwd: flag(u.mustChangePasswd), group_ids: listOf(u.groupIds),
    };
    if (sources.length > 0) user.auth_source_id = u.authSourceId === null ? '' : String(u.authSourceId);
    // a user of an LDAP source has no password here (T-404)
    if (u.authSourceId === null) {
      if (generate) user.generate_password = '1';
      else if (password !== '' || id === null) Object.assign(user, { password, password_confirmation: confirmation });
    }
    const body: Record<string, unknown> = { password: confirmed ?? null, user };
    if (pref) {
      body.pref = {
        hide_mail: flag(pref.hideMail), time_zone: pref.timeZone, comments_sorting: pref.commentsSorting,
        no_self_notified: flag(pref.noSelfNotified), auto_watch_on: listOf(pref.autoWatchOn),
      };
    }
    await (id === null ? api.post('/api/admin/users', body) : api.put(`/api/admin/users/${id}`, body));
    saved('/users');
  }));

  const disableTwofa = () => ask({ title: t('twofa.disable'), text: t('twofa.adminDisableConfirm'), label: t('twofa.disable'), run: () => act(async () => {
    await api.post(`/api/admin/users/${id}/twofa/deactivate`);
    u.twofaActive = false;
    flash('ok', t('twofa.deactivated'));
  }) });

  const deletePasskeys = () => ask({ title: t('passkey.adminDelete'), text: t('passkey.adminDeleteConfirm'), run: () => act(() => sudo.run(async (confirmed) => {
    await api.post(`/api/admin/users/${id}/passkeys/delete`, { password: confirmed ?? null });
    d = { ...d!, passkeys: 0 };
    flash('ok', t('passkey.adminDeleted'));
  })) });
</script>

<AdminForm crumb={{ text: t('admin.users'), href: '/users' }} title={id === null ? t('admin.userNew') : u.login} description={id !== null && d ? t(`admin.userStatus.${USER_STATUS[u.status]}`) : undefined}
  {saving} ready={!!d} onsave={save}>
  {#if d}
    <div class="grid-2">
      <div class="stack">
        <Section title={t('account.information')}>
          <Field label={label('login')} error={err('login')} group={id === null && sources.length > 0}>
            {#if id === null && sources.length > 0}<LdapLogin bind:value={u.login} onfound={(f) => Object.assign(u, f)} />
            {:else}<input autocomplete="off" bind:value={u.login} />{/if}
          </Field>
          <Field label={label('firstname')} error={err('firstname')}><input bind:value={u.firstname} /></Field>
          <Field label={label('lastname')} error={err('lastname')}><input bind:value={u.lastname} /></Field>
          <Field label={label('mail')} error={err('mail', 'email_address.address')}><input type="email" bind:value={u.mail} /></Field>
          <Field label={t('nav.language')}><select bind:value={u.language}><option value="">{t('account.languageDefault')}</option><option value="en">English</option><option value="ja">日本語</option></select></Field>
          <label class="check"><input type="checkbox" bind:checked={u.admin} disabled={self} />{label('admin')}</label>
        </Section>
        <Section title={t('admin.authentication')}>
          {#if sources.length > 0}
            <Field label={label('auth_source')} error={err('auth_source_id')}><select bind:value={u.authSourceId}><option value={null}>{t('admin.authSource.internal')}</option>{#each sources as a (a.id)}<option value={a.id}>{a.name}</option>{/each}</select></Field>
          {/if}
          {#if u.authSourceId === null}
            <label class="check"><input type="checkbox" bind:checked={generate} />{label('generate_password')}</label>
            <Field label={label('password')} help={t('admin.passwordHint', { count: d.passwordMinLength })} error={err('password')}><input type="password" autocomplete="new-password" disabled={generate} bind:value={password} /></Field>
            <Field label={label('password_confirmation')} error={err('password_confirmation')}><input type="password" autocomplete="new-password" disabled={generate} bind:value={confirmation} /></Field>
            <label class="check"><input type="checkbox" bind:checked={u.mustChangePasswd} />{label('must_change_passwd')}</label>
          {/if}
          {#if id !== null && d.twofaEnabled}
            <Field label={t('admin.setting.twofa')} group>
              <div class="row">
                {t(u.twofaActive ? 'twofa.active' : 'twofa.notActive')}
                {#if u.twofaActive}
                  {#if self}<a class="button" href={url('/my/twofa')}>{t('twofa.disable')}</a>
                  {:else}<button type="button" disabled={!writable} onclick={disableTwofa}>{t('twofa.disable')}</button>{/if}
                {/if}
              </div>
            </Field>
          {/if}
          {#if id !== null && d.passkeysEnabled}
            <Field label={t('passkey.title')} group>
              <div class="row">{t('passkey.count', { count: d.passkeys ?? 0 })}{#if (d.passkeys ?? 0) > 0 && !self}<button type="button" disabled={!writable} onclick={deletePasskeys}>{t('passkey.adminDelete')}</button>{/if}</div>
            </Field>
          {/if}
        </Section>
      </div>
      <div class="stack">
        <Section title={t('admin.groups')}><Checks items={d.groups} bind:value={u.groupIds} /></Section>
        <Section title={t('account.mailNotification')}>
          <Field label={t('account.mailNotification')} error={err('mail_notification')}><select bind:value={u.mailNotification}>{#each d.mailNotifications as n (n)}<option value={n}>{t(`account.mail.${n}`)}</option>{/each}</select></Field>
        </Section>
        {#if pref}
          <Section title={t('account.preferences')}>
            <label class="check"><input type="checkbox" bind:checked={pref.hideMail} />{t('account.hideMail')}</label>
            <Field label={t('account.timeZone')}><select bind:value={pref.timeZone}><option value="">{t('account.timeZoneDefault')}</option>{#each d.timeZones as z (z)}<option value={z}>{z}</option>{/each}</select></Field>
            <Field label={t('account.commentsSorting')}><select bind:value={pref.commentsSorting}><option value="asc">{t('account.sortAsc')}</option><option value="desc">{t('account.sortDesc')}</option></select></Field>
            <label class="check"><input type="checkbox" bind:checked={pref.noSelfNotified} />{t('account.noSelfNotified')}</label>
            <Field label={t('account.autoWatchOn')} group><Checks items={d.autoWatchOptions.map((o) => ({ id: o, name: t(`account.autoWatch.${o}`) }))} bind:value={pref.autoWatchOn} /></Field>
          </Section>
        {/if}
      </div>
    </div>
  {/if}
</AdminForm>
<Sudo bind:this={sudo} onerror={saving.fail} />
