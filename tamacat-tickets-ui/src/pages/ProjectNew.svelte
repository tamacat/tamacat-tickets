<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, ApiError, errorText, fieldError } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';
  import CustomFields, { type CustomField } from '../app/CustomFields.svelte';
  import { flash, flashNextPage } from '../app/flash.svelte.ts';
  import { focus } from '../app/form.ts';
  import { parentLabel, suggestIdentifier, type Option, type Parent } from '../app/project-form.ts';
  import Shell from '../app/Shell.svelte';

  /** A new project (Redmine: /projects/new[?parent_id=]). */
  interface NewForm {
    identifier: string | null;
    isPublic: boolean;
    publicEditable: boolean;
    modulesEditable: boolean;
    inheritEditable: boolean;
    parentId: number | null;
    parents: Parent[] | null;
    modules: string[];
    enabledModules: string[];
    trackers: Option[];
    trackerIds: number[];
    issueCustomFields: (Option & { forAll: boolean })[];
    issueCustomFieldIds: number[];
    customFields: (CustomField & { value: string | null })[];
  }

  const parentParam = new URLSearchParams(window.location.search).get('parent_id');
  let form = $state.raw<NewForm | null>(null);
  let name = $state('');
  let description = $state('');
  let identifier = $state('');
  let identifierEdited = false;
  let homepage = $state('');
  let isPublic = $state(true);
  let parentId = $state('');
  let inherit = $state(false);
  let modules = $state<string[]>([]);
  let trackers = $state<number[]>([]);
  let cfs = $state<number[]>([]);
  let values = $state.raw<Record<string, string>>({});
  let error = $state.raw<ApiError | null>(null);
  let saving = $state(false);

  api.get<NewForm>(`/api/projects/new${parentParam ? `?parent_id=${encodeURIComponent(parentParam)}` : ''}`).then((f) => {
    if (f.identifier) {
      identifier = f.identifier;
      identifierEdited = true; // sequential identifiers: not derived from the name
    }
    isPublic = f.isPublic;
    parentId = f.parentId === null ? '' : String(f.parentId);
    modules = f.enabledModules;
    trackers = f.trackerIds;
    cfs = f.issueCustomFieldIds;
    values = Object.fromEntries(f.customFields.map((c) => [String(c.id), c.value ?? '']));
    form = f;
  }, (e) => flash('bad', errorText(e)));

  async function save(another: boolean) {
    if (!form || saving) return;
    const project: Record<string, unknown> = {
      name, description, identifier, homepage,
      parent_id: parentId,
      tracker_ids: [...trackers.map(String), ''],
      issue_custom_field_ids: [...cfs.map(String), ''],
    };
    if (form.publicEditable) project.is_public = isPublic ? '1' : '0';
    if (form.inheritEditable) project.inherit_members = inherit ? '1' : '0';
    if (form.modulesEditable) project.enabled_module_names = [...modules, ''];
    if (form.customFields.length > 0) project.custom_field_values = values;
    saving = true;
    error = null;
    try {
      const r = await api.post<{ id: number; identifier: string }>('/api/projects', { project });
      flashNextPage(t('admin.created'));
      // ProjectsController#create: the settings, or a new project again under the same parent ("Create and continue")
      window.location.href = another ? url(`/projects/new${parentId ? `?parent_id=${parentId}` : ''}`) : url(`${projectPath(r.identifier)}/settings`);
    } catch (e) {
      if (e instanceof ApiError && e.status === 400) error = e;
      else flash('bad', errorText(e));
      saving = false;
    }
  }
</script>

<Shell active="/projects" title={t('project.new')} path={[{ text: t('nav.projects'), href: '/projects' }, { text: t('project.new'), href: '/projects/new' }]}>
  {#if !form}
    <Spinner />
  {:else}
    <form class="stack" novalidate onsubmit={(e) => { e.preventDefault(); void save(false); }}>
      <Section title={t('settings.tab.info')}>
        <Field label="{t('settings.name')} *" error={fieldError(error, 'name')}><input bind:value={name} oninput={() => { if (!identifierEdited) identifier = suggestIdentifier(name); }} {@attach focus} /></Field>
        <Field label={t('field.description')}><textarea rows="6" bind:value={description}></textarea></Field>
        <Field label="{t('field.identifier')} *" help={t('project.identifierHint')} error={fieldError(error, 'identifier')}><input bind:value={identifier} oninput={() => (identifierEdited = true)} /></Field>
        <Field label={t('field.homepage')} error={fieldError(error, 'homepage')}><input bind:value={homepage} /></Field>
        {#if form.publicEditable}<label class="check"><input type="checkbox" bind:checked={isPublic} />{t('field.public')}</label>{/if}
        {#if form.parents}
          <Field label={t('settings.parent')} error={fieldError(error, 'parent_id')}>
            <select bind:value={parentId}>{#each form.parents as p (p.id)}<option value={p.id === null ? '' : String(p.id)}>{parentLabel(p)}</option>{/each}</select>
          </Field>
        {/if}
        {#if form.inheritEditable}<label class="check"><input type="checkbox" bind:checked={inherit} />{t('settings.inheritMembers')}</label>{/if}
        <CustomFields fields={form.customFields} {values} {error} none={t('settings.none')} onchange={(v) => (values = v)} />
      </Section>
      {#if form.modulesEditable}
        <Section title={t('settings.modules')}><div class="grid-3">{#each form.modules as m (m)}<label class="check"><input type="checkbox" bind:group={modules} value={m} />{t(`module.${m}`)}</label>{/each}</div></Section>
      {/if}
      <Section title={t('settings.trackers')}><div class="grid-3">{#each form.trackers as x (x.id)}<label class="check"><input type="checkbox" bind:group={trackers} value={x.id} />{x.name}</label>{/each}</div></Section>
      {#if form.issueCustomFields.length > 0}
        <Section title={t('settings.customFields')}>
          <div class="grid-3">{#each form.issueCustomFields as f (f.id)}{#if f.forAll}<label class="check"><input type="checkbox" checked disabled />{f.name}</label>{:else}<label class="check"><input type="checkbox" bind:group={cfs} value={f.id} />{f.name}</label>{/if}{/each}</div>
        </Section>
      {/if}
      {#if error}<Alert tone="bad">{t('error.validation')}</Alert>{/if}
      <div class="row">
        <button type="submit" class="primary" disabled={saving}>{t('common.create')}</button>
        <button type="button" disabled={saving} onclick={() => void save(true)}>{t('common.createAndContinue')}</button>
        <a class="button" href={url('/projects')}>{t('common.cancel')}</a>
      </div>
    </form>
  {/if}
</Shell>

<style>
  textarea {
    resize: vertical;
  }
</style>
