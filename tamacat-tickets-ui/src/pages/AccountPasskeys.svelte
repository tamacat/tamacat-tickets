<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Modal from '@tamacat/svelte-ui/Modal.svelte';
  import SimpleTable from '@tamacat/svelte-ui/SimpleTable.svelte';
  import type { Column } from '@tamacat/svelte-ui/table';

  import { api, errorText } from '../lib/api';
  import { boot, t } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { createPasskey, passkeysSupported } from '../lib/webauthn';
  import { flash } from '../app/flash.svelte.ts';
  import { focus } from '../app/form.ts';
  import type { Request } from '../app/Sudo.svelte';

  /** Passkeys of the own account (T-403): list, add, rename, delete. */
  let { run }: { run: (request: Request) => Promise<void> } = $props();

  interface Passkey {
    id: number;
    name: string;
    synced: boolean;
    createdAt: string;
    lastUsedAt?: string;
  }

  let status = $state.raw<{ enabled: boolean; passkeys: Passkey[] } | null>(null);
  let naming = $state<{ id?: number; name: string } | null>(null);
  let deleting = $state.raw<Passkey | null>(null);

  const load = () => api.get<{ enabled: boolean; passkeys: Passkey[] }>('/api/my/passkeys').then((s) => (status = s), () => (status = null));
  void load();

  /** A default name: the browser and the platform the passkey was made on. */
  function defaultName(): string {
    const ua = navigator.userAgent;
    const find = (list: [RegExp, string][]) => list.find(([re]) => re.test(ua))?.[1] ?? '';
    const browser = find([[/Edg\//, 'Edge'], [/Firefox\//, 'Firefox'], [/Chrome\//, 'Chrome'], [/Safari\//, 'Safari']]);
    const os = find([[/Windows/, 'Windows'], [/iPhone|iPad/, 'iOS'], [/Mac OS/, 'macOS'], [/Android/, 'Android'], [/Linux/, 'Linux']]);
    return [browser, os].filter(Boolean).join(' / ') || 'Passkey';
  }

  async function attempt(what: () => Promise<unknown>) {
    try {
      await what();
    } catch (e) {
      flash('bad', errorText(e));
    }
  }

  async function save() {
    if (!naming) return;
    const { id, name } = naming;
    await attempt(() =>
      id !== undefined
        ? api.put(`/api/my/passkeys/${id}`, { name }).then(load)
        : run(async (password) => {
            const credential = await createPasskey(await api.post<unknown>('/api/my/passkeys/options', { password: password ?? null }));
            await api.post('/api/my/passkeys', { name, credential });
            flash('ok', t('passkey.added'));
            await load();
          }));
    naming = null;
  }

  async function remove() {
    const id = deleting?.id;
    deleting = null;
    await attempt(() => run(async (password) => {
      await api.del(`/api/my/passkeys/${id}`, { password: password ?? null });
      flash('ok', t('passkey.deleted'));
      await load();
    }));
  }

  const columns: Column<Passkey>[] = [
    { id: 'name', header: t('passkey.name'), text: (p) => p.name, rowHeader: true },
    { id: 'synced', header: t('passkey.synced'), text: (p) => t(p.synced ? 'common.yes' : 'common.no') },
    { id: 'created', header: t('passkey.createdAt'), text: (p) => formatTime(p.createdAt) },
    { id: 'used', header: t('passkey.lastUsedAt'), text: (p) => (p.lastUsedAt ? formatTime(p.lastUsedAt) : '-') },
    { id: 'actions', header: '', text: () => '', cell: commands },
  ];
</script>

{#snippet commands(p: Passkey)}
  <button type="button" class="ghost" onclick={() => (naming = { id: p.id, name: p.name })}>{t('passkey.rename')}</button>
  <button type="button" class="ghost" onclick={() => (deleting = p)}>{t('common.delete')}</button>
{/snippet}

{#if status?.enabled}
  <div class="row spread">
    <div>
      <h3>{t('passkey.title')}</h3>
      <span class="muted small">{t('passkey.description')}</span>
    </div>
    <button type="button" disabled={boot.readOnly || !passkeysSupported()} onclick={() => (naming = { name: defaultName() })}>{t('passkey.add')}</button>
  </div>
  <SimpleTable rows={status.passkeys} {columns}>{#snippet empty()}{t('passkey.none')}{/snippet}</SimpleTable>
{/if}
{#if naming}
  <Modal title={t(naming.id === undefined ? 'passkey.add' : 'passkey.rename')} confirmLabel={naming.id === undefined ? t('passkey.create') : undefined}
    canConfirm={naming.name.trim() !== ''} onclose={() => (naming = null)} onconfirm={save}>
    <Field label={t('passkey.name')} help={naming.id === undefined ? t('passkey.addHelp') : undefined}><input bind:value={naming.name} {@attach focus} /></Field>
  </Modal>
{:else if deleting}
  <Modal title={t('passkey.deleteTitle')} confirmLabel={t('common.delete')} danger onclose={() => (deleting = null)} onconfirm={remove}>
    <p>{t('passkey.deleteConfirm', { name: deleting.name })}</p>
  </Modal>
{/if}
