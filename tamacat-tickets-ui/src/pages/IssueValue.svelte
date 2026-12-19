<script lang="ts">
  import { t, url } from '../lib/boot';
  import { dateText } from '../lib/dates';
  import { hoursText, issuePath } from '../lib/issues';
  import type { Value } from '../app/issue-data.ts';

  /** A value in words (links for issues). */
  let { value }: { value: Value | null } = $props();
</script>

{#if !value}{:else if value.type === 'bool'}{t(value.text === '1' ? 'common.yes' : 'common.no')}{:else if value.type === 'date'}{dateText(value.text)}{:else if value.type === 'hours'}{hoursText(value.text)}{:else if value.type === 'issue' && value.id}<a href={url(issuePath(value.id))}>{value.text}</a>{:else}{value.text}{/if}
