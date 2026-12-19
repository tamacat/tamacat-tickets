<script lang="ts">
  import { t, url } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { topicPath, type LastMessage } from './board-data.ts';

  let { m }: { m: LastMessage } = $props();
</script>

<div class="muted small">{t('news.addedBy', { author: m.author ?? '', time: formatTime(m.createdOn) })}</div>
<a href={url(topicPath(m.boardId, m.topicId, m.id !== m.topicId ? m.id : undefined))}>{m.subject}</a>
