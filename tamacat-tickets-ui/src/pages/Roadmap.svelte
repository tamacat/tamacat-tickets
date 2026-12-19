<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';
  import Badge from '@tamacat/svelte-ui/Badge.svelte';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import { flash } from '../app/flash.svelte.ts';
  import Shell from '../app/Shell.svelte';
  import { crumbs, route, versionName, type Item, type ProjectRef, type VersionData } from '../app/version-data.ts';
  import VersionIssues from '../app/VersionIssues.svelte';
  import VersionOverview from '../app/VersionOverview.svelte';

  /** The roadmap (Redmine: /projects/{identifier}/roadmap). */
  interface RoadmapData {
    project: ProjectRef;
    trackers: { id: number; name: string }[];
    selectedTrackerIds: number[];
    withSubprojects: boolean;
    subprojectsOption: boolean;
    showCompleted: boolean;
    versions: Item[];
    completedVersions: { version: VersionData; project: ProjectRef }[];
    canManage: boolean;
  }

  const base = projectPath(route.project);
  let data = $state.raw<RoadmapData | null>(null);
  let trackers = $state<number[]>([]);
  let completed = $state(false);
  let withSub = $state(true);

  const query = new URLSearchParams(window.location.search);
  query.set('project', route.project);
  api.get<RoadmapData>(`/api/versions/roadmap?${query}`).then((d) => {
    trackers = d.selectedTrackerIds;
    completed = d.showCompleted;
    withSub = d.withSubprojects;
    data = d;
  }, (e) => flash('bad', errorText(e)));

  function apply(ev: SubmitEvent) {
    ev.preventDefault();
    const p = new URLSearchParams();
    p.append('tracker_ids[]', '');
    trackers.forEach((id) => p.append('tracker_ids[]', String(id)));
    if (completed) p.set('completed', '1');
    if (data?.subprojectsOption) p.set('with_subprojects', withSub ? '1' : '0');
    window.location.href = url(`${base}/roadmap?${p}`);
  }
</script>

<Shell active="/projects" title={t('roadmap.title')} path={crumbs(data?.project)}>
  {#snippet actions()}
    {#if data?.canManage}
      <a class="button" href={url(`${base}/settings/versions`)}>{t('settings.title')}</a>
      <a class="button primary" href={url(`${base}/versions/new`)}>{t('version.new')}</a>
    {/if}
  {/snippet}
  {#if !data}
    <Spinner />
  {:else}
    <div class="ttkt-side">
      <div class="stack">
        {#each data.versions as item (item.version.id)}
          <section class="card" id="version-{item.version.id}">
            <div class="row spread">
              <h2 class="row"><a href={url(`/versions/${item.version.id}`)}>{versionName(item.version, item.project, data.project)}</a><Badge tone={item.version.status === 'open' ? 'info' : 'muted'}>{t(`version.status.${item.version.status}`)}</Badge></h2>
              {#if item.manageable}<a class="button" href={url(`/versions/${item.version.id}/edit`)}>{t('common.edit')}</a>{/if}
            </div>
            <VersionOverview {item} />
            {#if item.issues && item.issues.length > 0}<VersionIssues issues={item.issues} current={data.project} />{/if}
          </section>
        {:else}<div class="muted">{t('roadmap.noData')}</div>{/each}
      </div>
      <Section title={t('roadmap.versions')}>
        {#each data.versions as item (item.version.id)}<a href="#version-{item.version.id}">{versionName(item.version, item.project, data.project)}</a>{/each}
        {#if data.completedVersions.length > 0}
          <details>
            <summary>{t('roadmap.completedVersions')}</summary>
            {#each data.completedVersions as c (c.version.id)}<div><a href={url(`/versions/${c.version.id}`)}>{versionName(c.version, c.project, data.project)}</a></div>{/each}
          </details>
        {/if}
        <form class="stack" onsubmit={apply}>
          <Field label={t('roadmap.trackers')} group>{#each data.trackers as x (x.id)}<label class="check"><input type="checkbox" bind:group={trackers} value={x.id} />{x.name}</label>{/each}</Field>
          <label class="check"><input type="checkbox" bind:checked={completed} />{t('roadmap.showCompleted')}</label>
          {#if data.subprojectsOption}<label class="check"><input type="checkbox" bind:checked={withSub} />{t('roadmap.subprojects')}</label>{/if}
          <div><button type="submit">{t('common.apply')}</button></div>
        </form>
      </Section>
    </div>
  {/if}
</Shell>

<style>
  .card {
    display: flex;
    flex-direction: column;
    gap: 10px;
    padding: 12px 16px;
  }
  summary {
    cursor: pointer;
  }
  form {
    margin-top: 8px;
  }
</style>
