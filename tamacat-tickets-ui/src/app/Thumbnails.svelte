<script lang="ts">
  import { url } from '../lib/boot';
  import { attachmentPath, type AttachmentLike, type ThumbnailSettings } from './attachments.ts';

  /**
   * Redmine's div.thumbnails: each image is fetched at twice the size (sharp on high-density screens) and
   * shown within the thumbnails_size setting, linked to its preview page.
   */
  let { attachments, settings }: { attachments: AttachmentLike[]; settings?: ThumbnailSettings } = $props();
  const images = $derived(settings?.enabled ? attachments.filter((a) => a.thumbnail) : []);
</script>

{#if settings && images.length > 0}
  <div class="ttkt-thumbnails">
    {#each images as a (a.id)}
      {@const src = url(`/attachments/thumbnail/${a.id}/${settings.size * 2}`)}
      <div class="ttkt-thumbnail" title={a.filename}>
        <a href={attachmentPath(a)}><img {src} srcset="{src} 2x" alt={a.filename} loading="lazy" style:max-width="{settings.size}px" style:max-height="{settings.size}px" /></a>
      </div>
    {/each}
  </div>
{/if}
