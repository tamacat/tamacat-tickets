<script lang="ts">
  import { api } from '../lib/api';
  import { t } from '../lib/boot';
  import { act, label, writable } from '../app/admin.ts';
  import { flash } from '../app/flash.svelte.ts';
  import { Saving } from '../app/saving.svelte.ts';
  import { combinations, editing, selected, selection, statusesOf, type WorkflowData } from '../app/workflow-data.ts';
  import WorkflowPage from '../app/WorkflowPage.svelte';

  /** Field permissions by status (Redmine: /workflows/permissions). */
  let d = $state.raw<WorkflowData>();
  /** the changed choices, by "status:field" */
  let changes = $state.raw<Record<string, string>>({});
  const saving = new Saving();
  const statuses = $derived(d ? statusesOf(d) : []);
  const fields = $derived([...(d?.coreFields ?? []).map((f) => ({ key: f, name: label(f) })), ...(d?.customFields ?? []).map((c) => ({ key: String(c.id), name: c.name }))]);

  async function load() {
    d = await api.get<WorkflowData>(`/api/admin/workflows/permissions?${selected}`);
    changes = {};
  }
  void act(load);

  function value(status: number, field: string): string {
    const changed = changes[`${status}:${field}`];
    if (changed !== undefined) return changed;
    const rules = d?.rules?.[String(status)]?.[field] ?? [];
    if (rules.length === 0) return '';
    return rules.length >= combinations && rules.every((r) => r === rules[0]) ? rules[0] : 'no_change';
  }

  const save = () => saving.run(async () => {
    const permissions: Record<string, Record<string, string>> = {};
    for (const [k, v] of Object.entries(changes)) {
      const i = k.indexOf(':');
      if (v !== 'no_change') (permissions[k.substring(0, i)] ??= {})[k.substring(i + 1)] = v;
    }
    await api.put('/api/admin/workflows/permissions', { tracker_id: selection.trackers, role_id: selection.roles, permissions });
    flash('ok', t('common.saved'));
    await load();
  });
</script>

<WorkflowPage active="/workflows/permissions" data={d}>
  {#if editing}
    <div class="card ttkt-scroll">
      <table class="ttkt-matrix">
        <thead><tr><th></th>{#each statuses as s (s.id)}<th scope="col">{s.name}</th>{/each}</tr></thead>
        <tbody>
          {#each fields as f (f.key)}
            <tr>
              <td>{f.name}</td>
              {#each statuses as s (s.id)}
                {@const v = value(s.id, f.key)}
                <td>
                  <select aria-label="{f.name}, {s.name}" value={v} onchange={(e) => (changes = { ...changes, [`${s.id}:${f.key}`]: e.currentTarget.value })}>
                    {#if v === 'no_change'}<option value="no_change">{t('admin.noChange')}</option>{/if}
                    <option value=""></option><option value="readonly">{t('admin.readonly')}</option><option value="required">{t('admin.required')}</option>
                  </select>
                </td>
              {/each}
            </tr>
          {/each}
        </tbody>
      </table>
    </div>
    <div><button type="button" class="primary" disabled={saving.busy || !writable} onclick={save}>{t('common.save')}</button></div>
  {/if}
</WorkflowPage>
