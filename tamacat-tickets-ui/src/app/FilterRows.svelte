<script lang="ts">
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import MultiSelect from '@tamacat/svelte-ui/MultiSelect.svelte';

  import { t } from '../lib/boot';
  import { customFields, DAYS, FIELDS, fieldDef, fieldLabel, NO_VALUE, OPERATORS, refs, type Filter, type Options } from './filters.ts';

  /** The filter rows and the "add filter" list. */
  let { draft, onchange, options, inProject }: {
    draft: Filter[];
    onchange: (f: Filter[]) => void;
    options: Options | null;
    inProject: boolean;
  } = $props();

  const LISTS = ['=', '!', 'ev', '!ev', 'cf'];
  const PROJECTS = ['=p', '=!p', '!p'];

  const available = $derived([...FIELDS, ...customFields(options)].filter(
    (f) => (inProject || !f.projectOnly) && !draft.some((d) => d.field === f.id),
  ));
  // the definitions of the custom fields come with the options
  const rows = $derived(draft.map((f) => ({ f, def: customFields(options).find((c) => c.id === f.field) ?? fieldDef(f.field) })));

  const update = (i: number, f: Partial<Filter>) => onchange(draft.map((d, j) => (j === i ? { ...d, ...f } : d)));

  function setOperator(i: number, operator: string) {
    update(i, { operator, values: NO_VALUE.has(operator) ? [''] : draft[i].values.filter((v) => v !== '') });
  }

  function setValue(i: number, at: number, value: string) {
    const values = [...draft[i].values];
    values[at] = value;
    // no holes: the second value may be entered first
    update(i, { values: Array.from(values, (v) => v ?? '') });
  }

  function add(id: string) {
    const def = available.find((f) => f.id === id);
    if (!def) return;
    const operator = OPERATORS[def.type][0];
    onchange([...draft, { field: def.id, operator, values: NO_VALUE.has(operator) ? [''] : [] }]);
  }
</script>

<div class="filters">
  {#each rows as { f, def }, i (f.field)}
    {@const label = def ? fieldLabel(def) : f.field}
    {@const days = DAYS.has(f.operator)}
    <div class="row" role="group" aria-label={label}>
      <span class="name">{label}</span>
      <select aria-label="{label}: {t('issues.operator')}" value={f.operator} onchange={(e) => setOperator(i, e.currentTarget.value)}>
        {#each def ? OPERATORS[def.type] : [f.operator] as o (o)}<option value={o}>{t(`op.${o}`)}</option>{/each}
      </select>
      {#if !NO_VALUE.has(f.operator)}
        {#if def?.type === 'relation' && PROJECTS.includes(f.operator)}
          <select aria-label="{label}: {t('issues.value')}" value={f.values[0] ?? ''} onchange={(e) => update(i, { values: [e.currentTarget.value] })}>
            <option value="" disabled>{t('issues.choose')}</option>
            {#each refs(options?.projects ?? []) as o (o.value)}<option value={o.value}>{o.label}</option>{/each}
          </select>
        {:else if def?.options && LISTS.includes(f.operator)}
          <MultiSelect {label} options={options ? def.options(options) : []} values={f.values} placeholder={t('issues.choose')} empty={t('select.noMatch')} onchange={(values) => update(i, { values })} />
        {:else}
          {@const type = days || def?.type === 'number' ? 'number' : def?.type === 'date' || def?.type === 'date_past' ? 'date' : 'text'}
          {#each f.operator === '><' ? [0, 1] : [0] as at (at)}
            <input {type} step={type === 'number' ? 'any' : undefined} aria-label="{label}: {t('issues.value')}" value={f.values[at] ?? ''} oninput={(e) => setValue(i, at, e.currentTarget.value)} />
          {/each}
          {#if days}{t('issues.days')}{/if}
        {/if}
      {/if}
      <button type="button" class="ghost icon" aria-label="{t('issues.removeFilter')}: {label}" onclick={() => onchange(draft.filter((_, j) => j !== i))}><Icon name="close" /></button>
    </div>
  {/each}
  <select class="add" aria-label={t('issues.addFilter')} value="" onchange={(e) => { add(e.currentTarget.value); e.currentTarget.value = ''; }}>
    <option value="">{t('issues.addFilter')}</option>
    {#each available as f (f.id)}<option value={f.id}>{fieldLabel(f)}</option>{/each}
  </select>
</div>

<style>
  .filters {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 6px;
  }
  .name {
    min-width: 10em;
    font-weight: 600;
  }
  select {
    max-width: 320px;
  }
  input[type='number'] {
    width: 110px;
  }
</style>
