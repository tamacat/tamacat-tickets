<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';

  import { api, errorText } from '../lib/api';
  import { t } from '../lib/boot';
  import { flash } from '../app/flash.svelte.ts';
  import type { Option } from '../app/project-form.ts';
  import type { SettingsData } from '../app/settings-data.ts';

  /** Trackers, issue custom fields and defaults (Redmine: the "issues" tab). */
  let { data, onsaved }: { data: SettingsData; onsaved: () => Promise<void> } = $props();

  const text = (id: number | null) => (id === null ? '' : String(id));
  // svelte-ignore state_referenced_locally
  let f = $state({
    trackers: [...data.trackerIds], cfs: [...data.issueCustomFieldIds],
    version: text(data.defaultVersionId), assignee: text(data.defaultAssignedToId), query: text(data.defaultIssueQueryId),
  });
  let saving = $state(false);

  async function save(ev: SubmitEvent) {
    ev.preventDefault();
    if (saving) return;
    saving = true;
    try {
      await api.put(`/api/projects/${encodeURIComponent(data.project.identifier)}`, {
        project: {
          tracker_ids: [...f.trackers.map(String), ''],
          issue_custom_field_ids: [...f.cfs.map(String), ''],
          default_version_id: f.version,
          default_assigned_to_id: f.assignee,
          default_issue_query_id: f.query,
        },
      });
      flash('ok', t('common.saved'));
      await onsaved();
    } catch (e) {
      flash('bad', errorText(e));
    }
    saving = false;
  }
</script>

{#snippet options(list: Option[])}{#each list as o (o.id)}<option value={String(o.id)}>{o.name}</option>{/each}{/snippet}

<form class="stack" onsubmit={save}>
  <Field label={t('settings.trackers')} group><div class="grid-3">{#each data.trackers as x (x.id)}<label class="check"><input type="checkbox" bind:group={f.trackers} value={x.id} />{x.name}</label>{/each}</div></Field>
  {#if data.issueCustomFields.length > 0}
    <Field label={t('settings.customFields')} group>
      <div class="grid-3">{#each data.issueCustomFields as c (c.id)}{#if c.forAll}<label class="check"><input type="checkbox" checked disabled />{c.name}</label>{:else}<label class="check"><input type="checkbox" bind:group={f.cfs} value={c.id} />{c.name}</label>{/if}{/each}</div>
    </Field>
  {/if}
  <Field label={t('version.defaultVersion')}><select bind:value={f.version}><option value="">{t('settings.none')}</option>{@render options(data.versions)}</select></Field>
  <Field label={t('settings.defaultAssignee')}><select bind:value={f.assignee}><option value="">{t('settings.none')}</option>{@render options(data.assignables)}</select></Field>
  <Field label={t('settings.defaultQuery')} help={t('settings.defaultQueryInfo')}>
    <select bind:value={f.query}>
      <option value="">{t('settings.none')}</option>
      {#if data.globalQueries.length > 0}<optgroup label={t('settings.queriesForAll')}>{@render options(data.globalQueries)}</optgroup>{/if}
      {#if data.projectQueries.length > 0}<optgroup label={t('settings.queriesForProject')}>{@render options(data.projectQueries)}</optgroup>{/if}
    </select>
  </Field>
  <div class="row"><button type="submit" class="primary" disabled={saving}>{t('common.save')}</button></div>
</form>

<style>
  .grid-3 {
    width: 100%;
  }
</style>
