<script lang="ts">
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';
  import Tabs from '@tamacat/svelte-ui/Tabs.svelte';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import { flash } from '../app/flash.svelte.ts';
  import { route, type SettingsData } from '../app/settings-data.ts';
  import Shell from '../app/Shell.svelte';
  import SettingsBoards from './SettingsBoards.svelte';
  import SettingsCategories from './SettingsCategories.svelte';
  import SettingsInfo from './SettingsInfo.svelte';
  import SettingsIssues from './SettingsIssues.svelte';
  import SettingsMembers from './SettingsMembers.svelte';
  import SettingsVersions from './SettingsVersions.svelte';

  /** The project settings (Redmine: /projects/{identifier}/settings[/tab]). */
  const key = route.project;
  let data = $state.raw<SettingsData | null>(null);
  let selected = $state(route.tab);
  const active = $derived(data && (selected && data.tabs.includes(selected) ? selected : data.tabs[0]));

  async function load() {
    try {
      data = await api.get<SettingsData>(`/api/projects/${encodeURIComponent(key)}/settings`);
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load();

  function select(id: string) {
    selected = id;
    window.history.replaceState(null, '', url(`${projectPath(key)}/settings/${id}`));
  }
</script>

<Shell active="/projects" title={t('settings.title')} path={[
  { text: t('nav.projects'), href: '/projects' },
  { text: data?.project.name ?? key, href: projectPath(key) },
  { text: t('settings.title'), href: `${projectPath(key)}/settings` },
]}>
  {#if !data || !active}
    <Spinner />
  {:else}
    <div class="card">
      <Tabs tabs={data.tabs.map((id) => ({ id, label: t(`settings.tab.${id}`) }))} {active} onchange={select} />
      <div class="stack" role="tabpanel">
        {#if active === 'info'}{#key data}<SettingsInfo {data} onsaved={load} />{/key}
        {:else if active === 'members'}<SettingsMembers {data} onsaved={load} />
        {:else if active === 'issues'}{#key data}<SettingsIssues {data} onsaved={load} />{/key}
        {:else if active === 'versions'}<SettingsVersions project={key} />
        {:else if active === 'boards'}<SettingsBoards project={key} />
        {:else}<SettingsCategories project={key} />{/if}
      </div>
    </div>
  {/if}
</Shell>

<style>
  .card {
    padding: 8px 16px 16px;
  }
  .stack {
    margin-top: 12px;
  }
</style>
