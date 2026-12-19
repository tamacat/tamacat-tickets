<script lang="ts">
  import { untrack } from 'svelte';
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';

  import { api, errorText } from '../lib/api';
  import { t, url } from '../lib/boot';
  import FileInput from '../app/FileInput.svelte';
  import {
    base64, completeMapping, ENTRY_FIELDS, ISSUE_FIELDS, RELATIONS, requiredFields, runAll, sampleDate, USER_FIELDS,
    type Defaults, type Kind, type MappingData, type Opt, type Progress, type Settings,
  } from '../app/import-data.ts';
  import ImportProgress from '../app/ImportProgress.svelte';

  /** A new import in three steps: the file and its format, the columns, the run. */
  let { kind, project, cancelPath }: { kind: Kind; project?: string; cancelPath: string } = $props();

  let files = $state.raw<File[]>([]);
  let file = $state('');
  let defaults = $state.raw<Defaults | null>(null);
  let settings = $state<Settings | null>(null);
  let mapping = $state<Record<string, string>>({});
  let data = $state.raw<MappingData | null>(null);
  let step = $state(0);
  let error = $state('');
  let busy = $state(false);
  let progress = $state.raw<Progress | null>(null);
  const maxFileSize = $derived(defaults?.maxFileSize ?? 5 * 1024 * 1024);
  const required = $derived(requiredFields(untrack(() => kind), data));
  const steps = ['import.file', 'import.mapping', 'import.run'];

  async function choose(chosen: File[]) {
    files = chosen;
    error = file = '';
    data = null;
    const f = chosen[0];
    if (!f) return;
    if (f.size > maxFileSize) {
      error = t('error.import.tooLarge');
      return;
    }
    busy = true;
    try {
      const b64 = await base64(f);
      const d = await api.post<Defaults>(`/api/imports/${kind}/defaults`, { file: b64, project });
      defaults = d;
      settings = d.settings;
      mapping = d.mapping;
      file = b64;
    } catch (e) {
      error = errorText(e);
    }
    busy = false;
  }

  /** The mapping page for the current settings and mapping (project or tracker changed: its fields). */
  async function loadMapping(): Promise<boolean> {
    busy = true;
    error = '';
    try {
      const d = await api.post<MappingData>(`/api/imports/${kind}/mapping`, { file, settings, mapping });
      mapping = completeMapping(kind, d);
      data = d;
      return true;
    } catch (e) {
      error = errorText(e);
      return false;
    } finally {
      busy = false;
    }
  }

  async function next(ev: SubmitEvent) {
    ev.preventDefault();
    if (busy) return;
    if (step === 0) {
      if (!file) error = t('error.import.noFile');
      else if (await loadMapping()) step = 1;
    } else if (step === 1) {
      error = required.some((k) => !mapping[k]) ? t('import.required') : '';
      if (!error) step = 2;
    } else {
      busy = true;
      error = '';
      try {
        const p = await runAll(api.post<Progress>(`/api/imports/${kind}`, { file, settings, mapping }), file, (x) => (progress = x));
        window.location.href = url(`/imports/${p.id}`);
      } catch (e) {
        error = errorText(e);
        busy = false;
      }
    }
  }

  const missing = (key: string) => (error && required.includes(key) && !mapping[key] ? t('error.blank') : undefined);
  const userLabel = (k: string) => t(`admin.field.${k}`);
</script>

