<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';

  import { api } from '../lib/api';
  import { t } from '../lib/boot';
  import { act, flag, id, label } from '../app/admin.ts';
  import AdminForm from '../app/AdminForm.svelte';
  import { param } from '../app/crumbs.ts';
  import type { Enumeration } from '../app/enumeration.ts';
  import { saved, Saving } from '../app/saving.svelte.ts';

  /** New / edit enumeration (/enumerations/new?type=IssuePriority). */
  let e = $state<Enumeration>({ id: 0, name: '', position: null, isDefault: false, type: param('type') ?? 'IssuePriority', active: true });
  let ready = $state(id === null);
  const saving = new Saving();
  if (id !== null) {
    void act(async () => {
      e = (await api.get<{ enumeration: Enumeration }>(`/api/admin/enumerations/${id}`)).enumeration;
      ready = true;
    });
  }

  const save = () => saving.run(async () => {
    const enumeration = { name: e.name, active: flag(e.active), is_default: flag(e.isDefault) };
    await (id === null ? api.post('/api/admin/enumerations', { type: e.type, enumeration }) : api.put(`/api/admin/enumerations/${id}`, { enumeration }));
    saved('/enumerations');
  });
</script>

<AdminForm crumb={{ text: t('admin.enumerations'), href: '/enumerations' }} title="{t(`admin.enum.${e.type}`)}: {id === null ? t('admin.enumerationNew') : e.name}" {saving} {ready} onsave={save}>
  <div class="card ttkt-pad narrow">
    <Field label={label('name')} error={saving.err('name')}><input bind:value={e.name} /></Field>
    <label class="check"><input type="checkbox" bind:checked={e.active} />{label('active')}</label>
    <label class="check"><input type="checkbox" bind:checked={e.isDefault} />{label('is_default')}</label>
  </div>
</AdminForm>
