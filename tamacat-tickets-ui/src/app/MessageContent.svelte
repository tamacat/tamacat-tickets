<script lang="ts">
  import { boot } from '../lib/boot';
  import AttachmentList from './AttachmentList.svelte';
  import type { Message, TopicData } from './board-data.ts';
  import Reaction from './Reaction.svelte';
  import WikiText from './WikiText.svelte';

  /** The text, files and reactions of a topic or a reply. */
  let { m, data, onchanged }: { m: Message; data: TopicData; onchanged: () => Promise<void> } = $props();
</script>

<WikiText html={m.html} />
{#if m.attachments.length > 0}<AttachmentList files={m.attachments} thumbnails={data.thumbnails} ondeleted={data.rights.deleteAttachments && !boot.readOnly ? onchanged : undefined} />{/if}
{#if m.reaction}<div><Reaction objectType="Message" objectId={m.id} reaction={m.reaction} /></div>{/if}
