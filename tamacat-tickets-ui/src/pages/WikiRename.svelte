<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText, fieldError } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import { flash } from '../app/flash.svelte.ts';
  import { focus } from '../app/form.ts';
  import FormEnd from '../app/FormEnd.svelte';
  import ParentPage from '../app/ParentPage.svelte';
  import Shell from '../app/Shell.svelte';
  import { apiPath, crumbs, pageCrumb, route, wikiBase, wikiPath, type PageData } from '../app/wiki-data.ts';

  /** Another title, parent page or project for a page. */
  let data = $state.raw<PageData | null>(null);
  let title = $state('');
  let redirect = $state(true);
  let start = $state(false);
  let parent = $state('');
  let wiki = $state('');
  let error = $state.raw<unknown>(null);
  let saving = $state(false);
  const p = $derived(data?.page);
  /** the wiki of the page now */
  const own = $derived(data?.wikis?.find((w) => w.projectId === data!.project.id));

  api.get<PageData>(apiPath('page', route.title)).then((d) => {
    if (d.newPage) {
      flash('bad', t('error.notFound'));
      return;
    }
    title = d.page.prettyTitle;
    start = !!d.isStartPage;
    parent = String(d.page.parentId ?? '');
    wiki = String(d.wikis?.find((w) => w.projectId === d.project.id)?.id ?? '');
    data = d;
  }, (e) => flash('bad', errorText(e)));

  async function save(ev: SubmitEvent) {
    ev.preventDefault();
    if (saving || !data || !p) return;
    saving = true;
    error = null;
    const moved = data.wikis?.find((w) => String(w.id) === wiki && w.id !== own?.id);
    const page: Record<string, unknown> = { title, parent_id: parent, redirect_existing_links: redirect ? '1' : '0' };
    if (data.rights.manage && !data.isStartPage) page.is_start_page = start ? '1' : '0';
    if (moved) page.wiki_id = wiki;
    try {
      const r = await api.post<{ title: string }>(apiPath('rename', p.title), { page });
      let target = wikiPath(r.title);
      if (moved) {
        const { projects } = await api.get<{ projects: { id: number; identifier: string }[] }>('/api/projects');
        const project = projects.find((x) => x.id === moved.projectId);
        target = project ? `${projectPath(project.identifier)}/wiki/${encodeURIComponent(r.title)}` : wikiBase;
      }
      window.location.href = url(target);
    } catch (e) {
      error = e;
      saving = false;
    }
  }
</script>

<Shell active="/projects" title={t('wiki.renameTitle', { title: p?.prettyTitle ?? '' })} path={crumbs(data?.project, ...(p ? [pageCrumb(p), { text: t('wiki.rename'), href: '#' }] : []))}>
  {#if !data || !p}
    <Spinner />
  {:else}
    <form class="card ttkt-pad narrow" novalidate onsubmit={save}>
      <Field label={t('wiki.pageTitle')} error={fieldError(error, 'title')}><input bind:value={title} {@attach focus} /></Field>
      {#if data.rights.manage}<label class="check"><input type="checkbox" bind:checked={start} disabled={data.isStartPage} />{t('wiki.startPage')}</label>{/if}
      <label class="check"><input type="checkbox" bind:checked={redirect} />{t('wiki.redirectExisting')}</label>
      {#if (data.wikis ?? []).length > 1}
        <Field label={t('field.project')}><select bind:value={wiki}>{#each data.wikis ?? [] as w (w.id)}<option value={String(w.id)}>{w.name}</option>{/each}</select></Field>
      {/if}
      <Field label={t('wiki.parent')} error={fieldError(error, 'parent_title')}><ParentPage bind:value={parent} candidates={data.parentCandidates} /></Field>
      <FormEnd {error} invalid="wiki.invalid" {saving} label={t('wiki.rename')} cancel={wikiPath(p.title)} />
    </form>
  {/if}
</Shell>
