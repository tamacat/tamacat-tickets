<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';

  import { api } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { act, flag, id, label, listOf, type Named } from '../app/admin.ts';
  import AdminForm from '../app/AdminForm.svelte';
  import Checks from '../app/Checks.svelte';
  import { param } from '../app/crumbs.ts';
  import { formatLabel, typeLabel, type CustomFieldRow, type Store } from '../app/custom-field-data.ts';
  import { flashNextPage } from '../app/flash.svelte.ts';
  import { saved, Saving } from '../app/saving.svelte.ts';

  /** New / edit custom field (/custom_fields/new?type=IssueCustomField[&copy=id]). */
  interface FormData {
    types: string[];
    formats: string[];
    customField?: CustomFieldRow;
    copy?: CustomFieldRow;
    trackers: Named[];
    roles: Named[];
    projects: (Named & { depth: number })[];
  }

  // Redmine's field_attributes of each format (the format_store keys and the common attributes it shows)
  const LENGTH = ['string', 'text', 'link', 'int', 'float'];
  const DEFAULT = ['string', 'text', 'link', 'int', 'float', 'date', 'list', 'bool'];
  const URL_PATTERN = ['string', 'link', 'int', 'float', 'date', 'list', 'bool', 'enumeration'];
  const TAG_STYLE = ['list', 'bool', 'enumeration', 'user', 'version'];
  const MULTIPLE = ['list', 'enumeration', 'user', 'version'];
  const SEARCHABLE = ['string', 'text', 'list'];
  const STORE: Store = {
    text_formatting: '', full_width_layout: '0', url_pattern: '', thousands_delimiter: '0', default_value_mode: 'fixed_date',
    edit_tag_style: '', user_role: [], version_status: [], extensions_allowed: '',
  };
  const BLANK: CustomFieldRow = {
    id: 0, type: 'IssueCustomField', name: '', fieldFormat: 'string', possibleValues: [], regexp: '', minLength: null, maxLength: null,
    isRequired: false, isForAll: false, isFilter: false, position: null, searchable: false, defaultValue: '', editable: true, visible: true,
    multiple: false, formatStore: {}, description: '', roleIds: [], trackerIds: [], projectIds: [],
  };

  const copy = param('copy');
  let d = $state.raw<FormData>();
  let f = $state<CustomFieldRow>(BLANK);
  let s = $state<Store>(STORE);
  let values = $state('');
  const saving = new Saving();
  const err = saving.err;
  const format = $derived(f.fieldFormat);
  const issue = $derived(f.type === 'IssueCustomField');
  const user = $derived(f.type === 'UserCustomField');
  const searchable = $derived(SEARCHABLE.includes(format) && (issue || f.type === 'ProjectCustomField'));

  void act(async () => {
    const r = await api.get<FormData>(id === null ? `/api/admin/custom_fields/new${copy ? `?copy=${encodeURIComponent(copy)}` : ''}` : `/api/admin/custom_fields/${id}`);
    const type = param('type') ?? '';
    f = r.customField ?? (r.copy ? { ...r.copy, id: 0, name: '', position: null } : { ...BLANK, type: r.types.includes(type) ? type : BLANK.type });
    const given = Object.entries(f.formatStore).filter(([, v]) => v !== null && v !== undefined);
    s = { ...STORE, ...Object.fromEntries(given.map(([k, v]) => [k, Array.isArray(v) ? v.map(String).filter(Boolean) : v])) };
    values = f.possibleValues.join('\n');
    d = r;
  });

  const save = () => saving.run(async () => {
    const has = (formats: string[]) => formats.includes(format);
    const p: Record<string, unknown> = { name: f.name ?? '', description: f.description ?? '' };
    if (id === null) p.field_format = format;
    if (format === 'list') p.possible_values = values;
    if (has(LENGTH)) Object.assign(p, { min_length: String(f.minLength ?? ''), max_length: String(f.maxLength ?? ''), regexp: f.regexp ?? '' });
    if (has(DEFAULT)) p.default_value = f.defaultValue ?? '';
    if (has(['string', 'text'])) p.text_formatting = s.text_formatting;
    if (format === 'text') p.full_width_layout = s.full_width_layout;
    if (has(URL_PATTERN)) p.url_pattern = s.url_pattern;
    if (has(['int', 'float'])) p.thousands_delimiter = s.thousands_delimiter;
    if (format === 'date') p.default_value_mode = s.default_value_mode;
    if (has(TAG_STYLE)) p.edit_tag_style = s.edit_tag_style;
    if (format === 'user') p.user_role = listOf(s.user_role);
    if (format === 'version') p.version_status = listOf(s.version_status);
    if (format === 'attachment') p.extensions_allowed = s.extensions_allowed;
    if (has(MULTIPLE)) p.multiple = flag(f.multiple);
    p.is_required = flag(f.isRequired);
    p.is_filter = flag(f.isFilter);
    if (searchable) p.searchable = flag(f.searchable);
    p.visible = flag(f.visible);
    if (user) p.editable = flag(f.editable);
    else p.role_ids = listOf(f.roleIds);
    if (issue) Object.assign(p, { is_for_all: flag(f.isForAll), tracker_ids: listOf(f.trackerIds), project_ids: listOf(f.projectIds) });

    if (id !== null) {
      await api.put(`/api/admin/custom_fields/${id}`, { custom_field: p });
      saved(`/custom_fields?tab=${f.type}`);
      return;
    }
    const r = await api.post<{ id: number }>('/api/admin/custom_fields', { type: f.type, custom_field: p, ...(copy ? { copy_from: copy } : {}) });
    if (format === 'enumeration') {
      // a key/value list needs its values next
      flashNextPage(t('admin.created'));
      window.location.href = url(`/custom_fields/${r.id}/enumerations`);
    } else saved(`/custom_fields?tab=${f.type}`);
  });
