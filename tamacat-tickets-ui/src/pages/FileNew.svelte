<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import { uploadAll } from '../app/attachments.ts';
  import { projectCrumbs, segments, type ProjectRef } from '../app/crumbs.ts';
  import FileInput from '../app/FileInput.svelte';
  import { flash, flashNextPage } from '../app/flash.svelte.ts';
  import FormEnd from '../app/FormEnd.svelte';
  import Shell from '../app/Shell.svelte';

  /** New files of the project or of a version: Redmine's /projects/{id}/files/new. */
  const project = segments[1];
  const back = `${projectPath(project)}/files`;
  let data = $state.raw<{ project: ProjectRef; versions: { id: number; name: string }[] } | null>(null);
  let version = $state('');
  let files = $state.raw<File[]>([]);
  let error = $state.raw<unknown>(null);
  let saving = $state(false);
  api.get<NonNullable<typeof data>>(`/api/files/new?project=${encodeURIComponent(project)}`).then((d) => (data = d), (e) => flash('bad', errorText(e)));

  async function save(ev: SubmitEvent) {
    ev.preventDefault();
    if (saving || files.length === 0) return;
    saving = true;
    error = null;
    try {
      await api.post(`/api/files?project=${encodeURIComponent(project)}`, { version_id: version ? Number(version) : null, uploads: await uploadAll(files) });
      flashNextPage(t('file.added'));
      window.location.href = url(back);
    } catch (e) {
      error = e;
      saving = false;
    }
  }
</script>

<Shell active="/projects" title={t('file.new')} path={projectCrumbs(data?.project, t('file.plural'), 'files', { text: t('file.new'), href: '#' })}>
  {#if !data}
    <Spinner />
  {:else}
    <form class="card ttkt-pad narrow" novalidate onsubmit={save}>
      {#if data.versions.length > 0}
        <Field label={t('file.version')}><select bind:value={version}><option value=""></option>{#each data.versions as v (v.id)}<option value={String(v.id)}>{v.name}</option>{/each}</select></Field>
      {/if}
      <Field label={t('file.plural')} group><FileInput {files} label={t('file.plural')} onchange={(f) => (files = f)} /></Field>
      <FormEnd {error} invalid="board.invalid" {saving} disabled={files.length === 0} label={t('common.add')} cancel={back} />
    </form>
  {/if}
</Shell>
