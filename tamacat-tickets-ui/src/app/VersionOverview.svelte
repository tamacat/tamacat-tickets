<script lang="ts">
  import { t, url } from '../lib/boot';
  import { dateText } from '../lib/dates';
  import { projectPath } from '../lib/projects';
  import { daysBetween, parse, today } from './days.ts';
  import type { Item } from './version-data.ts';
  import WikiText from './WikiText.svelte';

  /** The overview of a version (versions/_overview). */
  let { item }: { item: Item } = $props();

  const v = $derived(item.version);
  const p = $derived(item.progress);
  /** days to the date (negative: late) */
  const days = $derived(v.effectiveDate ? daysBetween(parse(today()), parse(v.effectiveDate)) : 0);
  const pct = (x: number) => Math.trunc(x); // Ruby's "%i"

  /** The project's issue list filtered on the version (version_filtered_issues_path). */
  function issues(status: string): string {
    const q = new URLSearchParams({ set_filter: '1', fixed_version_id: String(v.id), status_id: status });
    return url(v.sharing === 'system' || v.sharing === 'tree' ? `/issues?${q}` : `${projectPath(item.project.identifier)}/issues?${q}`);
  }
</script>

{#snippet count(n: number, status: string, text: string)}{#if n > 0}<a href={issues(status)}>{text}</a>{:else}{text}{/if}{/snippet}

{#if v.effectiveDate}
  <div>{#if item.completed}{dateText(v.effectiveDate)}{:else}<strong>{days < 0 ? t('roadmap.late', { days: -days }) : days === 0 ? t('roadmap.dueToday') : t('roadmap.dueIn', { days })}</strong> ({dateText(v.effectiveDate)}){/if}</div>
{/if}
{#if v.description}<div>{v.description}</div>{/if}
{#if item.customValues.length > 0}<dl class="facts">{#each item.customValues as c, i (i)}<div><dt>{c.name}</dt><dd>{c.value}</dd></div>{/each}</dl>{/if}
{#if p && p.total > 0}
  <div>
    <div class="row">
      <div class="ttkt-progress" role="img" aria-label="{t('roadmap.closedPercent', { percent: pct(p.closedPercent) })}, {t('roadmap.donePercent', { percent: pct(p.completedPercent) })}">
        <span class="closed" style:width="{p.closedPercent}%"></span><span class="done" style:width="{Math.max(0, p.completedPercent - p.closedPercent)}%"></span>
      </div>
      {pct(p.completedPercent)}%
    </div>
    <div>{@render count(p.total, '*', t('roadmap.issues', { count: p.total }))} ({@render count(p.closed, 'c', t('roadmap.closedIssues', { count: p.closed }))} — {@render count(p.open, 'o', t('roadmap.openIssues', { count: p.open }))})</div>
  </div>
{:else}<div class="muted">{t('roadmap.noIssues')}</div>{/if}
{#if item.wikiHtml}<WikiText html={item.wikiHtml} />{/if}
