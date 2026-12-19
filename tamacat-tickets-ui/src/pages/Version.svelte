<script lang="ts">
  import Badge from '@tamacat/svelte-ui/Badge.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import { ask } from '../app/ask.svelte.ts';
  import { flash } from '../app/flash.svelte.ts';
  import Shell from '../app/Shell.svelte';
  import { crumbs, route, type IssueItem, type Item } from '../app/version-data.ts';
  import VersionIssues from '../app/VersionIssues.svelte';
  import VersionOverview from '../app/VersionOverview.svelte';

  /** A version (Redmine: /versions/{id}). */
  interface DetailData extends Item {
    showTimeTracking: boolean;
    estimatedHours: number;
    estimatedRemainingHours: number;
    spentHours: number | null;
    statusByCriteria: string;
    statusByOptions: string[];
    statusBy: { id: number | null; name: string | null; total: number; open: number; closed: number }[] | null;
    canAddIssue: boolean;
    wikiEditable: boolean;
    deletable: boolean;
    issues: IssueItem[];
  }

  const CRITERIA_LABEL: Record<string, string> = {
    tracker: 'field.tracker',
    status: 'field.status',
    priority: 'field.priority',
    author: 'field.author',
    assigned_to: 'field.assignedTo',
    category: 'field.category',
  };

  let data = $state.raw<DetailData | null>(null);
  const v = $derived(data?.version);
  const base = $derived(projectPath(data?.project.identifier ?? ''));
  const hours = (h: number) => t('version.hours', { hours: h.toFixed(2) });

  async function load(criteria?: string) {
    try {
      data = await api.get<DetailData>(`/api/versions/${route.id}${criteria ? `?status_by=${encodeURIComponent(criteria)}` : ''}`);
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load();

  const remove = () => ask({
    title: `${t('common.delete')}: ${v!.name}`,
    text: t('version.confirmDelete'),
    run: async () => {
      await api.del(`/api/versions/${route.id}`);
      window.location.href = url(`${base}/roadmap`);
    },
  });

  function filtered(criteria: string, id: number | null): string {
    const p = new URLSearchParams({ set_filter: '1', status_id: '*', fixed_version_id: String(route.id) });
    p.set(`${criteria}_id`, id === null ? '!*' : String(id));
    return url(`${base}/issues?${p}`);
  }
</script>

<Shell active="/projects" title={v?.name ?? ''} path={crumbs(data?.project, v ? [{ text: v.name, href: '#' }] : [])}>
  {#snippet heading()}{#if v}<span class="row">{v.name}<Badge tone={v.status === 'open' ? 'info' : 'muted'}>{t(`version.status.${v.status}`)}</Badge></span>{/if}{/snippet}
  {#snippet actions()}
    {#if data && v}
      {#if data.canAddIssue}<a class="button" href={url(`${base}/issues/new?issue[fixed_version_id]=${v.id}`)}>{t('version.newIssue')}</a>{/if}
      {#if data.wikiEditable && v.wikiPageTitle}<a class="button" href={url(`${base}/wiki/${encodeURIComponent(v.wikiPageTitle)}/edit`)}>{t('version.editWikiPage', { title: v.wikiPageTitle })}</a>{/if}
      {#if data.manageable}
        <a class="button" href={url(`/versions/${v.id}/edit`)}>{t('common.edit')}</a>
        <button type="button" disabled={!data.deletable} onclick={remove}>{t('common.delete')}</button>
      {/if}
    {/if}
  {/snippet}
  {#if !data || !v}
    <Spinner />
  {:else}
    <div class="card"><VersionOverview item={data} /></div>
    <div class="columns">
      {#if data.showTimeTracking}
        <Section title={t('version.timeTracking')}>
          <dl class="facts">
            <div><dt>{t('version.estimatedHours')}</dt><dd>{hours(data.estimatedHours)}</dd></div>
            <div><dt>{t('version.remainingHours')}</dt><dd>{hours(data.estimatedRemainingHours)}</dd></div>
            {#if data.spentHours !== null}
              <div><dt>{t('version.spentTime')}</dt><dd><a href={url(`${base}/time_entries?f[]=issue.fixed_version_id&op[issue.fixed_version_id]==&v[issue.fixed_version_id][]=${v.id}`)}>{hours(data.spentHours)}</a></dd></div>
            {/if}
          </dl>
        </Section>
      {/if}
      {#if data.statusBy}
        <Section title={t('version.issuesBy')}>
          {#snippet actions()}
            <select aria-label={t('version.issuesBy')} value={data!.statusByCriteria} onchange={(e) => void load(e.currentTarget.value)}>{#each data!.statusByOptions as c (c)}<option value={c}>{t(CRITERIA_LABEL[c] ?? c)}</option>{/each}</select>
          {/snippet}
          <div class="by">
            {#each data.statusBy as s (s.id)}
              <a href={filtered(data.statusByCriteria, s.id)}>{s.id === null ? t('version.none') : s.name}</a>
              <div class="ttkt-progress"><span class="closed" style:width="{(s.closed / s.total) * 100}%"></span></div>
              <span>{s.closed}/{s.total}</span>
            {:else}<span class="muted">{t('roadmap.noData')}</span>{/each}
          </div>
        </Section>
      {/if}
    </div>
    {#if data.issues.length > 0}<div class="card"><VersionIssues issues={data.issues} current={data.project} /></div>{/if}
  {/if}
</Shell>

<style>
  .card {
    display: flex;
    flex-direction: column;
    gap: 10px;
    padding: 12px 16px;
  }
  .columns {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(360px, 100%), 1fr));
    gap: 12px;
    align-items: start;
  }
  .by {
    display: grid;
    grid-template-columns: minmax(0, 1fr) minmax(60px, 160px) auto;
    gap: 6px 12px;
    align-items: center;
  }
  .by .ttkt-progress {
    width: auto;
  }
</style>
