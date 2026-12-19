<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText, fieldError } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import { boardOption, crumbs, route, type Board } from '../app/board-data.ts';
  import type { ProjectRef } from '../app/crumbs.ts';
  import { flash, flashNextPage } from '../app/flash.svelte.ts';
  import { focus } from '../app/form.ts';
  import FormEnd from '../app/FormEnd.svelte';
  import Shell from '../app/Shell.svelte';

  /** A new or changed forum (the project's settings). */
  const id = route.board;
  const project = encodeURIComponent(route.project);
  const settings = `${projectPath(route.project)}/settings/boards`;
  let data = $state.raw<{ project: ProjectRef; parents: Board[]; board?: Board } | null>(null);
  let name = $state('');
  let description = $state('');
  let parent = $state('');
  let error = $state.raw<unknown>(null);
  let saving = $state(false);
  const title = $derived(id ? data?.board?.name || t('board.board') : t('board.new'));

  api.get<NonNullable<typeof data>>(id ? `/api/boards/${id}/edit` : `/api/boards/new?project=${project}`).then((d) => {
    if (d.board) {
      ({ name, description } = d.board);
      parent = String(d.board.parentId ?? '');
    }
    data = d;
  }, (e) => flash('bad', errorText(e)));

  async function save(ev: SubmitEvent) {
    ev.preventDefault();
    if (saving) return;
    saving = true;
    error = null;
    try {
      const board = { name, description, parent_id: parent };
      await (id ? api.put(`/api/boards/${id}`, { board }) : api.post(`/api/boards?project=${project}`, { board }));
      flashNextPage(t(id ? 'common.updated' : 'common.created'));
      window.location.href = url(settings);
    } catch (e) {
      error = e;
      saving = false;
    }
  }
</script>

<Shell active="/projects" {title} path={crumbs(data?.project, { text: title, href: '#' })}>
  {#if !data}
    <Spinner />
  {:else}
    <form class="card ttkt-pad narrow" novalidate onsubmit={save}>
      <Field label="{t('board.name')} *" error={fieldError(error, 'name')}><input bind:value={name} {@attach focus} /></Field>
      <Field label="{t('board.description')} *" error={fieldError(error, 'description')}><input bind:value={description} /></Field>
      {#if data.parents.length > 0}
        <Field label={t('board.parent')} error={fieldError(error, 'parent_id')}><select bind:value={parent}><option value=""></option>{#each data.parents as b (b.id)}<option value={String(b.id)}>{boardOption(b)}</option>{/each}</select></Field>
      {/if}
      <FormEnd {error} invalid="board.invalid" {saving} label={t(id ? 'common.save' : 'common.create')} cancel={settings} />
    </form>
  {/if}
</Shell>