{#snippet columnOptions()}{#each data?.headers ?? [] as h, i (i)}<option value={String(i)}>{h || `#${i + 1}`}</option>{/each}{/snippet}

{#snippet column(key: string, label: string)}
  <Field label={required.includes(key) ? `${label} *` : label} error={missing(key)}><select bind:value={mapping[key]}><option value=""></option>{@render columnOptions()}</select></Field>
{/snippet}

<!-- mapping_select_tag with :values: a fixed value or a column -->
{#snippet valueOrColumn(key: string, label: string, values: Opt[], reload: boolean)}
  <Field label="{label} *" error={missing(key)}>
    <select bind:value={mapping[key]} onchange={() => { if (reload) void loadMapping(); }}>
      <option value="" disabled>{t('issues.choose')}</option>
      <optgroup {label}>{#each values as v (v.id)}<option value="value:{v.id}">{v.name}</option>{/each}</optgroup>
      <optgroup label={t('import.column')}>{@render columnOptions()}</optgroup>
    </select>
  </Field>
{/snippet}

<ol class="row">
  {#each steps as s, i (s)}<li class:done={i < step} aria-current={i === step ? 'step' : undefined}>{i + 1}. {t(s)}</li>{/each}
</ol>

<form class="stack" novalidate onsubmit={next}>
  {#if step === 0}
    <Section title={t('import.file')} help={t('import.fileHint', { size: Math.round(maxFileSize / 1048576) })}>
      <FileInput {files} multiple={false} label={t('import.file')} accept=".csv,text/csv,text/plain" onchange={(f) => void choose(f)} />
    </Section>
    {#if settings && file && defaults}
      <Section title={t('import.options')}>
        <div class="grid-2">
          <Field label={t('import.separator')}><select bind:value={settings.separator}><option value=",">{t('import.comma')}</option><option value=";">{t('import.semicolon')}</option></select></Field>
          <Field label={t('import.wrapper')}><select bind:value={settings.wrapper}><option value={'"'}>{t('import.doubleQuote')}</option><option value="'">{t('import.quote')}</option></select></Field>
          <Field label={t('import.encoding')}><select bind:value={settings.encoding}>{#each defaults.encodings as e (e)}<option value={e}>{e}</option>{/each}</select></Field>
          <Field label={t('import.dateFormat')}><select bind:value={settings.dateFormat}>{#each defaults.dateFormats as f (f)}<option value={f}>{sampleDate(f)}</option>{/each}</select></Field>
        </div>
      </Section>
    {/if}
  {:else if step === 1 && data}
    <Section title={t('import.mapping')}>
      <div class="grid-2">
        {#if kind === 'users'}
          {#each USER_FIELDS.filter((k) => k !== 'auth_source' || data!.authSources) as k (k)}{@render column(k, userLabel(k))}{/each}
        {:else}
          <Field label={t('field.project')}>
            <select bind:value={mapping.project_id} onchange={() => void loadMapping()}>{#each data.projects as p (p.id)}<option value={String(p.id)}>{'\u2003'.repeat(p.level)}{p.level ? '» ' : ''}{p.name}</option>{/each}</select>
          </Field>
          {#if kind === 'issues'}
            {@render valueOrColumn('tracker', t('field.tracker'), data.trackers ?? [], true)}
            {@render column('status', t('field.status'))}
            {#each ISSUE_FIELDS as [k, label] (k)}
              <div class="stack">
                {@render column(k, t(label))}
                {#if (k === 'category' && data.canCreateCategories) || (k === 'fixed_version' && data.canCreateVersions)}
                  {@const create = k === 'category' ? 'create_categories' : 'create_versions'}
                  <label class="check"><input type="checkbox" checked={mapping[create] === '1'} onchange={(e) => (mapping[create] = e.currentTarget.checked ? '1' : '')} />{t('import.createMissing')}</label>
                {/if}
              </div>
            {/each}
          {:else}
            {@render valueOrColumn('activity', t('timelog.activity'), data.activities ?? [], false)}
            {#if data.otherUsers}{@render valueOrColumn('user', t('field.user'), data.users ?? [], false)}{/if}
            {#each ENTRY_FIELDS as [k, label] (k)}{@render column(k, t(label))}{/each}
          {/if}
        {/if}
        {#each data.customFields as f (f.id)}{@render column(`cf_${f.id}`, f.name)}{/each}
      </div>
    </Section>
    {#if kind === 'issues'}
      <Section title={t('import.relations')}>
        <div class="grid-2">
          {@render column('parent_issue_id', t('field.parent'))}
          {@render column('unique_id', t('import.uniqueId'))}
          {#each RELATIONS as r (r)}{@render column(`relation_${r}`, t(`relation.${r}`))}{/each}
        </div>
      </Section>
    {/if}
    <Section title={t('import.preview')} count={data.total}>
      <div class="scroll">
        <table>
          <thead><tr>{#each data.headers as h, i (i)}<th scope="col">{h}</th>{/each}</tr></thead>
          <tbody>{#each data.preview.slice(1) as row, i (i)}<tr>{#each data.headers as _, c (c)}<td>{row[c] ?? ''}</td>{/each}</tr>{/each}</tbody>
        </table>
      </div>
    </Section>
  {:else}
    <Section title={t('import.run')}>
      <div>{t('import.confirm', { total: data?.total ?? 0 })}</div>
      {#if settings && kind !== 'users'}<label class="check"><input type="checkbox" bind:checked={settings.notifications} disabled={busy} />{t('import.notifications')}</label>{/if}
      {#if progress}<ImportProgress {progress} />{/if}
    </Section>
  {/if}
  {#if error}<Alert tone="bad">{error}</Alert>{/if}
  <div class="row">
    {#if step > 0}<button type="button" disabled={busy} onclick={() => { step -= 1; error = ''; }}>{t('import.previous')}</button>{/if}
    <button type="submit" class="primary" disabled={busy}>{t(step === 2 ? 'import.run' : 'import.next')}</button>
    <a class="button" href={url(cancelPath)}>{t('common.cancel')}</a>
  </div>
</form>

<style>
  ol {
    gap: 6px 20px;
    margin: 0;
    padding: 0;
    list-style: none;
    color: var(--fg-3);
  }
  .done {
    color: var(--fg);
  }
  li[aria-current] {
    font-weight: 600;
    color: var(--accent);
  }
  .stack .stack {
    gap: 4px;
  }
  .scroll {
    overflow-x: auto;
  }
  table {
    border-collapse: collapse;
  }
  th,
  td {
    padding: var(--pad) 10px;
    text-align: start;
    vertical-align: top;
    border-bottom: 1px solid var(--border);
  }
  th {
    white-space: nowrap;
    font-size: var(--fs-s);
    color: var(--fg-2);
  }
</style>
