<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, ApiError, errorText, fieldError } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import CustomFields, { type CustomField } from '../app/CustomFields.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import { focus } from '../app/form.ts';
  import Shell from '../app/Shell.svelte';
  import { crumbs, route, type ProjectRef, type VersionData } from '../app/version-data.ts';

  /** A new or changed version. */
  interface FormData {
    project: ProjectRef;
    version?: VersionData;
    sharings: string[];
    customFields: CustomField[];
    values: Record<string, string | null>;
    wikiEnabled: boolean;
  }

  const id = route.id;
  const title = t(id ? 'version.edit' : 'version.new');
  let data = $state.raw<FormData | null>(null);
  let f = $state({ name: '', description: '', status: 'open', wikiPage: '', date: '', sharing: 'none', isDefault: false });
  let custom = $state.raw<Record<string, string>>({});
  let error = $state.raw<unknown>(null);
  let saving = $state(false);
  const back = $derived(url(id ? `/versions/${id}` : `${projectPath(data?.project.identifier ?? route.project)}/roadmap`));

  api.get<FormData>(`/api/versions/form?${id ? `id=${id}` : `project=${encodeURIComponent(route.project)}`}`).then((d) => {
    const v = d.version;
    if (v) f = { ...f, name: v.name, description: v.description ?? '', status: v.status, wikiPage: v.wikiPageTitle ?? '', date: v.effectiveDate ?? '', sharing: v.sharing };
    custom = Object.fromEntries(Object.entries(d.values).map(([k, x]) => [k, x ?? '']));
    data = d;
  }, (e) => flash('bad', errorText(e)));

  async function save(ev: SubmitEvent) {
    ev.preventDefault();
    if (saving || !data) return;
    saving = true;
    error = null;
    const version: Record<string, unknown> = { name: f.name, description: f.description, effective_date: f.date, sharing: f.sharing };
    if (data.wikiEnabled) version.wiki_page_title = f.wikiPage;
    if (id) version.status = f.status;
    else if (f.isDefault) version.default_project_version = '1';
    if (data.customFields.length > 0) version.custom_field_values = custom;
    try {
      await (id ? api.put(`/api/versions/${id}`, { version }) : api.post('/api/versions', { project: route.project, version }));
      window.location.href = back;
    } catch (e) {
      error = e;
      saving = false;
    }
  }
</script>

<Shell active="/projects" {title} path={crumbs(data?.project, [{ text: title, href: '#' }])}>
  {#if !data}
    <Spinner />
  {:else}
    <form class="card stack narrow" novalidate onsubmit={save}>
      <Field label="{t('version.name')} *" error={fieldError(error, 'name')}><input bind:value={f.name} {@attach focus} /></Field>
      <Field label={t('field.description')} error={fieldError(error, 'description')}><input bind:value={f.description} /></Field>
      {#if id}
        <Field label={t('field.status')} error={fieldError(error, 'status')}><select bind:value={f.status}>{#each ['open', 'locked', 'closed'] as s (s)}<option value={s}>{t(`version.status.${s}`)}</option>{/each}</select></Field>
      {/if}
      <Field label={t('version.wikiPage')} error={fieldError(error, 'wiki_page_title')}><input bind:value={f.wikiPage} disabled={!data.wikiEnabled} /></Field>
      <Field label={t('version.effectiveDate')} error={fieldError(error, 'effective_date')}><input type="date" bind:value={f.date} /></Field>
      <Field label={t('version.sharing')} error={fieldError(error, 'sharing')}><select bind:value={f.sharing}>{#each data.sharings as s (s)}<option value={s}>{t(`version.sharing.${s}`)}</option>{/each}</select></Field>
      {#if !id}<label class="check"><input type="checkbox" bind:checked={f.isDefault} />{t('version.defaultVersion')}</label>{/if}
      <CustomFields fields={data.customFields} values={custom} {error} onchange={(v) => (custom = v)} />
      {#if error}<Alert tone="bad">{error instanceof ApiError && Object.keys(error.fields).length > 0 ? t('timelog.invalid') : errorText(error)}</Alert>{/if}
      <div class="row">
        <button type="submit" class="primary" disabled={saving}>{t(id ? 'common.save' : 'timelog.create')}</button>
        <a class="button" href={back}>{t('common.cancel')}</a>
      </div>
    </form>
  {/if}
</Shell>

<style>
  form {
    padding: 16px;
  }
</style>
