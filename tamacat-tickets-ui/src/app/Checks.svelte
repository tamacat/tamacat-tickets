<script lang="ts" generics="I extends string | number">
  import { t } from '../lib/boot';

  /** Check boxes over the values of a list. */
  let { items, value = $bindable(), disabled = false, columns = false }: {
    items: { id: I; name: string; depth?: number }[];
    value: I[];
    disabled?: boolean;
    /** side by side */
    columns?: boolean;
  } = $props();
</script>

<div class:columns>
  {#each items as i (i.id)}
    <label class="check" style:margin-left="{(i.depth ?? 0) * 20}px"><input type="checkbox" value={i.id} bind:group={value} {disabled} />{i.name}</label>
  {:else}<span class="muted">{t('admin.none')}</span>{/each}
</div>

<style>
  div {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 4px;
  }
  .columns {
    display: grid;
    width: 100%;
    grid-template-columns: repeat(auto-fill, minmax(230px, 1fr));
  }
</style>
