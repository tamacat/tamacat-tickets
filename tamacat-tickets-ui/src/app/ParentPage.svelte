<script lang="ts">
  import type { PageData } from './wiki-data.ts';

  /** A page above another one; "label": used outside of a labelled field. */
  let { value = $bindable(), candidates, none = true, label }: { value: string; candidates: PageData['parentCandidates']; none?: boolean; label?: string } = $props();
</script>

<select bind:value aria-label={label}>
  <option value="" disabled={!none}>{none ? '-' : label}</option>
  {#each candidates as c (c.id)}<option value={String(c.id)}>{c.prettyTitle}</option>{/each}
</select>
