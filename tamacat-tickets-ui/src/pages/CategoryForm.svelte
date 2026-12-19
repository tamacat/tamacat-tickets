<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText, fieldError } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import { flash } from '../app/flash.svelte.ts';
  import { focus, formError } from '../app/form.ts';
  import type { Option } from '../app/project-form.ts';
  import { route, type Category, type ProjectRef } from '../app/settings-data.ts';
  import Shell from '../app/Shell.svelte';

  /** A new or changed issue category. */
  const id = route.id;
  let data = $state.raw<{ category?: Category; project: ProjectRef; assignable: Option[] } | null>(null);
  let name = $state('');
  let assignee = $state('');
  let error = $state.raw<unknown>(null);
  let saving = $state(false);
  const title = t(id ? 'category.edit' : 'category.new');
  const settings = $derived(`${projectPath(data?.project.identifier ?? route.project)}/settings`);

  api.get<NonNullable<typeof data>>(id ? `/api/issue_categories/${id}` : `/api/issue_categories?project=${encodeURIComponent(route.project)}`).then((d) => {
    if (d.category) {
      name = d.category.name;
      assignee = d.category.assignedTo ? String(d.category.assignedTo.id) : '';
    }
    data = d;
  }, (e) => flash('bad', errorText(e)));

  async function save(ev: SubmitEvent) {
    ev.preventDefault();
    if (saving) return;
    saving = true;
    error = null;
    const issue_category = { name, assigned_to_id: assignee };
    try {
      await (id ? api.put(`/api/issue_categories/${id}`, { issue_category }) : api.post('/api/issue_categories', { project: route.project, issue_category }));
      window.location.href = url(`${settings}/categories`);
    } catch (e) {
      error = e;
      saving = false;
    }
  }
</script>

<Shell active="/projects" {title} path={[
  { text: t('nav.projects'), href: '/projects' },
  ...(data ? [{ text: data.project.name, href: projectPath(data.project.identifier) }, { text: t('settings.title'), href: settings }] : []),
  { text: title, href: '#' },
]}>
  {#if !data}
    <Spinner />
  {:else}
    <form class="card stack narrow" novalidate onsubmit={save}>
      <Field label="{t('field.name')} *" error={fieldError(error, 'name')}><input bind:value={name} {@attach focus} /></Field>
      <Field label={t('field.assignedTo')}><select bind:value={assignee}><option value="">-</option>{#each data.assignable as u (u.id)}<option value={String(u.id)}>{u.name}</option>{/each}</select></Field>
      {#if formError(error, 'name')}<Alert tone="bad">{formError(error, 'name')}</Alert>{/if}
      <div class="row">
        <button type="submit" class="primary" disabled={saving}>{t(id ? 'common.save' : 'timelog.create')}</button>
        <a class="button" href={url(`${settings}/categories`)}>{t('common.cancel')}</a>
      </div>
    </form>
  {/if}
</Shell>

<style>
  form {
    padding: 16px;
  }
</style>
