<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText, fieldError } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import { uploadAll } from '../app/attachments.ts';
  import type { ProjectRef } from '../app/crumbs.ts';
  import CustomFields from '../app/CustomFields.svelte';
  import { crumbs, route, type Doc, type DocField } from '../app/document-data.ts';
  import FileInput from '../app/FileInput.svelte';
  import { flash, flashNextPage } from '../app/flash.svelte.ts';
  import { focus } from '../app/form.ts';
  import FormEnd from '../app/FormEnd.svelte';
  import Shell from '../app/Shell.svelte';
  import TextEditor from '../app/TextEditor.svelte';

  /** A new or changed document. */
  interface FormData {
    project: ProjectRef;
    categories: { id: number; name: string; active: boolean }[];
    fields: DocField[];
    defaultCategoryId?: number | null;
    document?: Doc;
  }

  const { id, project } = route;
  const heading = t(id ? 'document.document' : 'document.new');
  const back = id ? `/documents/${id}` : `${projectPath(project)}/documents`;
  let data = $state.raw<FormData | null>(null);
  let category = $state('');
  let title = $state('');
  let description = $state('');
  let custom = $state.raw<Record<string, string>>({});
  let files = $state.raw<File[]>([]);
  let error = $state.raw<unknown>(null);
  let saving = $state(false);

  api.get<FormData>(id ? `/api/documents/${id}/edit` : `/api/documents/new?project=${encodeURIComponent(project)}`).then((d) => {
    category = String(d.document?.categoryId ?? d.defaultCategoryId ?? '');
    title = d.document?.title ?? '';
    description = d.document?.description ?? '';
    custom = Object.fromEntries(d.fields.map((f) => [String(f.id), f.value ?? '']));
    data = d;
  }, (e) => flash('bad', errorText(e)));

  async function save(ev: SubmitEvent) {
    ev.preventDefault();
    if (saving) return;
    saving = true;
    error = null;
    try {
      const document: Record<string, unknown> = { category_id: category, title, description, custom_field_values: custom };
      if (id) await api.put(`/api/documents/${id}`, { document });
      else await api.post(`/api/documents?project=${encodeURIComponent(project)}`, { document: { ...document, uploads: await uploadAll(files) } });
      flashNextPage(t(id ? 'common.updated' : 'common.created'));
      window.location.href = url(back);
    } catch (e) {
      error = e;
      saving = false;
    }
  }
</script>

<Shell active="/projects" title={heading} path={crumbs(data?.project, { text: heading, href: '#' })}>
  {#if !data}
    <Spinner />
  {:else}
    <form class="card ttkt-pad" novalidate onsubmit={save}>
      <!-- DocumentCategory.active, and the document's own when it is no longer active -->
      <Field label={t('document.category')} error={fieldError(error, 'category_id')}>
        <select bind:value={category}>{#each data.categories.filter((c) => c.active || String(c.id) === category) as c (c.id)}<option value={String(c.id)}>{c.name}</option>{/each}</select>
      </Field>
      <Field label="{t('field.title')} *" error={fieldError(error, 'title')}><input bind:value={title} {@attach focus} /></Field>
      <Field label={t('field.description')} group><TextEditor value={description} rows={15} label={t('field.description')} project={data.project.identifier} onchange={(v) => (description = v)} /></Field>
      <CustomFields fields={data.fields} values={custom} {error} onchange={(v) => (custom = v)} />
      {#if !id}<Field label={t('wiki.files')} group><FileInput {files} label={t('wiki.files')} onchange={(f) => (files = f)} /></Field>{/if}
      <FormEnd {error} invalid="board.invalid" {saving} label={t(id ? 'common.save' : 'common.create')} cancel={back} />
    </form>
  {/if}
</Shell>