</script>

<AdminForm crumb={{ text: t('admin.customFields'), href: '/custom_fields' }} back="/custom_fields?tab={f.type}" title="{typeLabel(f.type)}: {id === null ? t('admin.customFieldNew') : f.name}" {saving} ready={!!d} onsave={save}>
  {#if d}
    <div class="grid-2">
      <div class="card ttkt-pad">
        <Field label={label('field_format')} error={err('field_format')}><select bind:value={f.fieldFormat} disabled={id !== null}>{#each d.formats as x (x)}<option value={x}>{formatLabel(x)}</option>{/each}</select></Field>
        <Field label={label('name')} error={err('name')}><input bind:value={f.name} /></Field>
        <Field label={label('description')} error={err('description')}><textarea rows="3" bind:value={f.description}></textarea></Field>
        {#if MULTIPLE.includes(format)}<label class="check"><input type="checkbox" bind:checked={f.multiple} />{label('multiple')}</label>{/if}
        {#if format === 'list'}<Field label={label('possible_values')} help={t('admin.possibleValuesHint')} error={err('possible_values')}><textarea rows="8" bind:value={values}></textarea></Field>{/if}
        {#if format === 'enumeration' && id !== null}<a href={url(`/custom_fields/${id}/enumerations`)}>{t('admin.cfEnumerations')}</a>{/if}
        {#if LENGTH.includes(format)}
          <div class="grid-2">
            <Field label={label('min_length')} error={err('min_length')}><input type="number" min="0" bind:value={f.minLength} /></Field>
            <Field label={label('max_length')} error={err('max_length')}><input type="number" min="0" bind:value={f.maxLength} /></Field>
          </div>
          <Field label={label('regexp')} help={t('admin.regexpHint')} error={err('regexp')}><input bind:value={f.regexp} /></Field>
        {/if}
        {#if format === 'string' || format === 'text'}
          <Field label={label('text_formatting')}><select bind:value={s.text_formatting}><option value="">{t('admin.textFormattingNone')}</option><option value="full">{t('admin.textFormattingFull')}</option></select></Field>
        {/if}
        {#if format === 'text'}<label class="check"><input type="checkbox" checked={s.full_width_layout === '1'} onchange={(e) => (s.full_width_layout = flag(e.currentTarget.checked))} />{label('full_width_layout')}</label>{/if}
        {#if format === 'date'}
          <Field label={label('default_value_mode')} group>
            <label class="check"><input type="radio" name="mode" value="fixed_date" bind:group={s.default_value_mode} />{t('admin.fixedDate')}</label>
            <label class="check"><input type="radio" name="mode" value="date_offset" bind:group={s.default_value_mode} />{t('admin.dateOffset')}</label>
          </Field>
        {/if}
        {#if DEFAULT.includes(format)}
          <Field label={label('default_value')} error={err('default_value')} help={format === 'date' && s.default_value_mode === 'date_offset' ? t('admin.dateOffsetHint') : undefined}>
            {#if format === 'bool'}<select bind:value={f.defaultValue}><option value=""></option><option value="1">{t('common.yes')}</option><option value="0">{t('common.no')}</option></select>
            {:else if format === 'text'}<textarea rows="3" bind:value={f.defaultValue}></textarea>
            {:else}<input bind:value={f.defaultValue} />{/if}
          </Field>
        {/if}
        {#if URL_PATTERN.includes(format)}<Field label={label('url_pattern')} help={t('admin.urlPatternHint')} error={err('url_pattern')}><input bind:value={s.url_pattern} /></Field>{/if}
        {#if format === 'int' || format === 'float'}<label class="check"><input type="checkbox" checked={s.thousands_delimiter === '1'} onchange={(e) => (s.thousands_delimiter = flag(e.currentTarget.checked))} />{label('thousands_delimiter')}</label>{/if}
        {#if TAG_STYLE.includes(format)}
          <Field label={label('edit_tag_style')}>
            <select bind:value={s.edit_tag_style}><option value="">{t('admin.tagStyleDropdown')}</option><option value="check_box">{t('admin.tagStyleCheckBox')}</option>{#if format === 'bool'}<option value="radio">{t('admin.tagStyleRadio')}</option>{/if}</select>
          </Field>
        {/if}
        {#if format === 'user'}<Field label={label('user_role')} help={t('admin.userRoleHint')} group><Checks items={d.roles.map((r) => ({ id: String(r.id), name: r.name }))} bind:value={s.user_role} /></Field>{/if}
        {#if format === 'version'}<Field label={label('version_status')} help={t('admin.versionStatusHint')} group><Checks items={['open', 'locked', 'closed'].map((x) => ({ id: x, name: t(`version.status.${x}`) }))} bind:value={s.version_status} /></Field>{/if}
        {#if format === 'attachment'}<Field label={label('extensions_allowed')} error={err('extensions_allowed')}><input bind:value={s.extensions_allowed} /></Field>{/if}
      </div>
      <div class="stack">
        <div class="card ttkt-pad">
          <label class="check"><input type="checkbox" bind:checked={f.isRequired} />{label('is_required')}</label>
          {#if issue}<label class="check"><input type="checkbox" bind:checked={f.isForAll} />{label('is_for_all')}</label>{/if}
          <label class="check"><input type="checkbox" bind:checked={f.isFilter} />{label('is_filter')}</label>
          {#if searchable}<label class="check"><input type="checkbox" bind:checked={f.searchable} />{label('searchable')}</label>{/if}
          {#if user}
            <label class="check"><input type="checkbox" bind:checked={f.visible} />{label('visible')}</label>
            <label class="check"><input type="checkbox" bind:checked={f.editable} />{label('editable')}</label>
          {/if}
        </div>
        {#if !user}
          <Section title={label('visible')}>
            <label class="check"><input type="radio" name="visible" value={true} bind:group={f.visible} />{t('admin.visibleAll')}</label>
            <label class="check"><input type="radio" name="visible" value={false} bind:group={f.visible} />{t('admin.visibleRoles')}</label>
            <Field label={t('admin.roles')} group error={err('role_ids')}><Checks items={d.roles} bind:value={f.roleIds} disabled={f.visible} /></Field>
          </Section>
        {/if}
        {#if issue}
          <Section title={t('admin.trackers')}><Checks items={d.trackers} bind:value={f.trackerIds} /></Section>
          {#if !f.isForAll}<Section title={t('admin.projects')}><Checks items={d.projects} bind:value={f.projectIds} /></Section>{/if}
        {/if}
      </div>
    </div>
  {/if}
</AdminForm>
