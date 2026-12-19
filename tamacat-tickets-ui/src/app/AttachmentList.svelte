<script lang="ts">
  import Icon from '@tamacat/svelte-ui/Icon.svelte';

  import { api } from '../lib/api';
  import { t } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { ask } from './ask.svelte.ts';
  import { attachmentPath, downloadPath, type Attachment, type ThumbnailSettings } from './attachments.ts';
  import Thumbnails from './Thumbnails.svelte';
  import { fileSize } from './values.ts';

  /** The files of a wiki page, news, message or document. */
  let { files, thumbnails, ondeleted }: {
    files: Attachment[];
    thumbnails?: ThumbnailSettings;
    /** files may be deleted; called when one was */
    ondeleted?: () => Promise<unknown>;
  } = $props();

  const remove = (a: Attachment) => ask({
    title: t('attachment.delete'),
    text: t('attachment.confirmDelete', { name: a.filename }),
    run: async () => {
      await api.del(`/api/attachments/${a.id}`);
      await ondeleted?.();
    },
  });
</script>

{#each files as a (a.id)}
  <div class="row">
    <span><a href={attachmentPath(a)}>{a.filename}</a> <span class="muted">{a.description ? `- ${a.description} ` : ''}({fileSize(a.filesize)}) {a.author ?? ''}, {formatTime(a.createdOn)}</span></span>
    <a class="button icon" href={downloadPath(a)} aria-label="{t('attachment.download')}: {a.filename}" title={t('attachment.download')}><Icon name="download" /></a>
    {#if ondeleted}<button type="button" class="ghost icon" aria-label="{t('attachment.delete')}: {a.filename}" title={t('attachment.delete')} onclick={() => remove(a)}><Icon name="close" /></button>{/if}
  </div>
{/each}
<Thumbnails attachments={files} settings={thumbnails} />
