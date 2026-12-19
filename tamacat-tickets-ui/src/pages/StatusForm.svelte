<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';

  import { api } from '../lib/api';
  import { t } from '../lib/boot';
  import { act, flag, id, label, type IssueStatus } from '../app/admin.ts';
  import AdminForm from '../app/AdminForm.svelte';
  import { saved, Saving } from '../app/saving.svelte.ts';

  /** New / edit issue status. */
  let s = $state<IssueStatus>({ id: 0, name: '', description: '', isClosed: false, position: 0, defaultDoneRatio: null });
  let byStatus = $state(false);
  let ready = $state(false);
  const saving = new Saving();

  void act(async () => {
    const [list, one] = await Promise.all([
      api.get<{ doneRatioByStatus: boolean }>('/api/admin/issue_statuses'),
      id === null ? null : api.get<{ status: IssueStatus }>(`/api/admin/issue_statuses/${id}`),
    ]);
    byStatus = list.doneRatioByStatus;
    if (one) s = one.status;
    ready = true;
  });

  const save = () => saving.run(async () => {
    const body = {
      issue_status: {
        name: s.name, description: s.description ?? '', is_closed: flag(s.isClosed),
        ...(byStatus ? { default_done_ratio: String(s.defaultDoneRatio ?? '') } : {}),
      },
    };
    await (id === null ? api.post('/api/admin/issue_statuses', body) : api.put(`/api/admin/issue_statuses/${id}`, body));
    saved('/issue_statuses');
  });
</script>

<AdminForm crumb={{ text: t('admin.issueStatuses'), href: '/issue_statuses' }} title={id === null ? t('admin.statusNew') : s.name} {saving} {ready} onsave={save}>
  <div class="card ttkt-pad narrow">
    <Field label={label('name')} error={saving.err('name')}><input bind:value={s.name} /></Field>
    <Field label={label('description')} error={saving.err('description')}><textarea rows="3" bind:value={s.description}></textarea></Field>
    {#if byStatus}
      <Field label={label('default_done_ratio')} error={saving.err('default_done_ratio')}>
        <select bind:value={s.defaultDoneRatio}><option value={null}></option>{#each Array.from({ length: 11 }, (_, i) => i * 10) as n (n)}<option value={n}>{n} %</option>{/each}</select>
      </Field>
    {/if}
    <label class="check"><input type="checkbox" bind:checked={s.isClosed} />{label('is_closed')}</label>
  </div>
</AdminForm>
