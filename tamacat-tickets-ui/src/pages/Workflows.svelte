<script lang="ts">
  import Section from '@tamacat/svelte-ui/Section.svelte';

  import { api } from '../lib/api';
  import { t, url } from '../lib/boot';
  import { act, roleName, writable } from '../app/admin.ts';
  import { flash } from '../app/flash.svelte.ts';
  import { Saving } from '../app/saving.svelte.ts';
  import { combinations, editing, query, selected, selection, statusesOf, type Rule, type WorkflowData } from '../app/workflow-data.ts';
  import WorkflowPage from '../app/WorkflowPage.svelte';

  /** Status transitions (Redmine: /workflows and /workflows/edit). */
  type Kind = 'always' | 'author' | 'assignee';

  let d = $state.raw<WorkflowData>();
  /** the changed check boxes, by "old:new:kind" */
  let changes = $state.raw<Record<string, boolean>>({});
  const saving = new Saving();
  const statuses = $derived(d ? statusesOf(d) : []);

  async function load() {
    d = await api.get<WorkflowData>(`/api/admin/workflows?${selected}`);
    changes = {};
  }
  void act(load);

  const kindOf = (r: Rule): Kind => (r.author ? 'author' : r.assignee ? 'assignee' : 'always');

  /** 'mixed': not in all of the chosen workflows */
  function value(from: number, to: number, kind: Kind): boolean | 'mixed' {
    const changed = changes[`${from}:${to}:${kind}`];
    if (changed !== undefined) return changed;
    const n = (d?.transitions ?? []).filter((r) => r.oldStatusId === from && r.newStatusId === to && kindOf(r) === kind).length;
    return n === 0 ? false : n >= combinations ? true : 'mixed';
  }

  /** All transitions from a status, or none when all are set. */
  function toggle(from: number, kind: Kind) {
    const others = statuses.filter((s) => s.id !== from);
    const on = !others.every((s) => value(from, s.id, kind) === true);
    changes = { ...changes, ...Object.fromEntries(others.map((s) => [`${from}:${s.id}:${kind}`, on])) };
  }

  const save = () => saving.run(async () => {
    const transitions: Record<string, Record<string, Record<string, string>>> = {};
    for (const [k, v] of Object.entries(changes)) {
      const [from, to, kind] = k.split(':');
      ((transitions[from] ??= {})[to] ??= {})[kind] = v ? '1' : '0';
    }
    await api.put('/api/admin/workflows', { tracker_id: selection.trackers, role_id: selection.roles, transitions });
    flash('ok', t('common.saved'));
    await load();
  });
</script>

{#snippet matrix(kind: Kind)}
  <div class="ttkt-scroll">
    <table class="ttkt-matrix">
      <thead><tr><th>{t('admin.currentStatus')}</th>{#each statuses as s (s.id)}<th scope="col">{s.name}</th>{/each}</tr></thead>
      <tbody>
        {#each kind === 'always' ? [{ id: 0, name: t('admin.newIssue') }, ...statuses] : statuses as from (from.id)}
          <tr>
            <td><button type="button" class="ghost" onclick={() => toggle(from.id, kind)}>{from.name}</button></td>
            {#each statuses as to (to.id)}
              {@const v = value(from.id, to.id, kind)}
              <td class="ttkt-matrix-cell">
                {#if to.id !== from.id}<input type="checkbox" checked={v === true} indeterminate={v === 'mixed'} aria-label="{from.name} → {to.name}" onchange={(e) => (changes = { ...changes, [`${from.id}:${to.id}:${kind}`]: e.currentTarget.checked })} />{/if}
              </td>
            {/each}
          </tr>
        {/each}
      </tbody>
    </table>
  </div>
{/snippet}

<WorkflowPage active="/workflows" data={d}>
  {#if editing}
    <Section title={t('admin.workflowTransitions')} help={t('admin.transitionsAlways')}>{@render matrix('always')}</Section>
    <Section title={t('admin.transitionsAuthor')}>{@render matrix('author')}</Section>
    <Section title={t('admin.transitionsAssignee')}>{@render matrix('assignee')}</Section>
    <div><button type="button" class="primary" disabled={saving.busy || !writable} onclick={save}>{t('common.save')}</button></div>
  {:else if d}
    <Section title={t('admin.workflowSummary')}>
      <div class="ttkt-scroll">
        <table class="ttkt-matrix">
          <thead><tr><th></th>{#each d.trackers as x (x.id)}<th scope="col">{x.name}</th>{/each}</tr></thead>
          <tbody>
            {#each d.roles as r (r.id)}
              <tr><td>{roleName(r)}</td>{#each d.trackers as x (x.id)}<td class="ttkt-matrix-cell"><a href={url(`/workflows?${query([String(x.id)], [String(r.id)], true)}`)} aria-label="{roleName(r)}, {x.name}: {d.counts?.[`${x.id}:${r.id}`] ?? 0}">{d.counts?.[`${x.id}:${r.id}`] || '-'}</a></td>{/each}</tr>
            {/each}
          </tbody>
        </table>
      </div>
    </Section>
  {/if}
</WorkflowPage>
