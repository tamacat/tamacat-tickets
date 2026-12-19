<script lang="ts">
  import type { Snippet } from 'svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { t, url } from '../lib/boot';
  import { id, writable } from './admin.ts';
  import AdminShell from './AdminShell.svelte';
  import type { Crumb } from './crumbs.ts';
  import ErrorSummary from './ErrorSummary.svelte';
  import type { Saving } from './saving.svelte.ts';

  /** The page of a form: a new object, or the one the address names. */
  let { crumb, title, description, saving, back, ready, onsave, children }: {
    /** the list */
    crumb: Crumb;
    title: string;
    description?: string;
    saving: Saving;
    /** where "cancel" leads; the list without it */
    back?: string;
    ready: boolean;
    onsave: () => void;
    children: Snippet;
  } = $props();
</script>

<AdminShell {title} {description} path={[crumb, { text: title, href: '#' }]}>
  {#if !ready}
    <Spinner />
  {:else}
    <form class="stack" novalidate onsubmit={(e) => { e.preventDefault(); onsave(); }}>
      <ErrorSummary errors={saving.errors} />
      {@render children()}
      <div class="row">
        <button type="submit" class="primary" disabled={saving.busy || !writable}>{t(id === null ? 'admin.create' : 'common.save')}</button>
        <a class="button" href={url(back ?? crumb.href)}>{t('common.cancel')}</a>
      </div>
    </form>
  {/if}
</AdminShell>
