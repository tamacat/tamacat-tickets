<script lang="ts">
  import { t, url } from '../lib/boot';
  import { issuePath } from '../lib/issues';
  import type { IssueItem, ProjectRef } from './version-data.ts';

  /** The issues of a version. */
  let { issues, current }: { issues: IssueItem[]; current: ProjectRef } = $props();
</script>

<div>
  <h3>{t('roadmap.relatedIssues')}</h3>
  {#each issues as i (i.id)}
    <div><a href={url(issuePath(i.id))} class:ttkt-issue-closed={i.closed}>{i.project.id !== current.id ? `${i.project.name} - ` : ''}{i.tracker} #{i.id}</a>: {i.subject}{#if i.assignedTo}{' '}<span class="muted small">({i.assignedTo.name})</span>{/if}</div>
  {/each}
</div>
