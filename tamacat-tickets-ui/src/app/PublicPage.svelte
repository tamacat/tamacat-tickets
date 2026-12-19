<script lang="ts">
  import type { Snippet } from 'svelte';
  import Alert from '@tamacat/svelte-ui/Alert.svelte';

  import { boot, t, url } from '../lib/boot';

  /** The frame of the pages for signed-out users (T-304): the title, the server's message, a way back to the sign-in page. */
  let { back = true, flash = true, children }: { back?: boolean; flash?: boolean; children: Snippet } = $props();
</script>

<main>
  <h1>{t('app.title')}</h1>
  {#if flash && boot.flash}<Alert tone={boot.flash.type === 'error' ? 'bad' : 'ok'}>{boot.flash.text}</Alert>{/if}
  {@render children()}
  {#if back}<a href={url('/login')}>{t('account.backToLogin')}</a>{/if}
</main>

<style>
  main {
    display: flex;
    flex-direction: column;
    gap: 16px;
    max-width: 480px;
    margin: 0 auto;
    padding: 10vh 16px 32px;
  }
</style>
