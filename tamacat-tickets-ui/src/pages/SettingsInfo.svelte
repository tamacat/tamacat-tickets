<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';

  import { api, ApiError, errorText, fieldError } from '../lib/api';
  import { boot, t } from '../lib/boot';
  import { ask } from '../app/ask.svelte.ts';
  import CustomFields from '../app/CustomFields.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import { parentLabel } from '../app/project-form.ts';
  import type { SettingsData } from '../app/settings-data.ts';

  /** The project's information (Redmine: the "info" tab, projects/_form). */
  let { data, onsaved }: { data: SettingsData; onsaved: () => Promise<void> } = $props();

  // the form starts with the project as it was read; it is made again after saving
  // svelte-ignore state_referenced_locally
  const p = data.project;
  let name = $state(p.name);
  let description = $state(p.description ?? '');
  let homepage = $state(p.homepage ?? '');
  let isPublic = $state(p.isPublic);
  let parentId = $state(p.parentId === null ? '' : String(p.parentId));
  let inherit = $state(p.inheritMembers);
  // svelte-ignore state_referenced_locally
  let values = $state.raw<Record<string, string>>(Object.fromEntries(data.customFields.map((f) => [String(f.id), f.value ?? ''])));
  // svelte-ignore state_referenced_locally
  let modules = $state([...data.enabledModules]);
  let error = $state.raw<ApiError | null>(null);
  let saving = $state(false);

  function submit(ev: SubmitEvent) {
    ev.preventDefault();
    if (saving) return;
    if (!boot.user?.admin && data.inheritEditable && p.inheritMembers && !inherit && p.parentId !== null) {
      ask({ title: t('settings.inheritMembers'), text: t('settings.confirmStopInherit'), label: t('common.save'), run: save });
    } else void save();
  }

  async function save() {
    const project: Record<string, unknown> = { name, description, homepage };
    if (data.publicEditable) project.is_public = isPublic ? '1' : '0';
    if (data.parents) project.parent_id = parentId;
    if (data.inheritEditable) project.inherit_members = inherit ? '1' : '0';
    if (data.customFields.length > 0) project.custom_field_values = values;
    if (data.modulesEditable) project.enabled_module_names = [...modules, ''];
    saving = true;
    error = null;
    try {
      await api.put(`/api/projects/${encodeURIComponent(p.identifier)}`, { project });
      flash('ok', t('common.saved'));
      await onsaved();
    } catch (e) {
      if (e instanceof ApiError && e.status === 400) error = e;
      else flash('bad', errorText(e));
    }
    saving = false;
  }
</script>

<form class="stack" novalidate onsubmit={submit}>
  <Field label={t('settings.name')} error={fieldError(error, 'name')}><input bind:value={name} /></Field>
  <Field label={t('field.description')}><textarea rows="6" bind:value={description}></textarea></Field>
  <Field label={t('field.identifier')}><input value={p.identifier} disabled /></Field>
  <Field label={t('field.homepage')} error={fieldError(error, 'homepage')}><input bind:value={homepage} /></Field>
  <label class="check"><input type="checkbox" bind:checked={isPublic} disabled={!data.publicEditable} />{t('field.public')}</label>
  {#if data.parents}
    <Field label={t('settings.parent')} error={fieldError(error, 'parent_id')}>
      <select bind:value={parentId}>{#each data.parents as x (x.id)}<option value={x.id === null ? '' : String(x.id)}>{parentLabel(x)}</option>{/each}</select>
    </Field>
  {/if}
  {#if data.inheritEditable}<label class="check"><input type="checkbox" bind:checked={inherit} />{t('settings.inheritMembers')}</label>{/if}
  <CustomFields fields={data.customFields} {values} {error} none={t('settings.none')} onchange={(v) => (values = v)} />
  {#if data.modulesEditable}
    <Field label={t('settings.modules')} group><div class="grid-3">{#each data.modules as m (m)}<label class="check"><input type="checkbox" bind:group={modules} value={m} />{t(`module.${m}`)}</label>{/each}</div></Field>
  {/if}
  <div class="row"><button type="submit" class="primary" disabled={saving}>{t('common.save')}</button></div>
</form>

<style>
  textarea {
    resize: vertical;
  }
  .grid-3 {
    width: 100%;
  }
</style>
