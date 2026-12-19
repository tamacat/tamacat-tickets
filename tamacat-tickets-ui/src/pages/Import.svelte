<script lang="ts">
  import { boot, t } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import { title, type Kind } from '../app/import-data.ts';
  import Shell from '../app/Shell.svelte';
  import ImportResult from './ImportResult.svelte';
  import ImportWizard from './ImportWizard.svelte';

  /**
   * Redmine's imports pages (also /users/imports/new): /issues/imports/new, /projects/{id}/issues/imports/new,
   * /time_entries/imports/new[?project_id=], /imports/{id}.
   */
  const seg = window.location.pathname.substring(boot.contextPath.length).split('/').filter(Boolean).map(decodeURIComponent);
  const importId = seg[0] === 'imports' ? seg[1] : undefined;
  const project = seg[0] === 'projects' ? seg[1] : seg[0] === 'time_entries' ? new URLSearchParams(window.location.search).get('project_id') ?? undefined : undefined;
  let kind = $state<Kind>(seg[0] === 'time_entries' ? 'time_entries' : seg[0] === 'users' ? 'users' : 'issues');

  const list = $derived(`${project ? projectPath(project) : ''}/${kind}`);
</script>

<Shell active={kind === 'users' ? '/admin' : project || kind === 'time_entries' ? '/projects' : '/issues'} title={title(kind)} path={[
  ...(project ? [{ text: t('nav.projects'), href: '/projects' }, { text: project, href: projectPath(project) }] : []),
  { text: t(kind === 'issues' ? 'nav.issues' : kind === 'users' ? 'admin.users' : 'timelog.title'), href: list },
  { text: title(kind), href: '#' },
]}>
  {#if importId}<ImportResult id={importId} onkind={(k) => (kind = k)} />{:else}<ImportWizard {kind} {project} cancelPath={list} />{/if}
</Shell>
