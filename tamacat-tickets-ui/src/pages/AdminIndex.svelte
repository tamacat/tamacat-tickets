<script lang="ts">
  import { boot, t, url } from '../lib/boot';
  import AdminShell from '../app/AdminShell.svelte';

  /** Administration (Redmine: /admin). */
  const links = [
    ['/admin/projects', 'admin.projects'], ['/users', 'admin.users'], ['/groups', 'admin.groups'], ['/roles', 'admin.roles'],
    ['/trackers', 'admin.trackers'], ['/issue_statuses', 'admin.issueStatuses'], ['/workflows', 'admin.workflows'],
    ['/custom_fields', 'admin.customFields'], ['/enumerations', 'admin.enumerations'], ['/settings', 'admin.settings'],
    // LDAP authentication only when it is on (T-404)
    ...(boot.ldap ? [['/auth_sources', 'admin.authSources']] : []),
    ['/admin/audit', 'admin.audit.title'], ['/admin/info', 'admin.info.title'],
  ];
</script>

<AdminShell title={t('admin.title')} description="tamacat-tickets {boot.version}">
  <nav class="grid-3" aria-label={t('admin.title')}>{#each links as [href, key] (href)}<a class="card" href={url(href)}>{t(key)}</a>{/each}</nav>
  <p class="muted">{t('admin.notice')}</p>
</AdminShell>

<style>
  a {
    padding: 12px 16px;
    font-weight: 600;
    text-decoration: none;
  }
  a:hover {
    background: var(--surface-2);
  }
</style>
