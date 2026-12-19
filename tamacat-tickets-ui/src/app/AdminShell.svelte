<script lang="ts">
  import type { Snippet } from 'svelte';

  import { t } from '../lib/boot';
  import type { Crumb } from './crumbs.ts';
  import Shell from './Shell.svelte';

  /** The frame of an administration page. */
  let { path = [], title, count, description, actions, children }: {
    path?: Crumb[];
    title: string;
    count?: number;
    description?: string;
    actions?: Snippet;
    children: Snippet;
  } = $props();
</script>

<Shell active="/admin" {title} {actions} description={description ? text : undefined} path={[{ text: t('admin.title'), href: '/admin' }, ...path]}>
  {#snippet heading()}{title}{#if count !== undefined}{' '}<span class="muted">{count}</span>{/if}{/snippet}
  {@render children()}
</Shell>

{#snippet text()}{description}{/snippet}
