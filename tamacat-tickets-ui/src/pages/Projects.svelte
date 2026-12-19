<script lang="ts">
  import Badge from '@tamacat/svelte-ui/Badge.svelte';
  import DataTable from '@tamacat/svelte-ui/DataTable.svelte';
  import type { Column } from '@tamacat/svelte-ui/table';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { excerpt, PROJECT_CLOSED, projectPath, type ProjectSummary } from '../lib/projects';
  import { flash } from '../app/flash.svelte.ts';
  import Shell from '../app/Shell.svelte';

  /** The projects the user may see, as a tree (Redmine: /projects). Active ones by default. */
  let rows = $state.raw<ProjectSummary[]>([]);
  let creatable = $state(false);
  let loading = $state(false);
  let closed = $state(false);

  async function load() {
    const asked = closed;
    loading = true;
    try {
      const r = await api.get<{ projects: ProjectSummary[]; creatable: boolean }>(`/api/projects${asked ? '?closed=1' : ''}`);
      if (asked !== closed) return; // switched again meanwhile
      rows = r.projects;
      creatable = r.creatable;
    } catch (e) {
      flash('bad', errorText(e));
    }
    loading = false;
  }
  void load();

  const columns: Column<ProjectSummary>[] = [
    { id: 'name', header: t('field.name'), text: (p) => p.name, cell: name, rowHeader: true, width: 320 },
    { id: 'identifier', header: t('field.identifier'), text: (p) => p.identifier, width: 180 },
    { id: 'description', header: t('field.description'), text: (p) => excerpt(p.description), width: 420 },
    { id: 'public', header: t('field.public'), text: (p) => t(p.isPublic ? 'common.yes' : 'common.no'), enumerated: true, width: 110 },
  ];
</script>

{#snippet name(p: ProjectSummary)}
  <!-- indentation shows the tree -->
  <span style:padding-left="{Math.min(p.depth ?? 0, 6) * 20}px"><a href={url(projectPath(p.identifier))}>{p.name}</a>
    {#if p.status === PROJECT_CLOSED}<Badge>{t('project.closed')}</Badge>{/if}</span>
{/snippet}

<Shell active="/projects" title={t('nav.projects')}>
  {#snippet actions()}
    <label class="check"><input type="checkbox" bind:checked={closed} onchange={() => void load()} />{t('projects.showClosed')}</label>
    {#if creatable}<a class="button primary" href={url('/projects/new')}>{t('project.new')}</a>{/if}
  {/snippet}
  <DataTable tableId="projects" {rows} {columns} {loading} key={(p) => String(p.id)} empty={t('projects.none')} />
</Shell>
