<script lang="ts">
  import Modal from '@tamacat/svelte-ui/Modal.svelte';

  import { t } from '../lib/boot';
  import { applyDisplay, DEFAULTS, DENSITIES, loadDisplay, MODES, saveDisplay, THEMES } from './display.ts';

  /** Shown on the page at once; cancelling brings the saved settings back. */
  let { onclose }: { onclose: () => void } = $props();
  let value = $state(loadDisplay());

  $effect(() => applyDisplay($state.snapshot(value)));
</script>

<Modal title={t('display.title')} onclose={() => { applyDisplay(loadDisplay()); onclose(); }} onconfirm={() => { saveDisplay($state.snapshot(value)); onclose(); }}>
  <fieldset>
    <legend>{t('display.theme')}</legend>
    {#each THEMES as x (x)}
      <label class="check"><input type="radio" name="theme" bind:group={value.theme} value={x} /><span class="swatch {x}" aria-hidden="true"><i></i><i></i><i></i></span>{t(`display.theme.${x}`)}</label>
    {/each}
  </fieldset>
  <fieldset>
    <legend>{t('display.mode')}</legend>
    {#each MODES as x (x)}<label class="check"><input type="radio" name="mode" bind:group={value.mode} value={x} />{t(`display.mode.${x}`)}</label>{/each}
  </fieldset>
  <fieldset>
    <legend>{t('display.density')}</legend>
    {#each DENSITIES as x (x)}<label class="check"><input type="radio" name="density" bind:group={value.density} value={x} />{t(`display.density.${x}`)}</label>{/each}
  </fieldset>
  <fieldset>
    <legend>{t('display.rows')}</legend>
    <label class="check"><input type="checkbox" bind:checked={value.rowColors} />{t('display.rows.on')}</label>
    <span class="muted small">{t('display.rows.description')}</span>
  </fieldset>
  <div class="row spread">
    <span class="muted small">{t('display.note')}</span>
    <button type="button" class="ghost" onclick={() => (value = { ...DEFAULTS })}>{t('display.reset')}</button>
  </div>
</Modal>

<style>
  fieldset {
    display: flex;
    flex-wrap: wrap;
    gap: 8px 18px;
    margin: 0;
    padding: 0;
    border: 0;
  }
  legend {
    padding: 0;
    margin-bottom: 4px;
    font-weight: 600;
  }
  .swatch {
    display: inline-flex;
    overflow: hidden;
    border: 1px solid var(--border-strong);
    border-radius: 4px;
  }
  .swatch i {
    width: 14px;
    height: 14px;
    background: var(--c);
  }
  .tamacat i:nth-child(1) { --c: #5b4bdb; }
  .tamacat i:nth-child(2) { --c: #2b2470; }
  .tamacat i:nth-child(3) { --c: #f6f5fb; }
  .forest i:nth-child(1) { --c: #0f7b6c; }
  .forest i:nth-child(2) { --c: #12352f; }
  .forest i:nth-child(3) { --c: #f3f7f5; }
  .sunset i:nth-child(1) { --c: #b83c14; }
  .sunset i:nth-child(2) { --c: #3b2418; }
  .sunset i:nth-child(3) { --c: #fbf7f2; }
  .slate i:nth-child(1) { --c: #1f2937; }
  .slate i:nth-child(2) { --c: #ffffff; }
  .slate i:nth-child(3) { --c: #f8fafc; }
  .standard i:nth-child(1) { --c: #1f5fae; }
  .standard i:nth-child(2) { --c: #16263d; }
  .standard i:nth-child(3) { --c: #f6f7f9; }
</style>
