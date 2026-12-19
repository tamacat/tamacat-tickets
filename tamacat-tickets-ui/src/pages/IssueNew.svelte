<script lang="ts">
  import { boot, t, url } from '../lib/boot';
  import { issuePath } from '../lib/issues';
  import { projectFromLocation, projectPath } from '../lib/projects';
  import IssueForm from '../app/IssueForm.svelte';
  import Shell from '../app/Shell.svelte';

  /** A new issue (Redmine: /projects/{identifier}/issues/new). */
  const identifier = projectFromLocation(boot.contextPath);
  const copyFrom = new URLSearchParams(window.location.search).get('copy_from') ?? undefined;
  const list = `${projectPath(identifier)}/issues`;
</script>

<Shell active="/projects" title={copyFrom ? t('issue.copy.title', { id: copyFrom }) : t('issue.new')} path={[
  { text: t('nav.projects'), href: '/projects' },
  { text: identifier, href: projectPath(identifier) },
  { text: t('nav.issues'), href: list },
  { text: t('issue.new'), href: `${list}/new` },
]}>
  <div class="card">
    <IssueForm project={identifier} {copyFrom} onsaved={(id) => (window.location.href = url(issuePath(id)))} oncancel={() => (window.location.href = url(list))} />
  </div>
</Shell>

<style>
  .card {
    padding: 16px;
  }
</style>
