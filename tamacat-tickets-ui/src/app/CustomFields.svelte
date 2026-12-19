<script lang="ts" module>
  /** A custom field of a project, version or time entry: a list, yes or no, or a text. */
  export interface CustomField {
    id: number;
    name: string;
    format: string;
    required: boolean;
    possibleValues: string[];
  }
</script>

<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';

  import { fieldError } from '../lib/api';
  import { t } from '../lib/boot';

  let { fields, values, onchange, error, none = '-' }: {
    fields: CustomField[];
    /** by the field's number */
    values: Record<string, string>;
    onchange: (values: Record<string, string>) => void;
    error: unknown;
    none?: string;
  } = $props();

  const set = (f: CustomField, v: string) => onchange({ ...values, [String(f.id)]: v });
</script>

{#each fields as f (f.id)}
  <Field label={f.required ? `${f.name} *` : f.name} error={fieldError(error, `custom_field_values.${f.id}`)}>
    {#if f.format === 'list'}
      <select value={values[String(f.id)] ?? ''} onchange={(e) => set(f, e.currentTarget.value)}>
        <option value="">{none}</option>
        {#each f.possibleValues as v (v)}<option value={v}>{v}</option>{/each}
      </select>
    {:else if f.format === 'bool'}
      <select value={values[String(f.id)] ?? ''} onchange={(e) => set(f, e.currentTarget.value)}>
        <option value="">{none}</option><option value="1">{t('common.yes')}</option><option value="0">{t('common.no')}</option>
      </select>
    {:else}
      <input value={values[String(f.id)] ?? ''} oninput={(e) => set(f, e.currentTarget.value)} />
    {/if}
  </Field>
{/each}
