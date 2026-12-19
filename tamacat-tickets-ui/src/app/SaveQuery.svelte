<script lang="ts">
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Modal from '@tamacat/svelte-ui/Modal.svelte';
  import MultiSelect from '@tamacat/svelte-ui/MultiSelect.svelte';

  import { api, ApiError, errorText, fieldError } from '../lib/api';
  import { t } from '../lib/boot';
  import { refs, type Filter, type Options } from './filters.ts';
  import { focus } from './form.ts';

  /** Saves the list's filters and settings as a new query, or changes a saved one (T-205). */
  let { queryId, project, query, options, onclose, onsaved }: {
    /** the query changed; a new one without it */
    queryId?: number;
    project: string | null;
    query: { filters: Filter[]; sort: { column: string; desc: boolean }[]; groupBy: string | null; totals: string[]; columns: string[] };
    options: Options;
    onclose: () => void;
    onsaved: (id: number) => void;
  } = $props();

  let name = $state('');
  let description = $state('');
  let visibility = $state('0');
  let roleIds = $state.raw<string[]>([]);
  // svelte-ignore state_referenced_locally
  let forAll = $state(!project);
  // svelte-ignore state_referenced_locally
  let filters = $state.raw(query.filters);
  let projectId = $state<number | null>(null);
  let error = $state.raw<unknown>(null);
  /** the query belongs to a project: it can be made one for all projects */
  const inProject = $derived(queryId === undefined ? !!project : projectId !== null);
  const general = $derived(error instanceof ApiError && Object.keys(error.fields).length > 0 ? t('query.invalid') : error ? errorText(error) : undefined);

  interface Saved {
    name: string;
    description: string | null;
    visibility: number;
    roleIds: number[];
    projectId: number | null;
    filters: Filter[];
  }

  async function read(id: number) {
    try {
      const q = await api.get<Saved>(`/api/queries/${id}`);
      name = q.name;
      description = q.description ?? '';
      visibility = String(q.visibility);
      roleIds = q.roleIds.map(String);
      forAll = q.projectId === null;
      projectId = q.projectId;
      if (filters.length === 0) filters = q.filters;
    } catch (e) {
      error = e;
    }
  }
  // svelte-ignore state_referenced_locally
  if (queryId !== undefined) void read(queryId);

  async function save() {
    error = null;
    const body = {
      project,
      f: filters.map((f) => f.field),
      op: Object.fromEntries(filters.map((f) => [f.field, f.operator])),
      v: Object.fromEntries(filters.map((f) => [f.field, f.values])),
      c: query.columns,
      t: query.totals,
      group_by: query.groupBy ?? '',
      sort: query.sort.map((s) => (s.desc ? `${s.column}:desc` : s.column)).join(','),
      query_is_for_all: forAll && inProject ? '1' : null,
      query: { name, description, visibility, role_ids: roleIds },
    };
    try {
      const r = queryId !== undefined ? await api.put<{ id: number }>(`/api/queries/${queryId}`, body) : await api.post<{ id: number }>('/api/queries', body);
      onsaved(r.id);
    } catch (e) {
      error = e;
    }
  }
</script>

<Modal title={t(queryId !== undefined ? 'query.edit' : 'query.saveAs')} confirmLabel={t('query.save')} {onclose} onconfirm={save}>
  {#if general}<Alert tone="bad">{general}</Alert>{/if}
  <Field label="{t('query.name')} *" error={fieldError(error, 'name')}><input bind:value={name} {@attach focus} /></Field>
  <Field label={t('field.description')} error={fieldError(error, 'description')}><input bind:value={description} /></Field>
  {#if options.canPublish}
    <Field label={t('query.visibility')} error={fieldError(error, 'role_ids')} group>
      {#each ['0', '1', '2'] as x (x)}<label class="check"><input type="radio" name="visibility" bind:group={visibility} value={x} />{t(`query.visibility.${x}`)}</label>{/each}
      {#if visibility === '1'}
        <MultiSelect label={t('query.visibility.1')} options={refs(options.roles)} values={roleIds} placeholder={t('issues.choose')} onchange={(v) => (roleIds = v)} />
      {/if}
    </Field>
  {/if}
  {#if inProject}<label class="check"><input type="checkbox" bind:checked={forAll} />{t('query.forAll')}</label>{/if}
</Modal>
