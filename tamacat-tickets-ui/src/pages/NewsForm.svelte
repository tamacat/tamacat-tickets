<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText, fieldError } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import { uploadAll } from '../app/attachments.ts';
  import type { ProjectRef } from '../app/crumbs.ts';
  import FileInput from '../app/FileInput.svelte';
  import { flash, flashNextPage } from '../app/flash.svelte.ts';
  import { focus } from '../app/form.ts';
  import FormEnd from '../app/FormEnd.svelte';
  import { crumbs, newsPath, route, type NewsData, type NewsItem } from '../app/news-data.ts';
  import Shell from '../app/Shell.svelte';
  import TextEditor from '../app/TextEditor.svelte';

  /** New or changed news. */
  const { id, project } = route;
  let projects = $state.raw<ProjectRef[]>([]);
  let news = $state.raw<NewsItem | null>(null);
  let target = $state(project ?? '');
  let title = $state('');
  let summary = $state('');
  let description = $state('');
  let files = $state.raw<File[]>([]);
  let error = $state.raw<unknown>(null);
  let saving = $state(false);
  let ready = $state(false);
  const current = $derived(news?.project ?? projects.find((p) => p.identifier === target));
  const cancel = id ? newsPath(id) : project ? `${projectPath(project)}/news` : '/news';

  async function load() {
    try {
      if (id) {
        news = (await api.get<NewsData>(`/api/news/${id}`)).news;
        ({ title, summary, description } = news);
        target = news.project.identifier;
      } else {
        projects = (await api.get<{ projects: ProjectRef[] }>('/api/news/new')).projects;
        target ||= projects[0]?.identifier ?? '';
      }
      ready = true;
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
  void load();

  async function save(ev: SubmitEvent) {
    ev.preventDefault();
    if (saving) return;
    saving = true;
    error = null;
    try {
      const body: Record<string, unknown> = { title, summary, description };
      if (files.length > 0) body.uploads = await uploadAll(files);
      await (id ? api.put(`/api/news/${id}`, { news: body }) : api.post('/api/news', { project: target, news: body }));
      flashNextPage(t(id ? 'common.updated' : 'common.created'));
      window.location.href = url(id ? newsPath(id) : `${projectPath(target)}/news`);
    } catch (e) {
      error = e;
      saving = false;
    }
  }
</script>

<Shell active="/projects" title={t(id ? 'news.edit' : 'news.new')} path={crumbs(current, news ? { text: news.title, href: newsPath(news.id) } : { text: t('news.new'), href: '#' })}>
  {#if !ready}
    <Spinner />
  {:else}
    <form class="card ttkt-pad" novalidate onsubmit={save}>
      {#if !id && !project}
        <Field label={t('field.project')}><select bind:value={target}>{#each projects as p (p.id)}<option value={p.identifier}>{p.name}</option>{/each}</select></Field>
      {/if}
      <Field label="{t('news.fieldTitle')} *" error={fieldError(error, 'title')}><input bind:value={title} {@attach focus} /></Field>
      <Field label={t('news.fieldSummary')} error={fieldError(error, 'summary')}><input bind:value={summary} /></Field>
      <Field label="{t('news.fieldDescription')} *" group error={fieldError(error, 'description')}><TextEditor value={description} rows={15} label={t('news.fieldDescription')} project={target} onchange={(v) => (description = v)} /></Field>
      <Field label={t('wiki.files')} group><FileInput {files} label={t('wiki.files')} onchange={(f) => (files = f)} /></Field>
      <FormEnd {error} invalid="news.invalid" {saving} disabled={!target} label={t(id ? 'common.save' : 'common.create')} {cancel} />
    </form>
  {/if}
</Shell>
