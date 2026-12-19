<script lang="ts">
  import { t } from '../lib/boot';
  import { param } from './crumbs.ts';
  import { pairs, parseDiff, type DiffLine } from './diff.ts';

  /** A diff, inline or side by side. */
  let { text }: { text: string } = $props();
  let type = $state(param('type') === 'sbs' ? 'sbs' : 'inline');
  const lines = $derived(parseDiff(text));
  const CLASS: Partial<Record<DiffLine['kind'], string>> = { del: 'diff_in', add: 'diff_out' };

  function keep() {
    const u = new URL(window.location.href);
    u.searchParams.set('type', type);
    window.history.replaceState(null, '', u.toString());
  }
</script>

{#snippet code(text: string, cls?: string)}<td class="line-code {cls ?? ''}">{text || '\u00a0'}</td>{/snippet}

<div class="row" role="radiogroup" aria-label={t('attachment.viewDiff')}>
  {t('attachment.viewDiff')}:
  {#each [['inline', 'attachment.diffInline'], ['sbs', 'attachment.diffSideBySide']] as [value, label] (value)}
    <label class="check"><input type="radio" name="type" {value} bind:group={type} onchange={keep} />{t(label)}</label>
  {/each}
</div>
<div class="ttkt-filecontent">
  <table>
    <tbody>
      {#if type === 'inline'}
        {#each lines as l, i (i)}
          {#if l.kind === 'file' || l.kind === 'hunk'}<tr class="hunk"><td colspan="3">{l.text}</td></tr>
          {:else}<tr><th class="line-num {CLASS[l.kind] ?? ''}">{l.oldNo ?? ''}</th><th class="line-num {CLASS[l.kind] ?? ''}">{l.newNo ?? ''}</th>{@render code(l.text, CLASS[l.kind])}</tr>{/if}
        {/each}
      {:else}
        {#each pairs(lines) as p, i (i)}
          {#if 'heading' in p}<tr class="hunk"><td colspan="4">{p.heading}</td></tr>
          {:else}
            <tr>
              <th class="line-num">{p.left?.oldNo ?? ''}</th>{@render code(p.left?.text ?? '', p.left && CLASS[p.left.kind])}
              <th class="line-num">{p.right?.newNo ?? ''}</th>{@render code(p.right?.text ?? '', p.right && CLASS[p.right.kind])}
            </tr>
          {/if}
        {/each}
      {/if}
    </tbody>
  </table>
</div>
