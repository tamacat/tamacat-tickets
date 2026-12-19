<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Badge from '@tamacat/svelte-ui/Badge.svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import Pagination from '@tamacat/svelte-ui/Pagination.svelte';

  import { api } from '../lib/api';
  import { t } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { act } from '../app/admin.ts';
  import AdminShell from '../app/AdminShell.svelte';
  import ServerTable from '../app/ServerTable.svelte';

  /** The audit log (T-307): administration changes and authentication events, newest first. */
  interface Entry {
    id: number;
    occurredAt: string;
    login: string | null;
    remoteIp: string | null;
    category: string;
    action: string;
    targetType: string | null;
    targetId: string | null;
    result: string;
    detail: string | null;
  }

  const PAGE = 50;
  let filter = $state({ login: '', action: '', category: '', result: '', from: '', to: '' });
  /** the filter of the rows shown: the pages are its pages */
  let used = { ...$state.snapshot(filter) };
  let page = $state(0);
  let data = $state.raw<{ persistent: boolean; total: number; entries: Entry[] }>();

  /** The start of a day (YYYY-MM-DD) in the browser's zone, as an instant; the day after for the end. */
  function dayStart(day: string, next = false): string {
    if (!day) return '';
    const [y, m, d] = day.split('-').map(Number);
    return new Date(y, m - 1, d + (next ? 1 : 0)).toISOString();
  }

  const load = (p: number) => act(async () => {
    const q = new URLSearchParams({ ...used, from: dayStart(used.from), to: dayStart(used.to, true), offset: String(p * PAGE), limit: String(PAGE) });
    data = await api.get(`/api/admin/audit?${q}`);
    page = p;
  });
  void load(0);

  function search(e: SubmitEvent) {
    e.preventDefault();
    used = $state.snapshot(filter);
    void load(0);
  }
</script>

{#snippet code(text: string | null)}{#if text}<code class="small">{text}</code>{/if}{/snippet}
{#snippet actionCell(e: Entry)}{@render code(e.action)}{/snippet}
{#snippet detailCell(e: Entry)}{@render code(e.detail)}{/snippet}
{#snippet resultCell(e: Entry)}<Badge tone={e.result === 'SUCCESS' ? 'ok' : e.result === 'DENIED' ? 'muted' : 'bad'}>{t(`admin.audit.result.${e.result}`)}</Badge>{/snippet}

<AdminShell title={t('admin.audit.title')} description={t('admin.audit.description')} path={[{ text: t('admin.audit.title'), href: '/admin/audit' }]}>
  {#if data && !data.persistent}<Alert tone="warn">{t('admin.audit.memory')}</Alert>{/if}
  <div class="card ttkt-list">
    <form class="ttkt-pad" onsubmit={search}>
      <div class="row">
        <Field label={t('admin.audit.login')}><input size="14" bind:value={filter.login} /></Field>
        <Field label={t('admin.audit.action')}><input size="14" bind:value={filter.action} /></Field>
        <Field label={t('admin.audit.category')}><select bind:value={filter.category}><option value="">{t('admin.audit.any')}</option>{#each ['auth', 'admin'] as c (c)}<option value={c}>{t(`admin.audit.category.${c}`)}</option>{/each}</select></Field>
        <Field label={t('admin.audit.result')}><select bind:value={filter.result}><option value="">{t('admin.audit.any')}</option>{#each ['SUCCESS', 'FAILURE', 'DENIED'] as r (r)}<option value={r}>{t(`admin.audit.result.${r}`)}</option>{/each}</select></Field>
        <Field label={t('admin.audit.from')}><input type="date" bind:value={filter.from} /></Field>
        <Field label={t('admin.audit.to')}><input type="date" bind:value={filter.to} /></Field>
        <button type="submit"><Icon name="search" />{t('admin.audit.search')}</button>
      </div>
    </form>
    {#if data}<div class="row pages"><Pagination {page} pageSize={PAGE} total={data.total} onchange={(p) => void load(p)} /></div>{/if}
    <ServerTable rows={data?.entries ?? []} empty={t(data ? 'admin.audit.none' : 'common.loading')} columns={[
      { id: 'time', header: t('admin.audit.time'), text: (e) => formatTime(e.occurredAt), nowrap: true },
      { id: 'login', header: t('admin.audit.login'), text: (e) => e.login ?? '' },
      { id: 'ip', header: t('admin.audit.ip'), text: (e) => e.remoteIp ?? '', nowrap: true },
      { id: 'category', header: t('admin.audit.category'), text: (e) => t(`admin.audit.category.${e.category}`), nowrap: true },
      { id: 'action', header: t('admin.audit.action'), cell: actionCell, nowrap: true },
      { id: 'target', header: t('admin.audit.target'), text: (e) => [e.targetType, e.targetId].filter(Boolean).join(' #') },
      { id: 'result', header: t('admin.audit.result'), cell: resultCell },
      { id: 'detail', header: t('admin.audit.detail'), cell: detailCell },
    ]} />
  </div>
</AdminShell>

<style>
  form .row {
    align-items: flex-end;
  }
  .pages {
    justify-content: flex-end;
    padding: 0 10px 6px;
  }
</style>
