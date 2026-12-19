<script lang="ts">
  import { untrack } from 'svelte';

  import { t, url } from '../lib/boot';
  import { projectPath } from '../lib/projects';

  /** Opens a revision by its number or id. */
  let { project, repository, value = '' }: { project: string; repository: string; value?: string } = $props();
  let rev = $state(untrack(() => value));
</script>

<form class="row" onsubmit={(e) => { e.preventDefault(); window.location.href = url(`${projectPath(project)}/repository/${encodeURIComponent(repository)}/revision?rev=${encodeURIComponent(rev)}`); }}>
  <label class="row">{t('repository.revision')}<input size="12" bind:value={rev} /></label>
  <button type="submit">{t('repository.view')}</button>
</form>
