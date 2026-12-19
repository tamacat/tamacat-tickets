<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';
  import Tabs from '@tamacat/svelte-ui/Tabs.svelte';

  import { api } from '../lib/api';
  import { boot, t } from '../lib/boot';
  import { act, listOf, writable } from '../app/admin.ts';
  import AdminShell from '../app/AdminShell.svelte';
  import Checks from '../app/Checks.svelte';
  import { param } from '../app/crumbs.ts';
  import ErrorSummary from '../app/ErrorSummary.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import { Saving } from '../app/saving.svelte.ts';
  import { TABS, type Kind } from '../app/setting-tabs.ts';
  import Sudo from '../app/Sudo.svelte';

  /** The application settings (Redmine: /settings), one tab at a time. */
  interface Data {
    catalog: { name: string }[];
    values: Record<string, unknown>;
    /** how notification mails are sent, and the queue (T-303) */
    mail?: { delivery: 'smtp' | 'log' | 'none'; queued: number; failed: number };
  }

  let d = $state.raw<Data>();
  let values = $state.raw<Record<string, unknown>>({});
  let tab = $state(param('tab') ?? 'general');
  let testing = $state(false);
  const saving = new Saving();
  let sudo: Sudo;
  const settings = $derived((TABS.find(([id]) => id === tab) ?? TABS[0])[1].filter(([name]) => d?.catalog.some((c) => c.name === name)));

  async function load() {
    const r = await api.get<Data>('/api/admin/settings');
    values = r.values;
    d = r;
  }
  void act(load);

  const settingLabel = (name: string) => boot.messages[`admin.setting.${name}`] ?? name;
  const choice = (name: string, v: string) => boot.messages[`admin.setting.${name}.${v}`] ?? (name === 'default_projects_modules' ? boot.messages[`module.${v}`] : undefined) ?? (v === '' ? t('admin.settingNone') : v);
  const text = (name: string) => (values[name] === null || values[name] === undefined ? '' : String(values[name]));
  const list = (name: string): string[] => (Array.isArray(values[name]) ? values[name].map(String) : []);
  const lines = (name: string) => (Array.isArray(values[name]) ? list(name).join('\n') : text(name));
  const set = (name: string, v: unknown) => (values = { ...values, [name]: v });

  function sent(name: string, kind: Kind): unknown {
    if (kind === 'lines') return listOf(lines(name).split('\n').map((x) => x.trim()).filter(Boolean));
    if (typeof kind === 'object' && 'multi' in kind) return listOf(list(name));
    return text(name);
  }

  const save = () => saving.run(() => sudo.run(async (password) => {
    const body = Object.fromEntries(settings.filter(([, kind]) => kind !== 'ro').map(([name, kind]) => [name, sent(name, kind)]));
    await api.put('/api/admin/settings', { password: password ?? null, settings: body });
    flash('ok', t('common.saved'));
    await load();
  }));

  /** AdminController#test_email: sent now, the delivery error shown as it is. */
  async function testEmail() {
    testing = true;
    await act(async () => {
      const r = await api.post<{ ok: boolean; to?: string; error?: string }>('/api/admin/test_email');
      if (r.ok) flash('ok', t('admin.mail.testSent', { to: r.to ?? '' }));
      else flash('bad', t('admin.mail.testFailed', { error: r.error ?? '' }));
    });
    testing = false;
  }
</script>

<AdminShell title={t('admin.settings')} path={[{ text: t('admin.settings'), href: '/settings' }]}>
  {#if !d}
    <Spinner />
  {:else}
    <ErrorSummary errors={saving.errors} />
    <form class="card" novalidate onsubmit={(e) => { e.preventDefault(); void save(); }}>
      <div class="tabs"><Tabs tabs={TABS.map(([id]) => ({ id, label: t(`admin.settingsTab.${id}`) }))} active={tab} onchange={(id) => { tab = id; saving.errors = {}; window.history.replaceState(null, '', `?tab=${id}`); }} /></div>
      <div class="ttkt-pad">
        {#if tab === 'notifications' && d.mail}
          {#if d.mail.delivery === 'none'}<Alert tone="warn">{t('admin.mail.deliveryNone')}</Alert>{:else if d.mail.delivery === 'log'}<Alert>{t('admin.mail.deliveryLog')}</Alert>{/if}
          <div class="muted">{t('admin.mail.queue', { queued: d.mail.queued, failed: d.mail.failed })}</div>
        {/if}
        {#each settings as [name, kind] (name)}
          {#if kind === 'b'}
            <label class="check"><input type="checkbox" checked={text(name) === '1' || values[name] === true} onchange={(e) => set(name, e.currentTarget.checked ? '1' : '0')} />{settingLabel(name)}</label>
          {:else if typeof kind === 'object' && 'multi' in kind}
            <Field label={settingLabel(name)} error={saving.err(name)} group><Checks columns items={kind.multi.map((x) => ({ id: x, name: choice(name, x) }))} bind:value={() => list(name), (v) => set(name, v)} /></Field>
          {:else}
            <Field label={settingLabel(name)} error={saving.err(name)} help={kind === 'ro' ? t('admin.settingReadOnly') : undefined}>
              {#if kind === 's'}<input value={text(name)} oninput={(e) => set(name, e.currentTarget.value)} />
              {:else if kind === 'n'}<input type="number" value={text(name)} oninput={(e) => set(name, e.currentTarget.value)} />
              {:else if kind === 't'}<textarea rows="5" value={text(name)} oninput={(e) => set(name, e.currentTarget.value)}></textarea>
              {:else if kind === 'lines'}<textarea rows="4" value={lines(name)} oninput={(e) => set(name, e.currentTarget.value)}></textarea>
              {:else if kind === 'ro'}<code>{JSON.stringify(values[name] ?? null)}</code>
              {:else if 'sel' in kind}
                <select value={text(name)} onchange={(e) => set(name, e.currentTarget.value)}>
                  {#each kind.sel as x (x)}<option value={x}>{choice(name, x)}</option>{/each}
                  {#if !kind.sel.includes(text(name))}<option value={text(name)}>{text(name)}</option>{/if}
                </select>
              {/if}
            </Field>
          {/if}
        {/each}
        <div class="row">
          <button type="submit" class="primary" disabled={saving.busy || !writable}>{t('common.save')}</button>
          {#if tab === 'notifications'}<button type="button" disabled={testing || d.mail?.delivery === 'none'} onclick={testEmail}>{t('admin.mail.testEmail')}</button>{/if}
        </div>
      </div>
    </form>
  {/if}
</AdminShell>
<Sudo bind:this={sudo} onerror={saving.fail} />

<style>
  .tabs {
    overflow-x: auto;
    white-space: nowrap;
  }
  .ttkt-pad {
    max-width: 800px;
  }
  code {
    overflow-wrap: anywhere;
  }
</style>
