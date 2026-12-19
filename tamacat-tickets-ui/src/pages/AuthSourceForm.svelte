<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';

  import { api } from '../lib/api';
  import { t } from '../lib/boot';
  import { act, flag, id, label } from '../app/admin.ts';
  import AdminForm from '../app/AdminForm.svelte';
  import { saved, Saving } from '../app/saving.svelte.ts';
  import Sudo from '../app/Sudo.svelte';

  /** New / edit LDAP source. */
  const MODES = ['ldap', 'ldaps_verify_none', 'ldaps_verify_peer'];
  let a = $state({
    name: '', host: '', port: '389' as string | number, ldapMode: 'ldap', account: '', baseDn: '', attrLogin: '', attrFirstname: '', attrLastname: '',
    attrMail: '', ontheflyRegister: false, filter: '', timeout: '',
  });
  let password = $state('');
  let changePassword = $state(id === null);
  let ready = $state(id === null);
  const saving = new Saving();
  let sudo: Sudo;
  if (id !== null) {
    void act(async () => {
      a = { ...a, ...(await api.get<{ authSource: Partial<typeof a> }>(`/api/admin/auth_sources/${id}`)).authSource };
      ready = true;
    });
  }

  type Text = Exclude<keyof typeof a, 'ontheflyRegister'>;

  const save = () => saving.run(() => sudo.run(async (confirmed) => {
    const auth_source: Record<string, unknown> = {
      name: a.name, host: a.host, port: String(a.port), ldap_mode: a.ldapMode, account: a.account, base_dn: a.baseDn,
      attr_login: a.attrLogin, attr_firstname: a.attrFirstname, attr_lastname: a.attrLastname, attr_mail: a.attrMail,
      onthefly_register: flag(a.ontheflyRegister), filter: a.filter, timeout: a.timeout,
    };
    // the password only when changed (Redmine's form sends it only then)
    if (changePassword) auth_source.account_password = password;
    await (id === null ? api.post('/api/admin/auth_sources', { password: confirmed ?? null, auth_source }) : api.put(`/api/admin/auth_sources/${id}`, { password: confirmed ?? null, auth_source }));
    saved('/auth_sources');
  }));
</script>

{#snippet text(field: Text, name: string, help?: string)}<Field label={label(name)} {help} error={saving.err(name)}><input bind:value={a[field]} /></Field>{/snippet}

<AdminForm crumb={{ text: t('admin.authSources'), href: '/auth_sources' }} title={id === null ? t('admin.authSource.new') : a.name} {saving} {ready} onsave={save}>
  <div class="card ttkt-pad narrow">
    {@render text('name', 'name')}
    {@render text('host', 'host')}
    {@render text('port', 'port')}
    <Field label={label('ldap_mode')} help={t('admin.authSource.modeHint')}><select bind:value={a.ldapMode}>{#each MODES as m (m)}<option value={m}>{t(`admin.authSource.mode.${m}`)}</option>{/each}</select></Field>
    {@render text('account', 'account', t('admin.authSource.accountHint'))}
    {#if id !== null}<label class="check"><input type="checkbox" bind:checked={changePassword} />{t('admin.authSource.changePassword')}</label>{/if}
    <Field label={label('account_password')} error={saving.err('account_password')}><input type="password" autocomplete="new-password" disabled={!changePassword} bind:value={password} /></Field>
    {@render text('baseDn', 'base_dn')}
    {@render text('filter', 'filter', t('admin.authSource.filterHint'))}
    {@render text('timeout', 'timeout', t('admin.authSource.timeoutHint'))}
    <label class="check"><input type="checkbox" bind:checked={a.ontheflyRegister} />{label('onthefly_register')}</label>
  </div>
  <div class="narrow">
    <Section title={t('admin.authSource.attributes')}>
      {@render text('attrLogin', 'attr_login')}
      {@render text('attrFirstname', 'attr_firstname')}
      {@render text('attrLastname', 'attr_lastname')}
      {@render text('attrMail', 'attr_mail')}
    </Section>
  </div>
</AdminForm>
<Sudo bind:this={sudo} onerror={saving.fail} />
